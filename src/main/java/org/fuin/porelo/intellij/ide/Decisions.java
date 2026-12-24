package org.fuin.porelo.intellij.ide;

import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.fuin.porelo.intellij.gate.Approved;
import org.fuin.porelo.intellij.gate.Rejected;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.usecase.Decide;
import org.jspecify.annotations.Nullable;

/** Approving and rejecting a push, asked of the person and done in the background. */
final class Decisions {

    private Decisions() {}

    /**
     * Asks for the branch, offering {@code porelo/<name>} - a branch of its own, never the one
     * checked out - and forwards exactly the commit that was shown. A branch that already holds
     * earlier work is said, and the person is asked again with the next name offered.
     *
     * @param project The project whose window asks.
     * @param entry The push.
     * @param done Runs on the UI thread once the push went, or moved and has to be read again.
     */
    static void approve(Project project, Waiting.Entry entry, Runnable done) {
        approve(project, entry, done, "", "porelo/" + entry.push().name());
    }

    private static void approve(
            Project project, Waiting.Entry entry, Runnable done, String why, String offered) {
        final @Nullable String branch = Ask.branch(project, approveQuestion(why, entry), offered);
        if (branch == null || branch.isBlank()) {
            return;
        }
        final String title = "Approving " + entry.push().name();
        run(
                project,
                title,
                () -> {
                    final Decide.Approval approval = decide().approve(entry, branch);
                    switch (approval) {
                        case Decide.Forwarded forwarded ->
                                IntoProjects.decided(project, entry, true);
                        case Decide.Released released -> IntoProjects.decided(project, entry, true);
                        case Decide.BranchTaken taken ->
                                // The person chooses again, with the next name offered; an
                                // existing branch is never forced.
                                ApplicationManager.getApplication()
                                        .invokeLater(
                                                () ->
                                                        approve(
                                                                project,
                                                                entry,
                                                                done,
                                                                taken.words() + "\n\n",
                                                                taken.next()),
                                                project.getDisposed());
                        case Decide.Moved moved -> {
                            // Nothing more here: the outcome closes the review.
                        }
                    }
                    return approved(title, approval);
                },
                done);
    }

    /**
     * Returns the Approve dialog's question. A dialog that renders its text as markup when it
     * starts with {@code <html>} would read it so, so it always starts with words of the plugin's
     * own, beside the dialog showing it as plain text; the daemon's words and the agent's subject
     * are shown as they are.
     *
     * @param why The daemon's words why the branch offered before was not taken, or empty.
     * @param entry The push.
     * @return The question.
     */
    static String approveQuestion(String why, Waiting.Entry entry) {
        return (why.isEmpty() ? "" : "Not forwarded: " + why)
                + "Forward "
                + entry.push().subject()
                + "\n(commit "
                + entry.push().commit()
                + ")\nfrom "
                + entry.project()
                + " / "
                + entry.repository()
                + " on "
                + entry.machine().name()
                + " onto the branch:";
    }

    /**
     * Returns the Reject dialog's question, which starts with words of the plugin's own for the
     * reason {@link #approveQuestion} gives.
     *
     * @param entry The push.
     * @return The question.
     */
    static String rejectQuestion(Waiting.Entry entry) {
        return "Why is " + entry.push().subject() + " rejected? The task that pushed it is told.";
    }

    /**
     * Asks for the reason, which reaches the task, and drops the push.
     *
     * @param project The project whose window asks.
     * @param entry The push.
     * @param done Runs on the UI thread once the push was dropped.
     */
    static void reject(Project project, Waiting.Entry entry, Runnable done) {
        final @Nullable String reason = Ask.reason(project, rejectQuestion(entry));
        if (reason == null || reason.isBlank()) {
            return;
        }
        final String title = "Rejecting " + entry.push().name();
        run(
                project,
                title,
                () ->
                        rejectNow(
                                decide(),
                                entry,
                                reason,
                                title,
                                () -> IntoProjects.decided(project, entry, false)),
                done);
    }

    /**
     * Rejects at the gate and updates the person's projects only once the push was dropped: a push
     * that moved was not, and its review is read again.
     *
     * @param decide Decides at the gate.
     * @param entry The push.
     * @param reason Why, as the person wrote it.
     * @param title The task's title, which a failure names.
     * @param dropped Runs once the push was dropped.
     * @return The outcome.
     */
    static Outcome rejectNow(
            Decide decide, Waiting.Entry entry, String reason, String title, Runnable dropped) {
        final Decide.Rejection rejection = decide.reject(entry, reason);
        if (rejection instanceof Decide.Dropped) {
            dropped.run();
        }
        return rejected(title, rejection);
    }

    private interface Call {
        /** Decides and returns what the person is told of it. */
        Outcome decide();
    }

    /**
     * What a person is told of a decision, and whether the review closes.
     *
     * @param text The notice's text in IntelliJ's markup; {@code null} when the person is asked
     *     again instead.
     * @param type How the notice is marked; of no meaning when there is no notice.
     * @param closes Whether the review closes: the push went, or moved and has to be read again.
     */
    record Outcome(@Nullable String text, NotificationType type, boolean closes) {}

    /**
     * Returns what an approval comes to: a push forwarded, or released to its sources, is said and
     * closes, a moved one is an error that closes since what it holds now has to be read, and a
     * taken branch says nothing here, since the person is asked again.
     *
     * @param title The task's title, which a failure names.
     * @param approval What the daemon answered.
     * @return The outcome.
     */
    static Outcome approved(String title, Decide.Approval approval) {
        return switch (approval) {
            case Decide.Forwarded forwarded -> {
                final Said said =
                        new Said(
                                "Forwarded "
                                        + forwarded.forwarded()
                                        + (forwarded.pullRequest() == null
                                                ? "; no pull request"
                                                : "; pull request " + forwarded.pullRequest()),
                                forwarded.endUnkept());
                yield new Outcome(said.text(), said.type(), true);
            }
            case Decide.Released released -> released(released);
            case Decide.Moved moved -> moved(title, moved);
            case Decide.BranchTaken taken -> new Outcome(null, NotificationType.INFORMATION, false);
        };
    }

    // Files left out are a warning, since that part of the work went nowhere.
    private static Outcome released(Decide.Released released) {
        final List<String> lines = new ArrayList<>();
        lines.add(released.name() + " released to its sources");
        for (final Approved.Source source : released.sources()) {
            lines.add(
                    source.directory()
                            + (source.pushed()
                                    ? " pushed to " + source.branch() + " at " + source.address()
                                    : " unchanged")
                            + (source.detail().isBlank() ? "" : ": " + source.detail()));
        }
        released.outside()
                .forEach(
                        path ->
                                lines.add(
                                        "Left out " + path + ": it lies in no source's directory"));
        if (released.endUnkept() != null) {
            lines.add(released.endUnkept());
        }
        return new Outcome(
                lines.stream().map(Notices::escaped).collect(Collectors.joining("<br>")),
                released.outside().isEmpty() && released.endUnkept() == null
                        ? NotificationType.INFORMATION
                        : NotificationType.WARNING,
                true);
    }

    /**
     * Returns what a rejection comes to: a dropped push is said and closes, and a moved one is an
     * error that closes since what it holds now has to be read.
     *
     * @param title The task's title, which a failure names.
     * @param rejection What the daemon answered.
     * @return The outcome.
     */
    static Outcome rejected(String title, Decide.Rejection rejection) {
        return switch (rejection) {
            case Decide.Dropped dropped -> {
                final Rejected rejected = dropped.rejected();
                final Said said =
                        new Said(
                                rejected.told()
                                        ? "Rejected; its task was told"
                                        : "Rejected; its task is gone from the machine and was"
                                                + " not told",
                                rejected.endUnkept());
                yield new Outcome(said.text(), said.type(), true);
            }
            case Decide.Moved moved -> moved(title, moved);
        };
    }

    // Nothing was decided, and the review closes, since what the push holds now has to be read.
    private static Outcome moved(String title, Decide.Moved moved) {
        return new Outcome(
                Notices.escaped(title + " failed: " + moved.words()), NotificationType.ERROR, true);
    }

    /**
     * Returns what a decision that failed comes to: the failure is said, and the review stays open,
     * so the person can decide again.
     *
     * @param title The task's title.
     * @param failure Why it failed.
     * @return The outcome.
     */
    static Outcome failed(String title, RuntimeException failure) {
        return new Outcome(
                Notices.escaped(title + " failed: " + failure.getMessage()),
                NotificationType.ERROR,
                false);
    }

    /**
     * What a person is told once a decision stood.
     *
     * @param done What was done.
     * @param endUnkept The daemon's sentence that the push's end could not be kept; {@code null}
     *     when it was.
     */
    record Said(String done, @Nullable String endUnkept) {

        /**
         * Returns the notification's text in IntelliJ's markup: what was done, and on a line of its
         * own why its end was not kept, both as text.
         *
         * @return The text.
         */
        String text() {
            return endUnkept == null
                    ? Notices.escaped(done)
                    : Notices.escaped(done) + "<br>" + Notices.escaped(endUnkept);
        }

        /**
         * Returns how the notification is marked: a warning when the end was not kept, since the
         * task still waits on something that will not come.
         *
         * @return Its type.
         */
        NotificationType type() {
            return endUnkept == null ? NotificationType.INFORMATION : NotificationType.WARNING;
        }
    }

    private static void run(Project project, String title, Call call, Runnable done) {
        ProgressManager.getInstance()
                .run(
                        new Task.Backgroundable(project, title, false) {
                            @Override
                            public void run(ProgressIndicator indicator) {
                                Outcome outcome;
                                try {
                                    outcome = call.decide();
                                } catch (RuntimeException ex) {
                                    outcome = failed(title, ex);
                                }
                                final @Nullable String text = outcome.text();
                                if (text != null) {
                                    tell(project, text, outcome.type());
                                }
                                if (outcome.closes()) {
                                    ApplicationManager.getApplication()
                                            .invokeLater(done, project.getDisposed());
                                }
                                // Whatever came of it, the list reads what waits now.
                                PoreloWatch.get().readNow();
                            }
                        });
    }

    private static Decide decide() {
        return new Decide(PoreloWatch.get()::gate);
    }

    private static void tell(Project project, String text, NotificationType type) {
        NotificationGroupManager.getInstance()
                .getNotificationGroup(PoreloWatch.NOTIFICATIONS)
                .createNotification(text, type)
                .notify(project);
    }
}

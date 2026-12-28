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
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.fuin.porelo.intellij.gate.Approved;
import org.fuin.porelo.intellij.gate.Rejected;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.gate.WorkTarget;
import org.fuin.porelo.intellij.usecase.Decide;
import org.jspecify.annotations.Nullable;

/** Approving and rejecting a push, asked of the person and done in the background. */
final class Decisions {

    private Decisions() {}

    /**
     * Asks whether to approve, saying where the work goes, and approves exactly the commit that was
     * shown. Work that goes to a forge is asked for its branch, offering the one the daemon would
     * take. A branch that already holds earlier work, or is checked out, is said, and the person is
     * asked again for the branch.
     *
     * @param project The project whose window asks.
     * @param entry The push.
     * @param done Runs on the UI thread once the push went, or moved and has to be read again.
     */
    static void approve(Project project, Waiting.Entry entry, Runnable done) {
        approve(
                project,
                entry,
                done,
                "",
                ApprovalWords.offered(entry.push()),
                ApprovalWords.asksForBranch(entry.push()));
    }

    private static void approve(
            Project project,
            Waiting.Entry entry,
            Runnable done,
            String why,
            String offered,
            boolean field) {
        final String question = ApprovalWords.question(why, entry, field);
        final String branch;
        if (field) {
            final @Nullable String typed = Ask.branch(project, question, offered);
            if (typed == null || typed.isBlank()) {
                return;
            }
            branch = typed;
        } else {
            if (!Ask.approve(project, question)) {
                return;
            }
            // Unnamed, the daemon takes the branch the question said.
            branch = "";
        }
        final String title = "Approving " + entry.push().name();
        run(
                project,
                title,
                () -> {
                    final Decide.Approval approval = decide().approve(entry, branch);
                    switch (approval) {
                        case Decide.Forwarded forwarded -> updateProjects(project, entry, true);
                        case Decide.Released released -> updateProjects(project, entry, true);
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
                                                                taken.words(),
                                                                taken.next(),
                                                                true),
                                                project.getDisposed());
                        case Decide.Moved ignored -> {
                            // Nothing more here: the outcome closes the review.
                        }
                        case Decide.Lost ignored -> {
                            // Whether anything went is not known, so no project is updated.
                        }
                    }
                    return approved(title, approval, entry.push().target());
                },
                done);
    }

    /**
     * Returns the Reject dialog's question, which starts with words of the plugin's own for the
     * reason {@link ApprovalWords#question} gives.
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
                                () -> updateProjects(project, entry, false)),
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

    private static void updateProjects(Project project, Waiting.Entry entry, boolean approved) {
        afterwards(
                () -> IntoProjects.decided(project, entry, approved),
                words -> tell(project, words, NotificationType.WARNING));
    }

    /**
     * Updates the person's projects once a decision stood, whose failure is said on its own: it
     * must not read as if the decision had failed.
     *
     * @param update Updates them.
     * @param say Takes the words of a failure, in IntelliJ's markup.
     */
    static void afterwards(Runnable update, Consumer<String> say) {
        try {
            update.run();
        } catch (RuntimeException ex) {
            final String what = "Updating the open projects after the decision";
            say.accept(Notices.escaped(what + " failed: " + Failures.LOG.failed(what, ex)));
        }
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
     * @param target Where the push goes, as the daemon named it; {@code null} when it named none.
     * @return The outcome.
     */
    static Outcome approved(String title, Decide.Approval approval, @Nullable WorkTarget target) {
        return switch (approval) {
            case Decide.Forwarded forwarded -> {
                final Said said =
                        new Said(ApprovalWords.done(forwarded, target), forwarded.endUnkept());
                yield new Outcome(said.text(), said.type(), true);
            }
            case Decide.Released released -> released(released);
            case Decide.Moved moved -> moved(title, moved);
            case Decide.Lost lost -> lost(lost);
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
            case Decide.Lost lost -> lost(lost);
        };
    }

    // Only a push that waits no more takes its review with it; any other may still be decided.
    private static Outcome lost(Decide.Lost lost) {
        return new Outcome(
                Notices.escaped(lost.words()), NotificationType.WARNING, lost.waitsNoMore());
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
                Notices.escaped(title + " failed: " + Failures.LOG.failed(title, failure)),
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
        return new Decide(PoreloWatch.get().calls(), Failures.LOG);
    }

    private static void tell(Project project, String text, NotificationType type) {
        NotificationGroupManager.getInstance()
                .getNotificationGroup(PoreloWatch.NOTIFICATIONS)
                .createNotification(text, type)
                .notify(project);
    }
}

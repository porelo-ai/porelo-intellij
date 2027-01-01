package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.impl.ActionButton;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.DialogWrapperPeer;
import com.intellij.openapi.ui.DialogWrapperPeerFactory;
import com.intellij.openapi.ui.impl.DialogWrapperPeerFactoryImpl;
import com.intellij.openapi.ui.impl.DialogWrapperPeerImpl;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.testFramework.common.ThreadLeakTracker;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.FixturesKt;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.UiInterceptors;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JTextField;
import org.fuin.porelo.contracts.daemon.gate.Operation;
import org.fuin.porelo.contracts.http.standin.HttpStandIn;
import org.fuin.porelo.intellij.DaemonDocuments;
import org.fuin.porelo.intellij.gate.PendingPush;
import org.fuin.porelo.intellij.gate.Protection;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.machine.Machines;
import org.fuin.porelo.intellij.ui.UiNames;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What a person answers in the questions before a decision is what the daemon is asked: an answer
 * read wrongly sends work onto a branch nobody named, or decides a push nobody decided.
 */
@TestApplication
class DecisionDialogsTest {

    private static final TestFixture<Project> PROJECT =
            FixturesKt.projectFixture(FixturesKt.tempPathFixture(), OpenProjectTask.build(), false);

    private static final String SHOWN = "0123456789abcdef0123456789abcdef01234567";

    private static final String NEWER = "9119cf0a6a99d1e2b3c4d5e6f708192a3b4c5d6e";

    /** The branch that holds earlier work at the stand-in daemon. */
    private static final String TAKEN = "porelo/taken";

    @TempDir Path dir;

    private final Disposable parent = Disposer.newDisposable("decision dialogs");

    /** The decisions that reached the daemon, in order. */
    private final List<Sent> sent = new CopyOnWriteArrayList<>();

    /** The questions asked, in order. */
    private final List<Asked> asked = new CopyOnWriteArrayList<>();

    /** How often a decision said that its review closes. */
    private final AtomicInteger closed = new AtomicInteger();

    /** The commit the push waits at. */
    private volatile String waitsAt = SHOWN;

    private HttpStandIn daemon;

    private PoreloWatch watch;

    private Waiting.Entry entry;

    /** A decision the daemon got, with the branch or the reason it came with. */
    private record Sent(String call, @Nullable Object text) {}

    /** A question, with the name of its field and what the field offered. */
    private record Asked(String question, String field, String offered) {}

    /**
     * Makes dialogs that say they are modal, as they are where there is a display: a headless IDE's
     * own never do, and {@code showAndGet()} refuses those before anything can answer them.
     */
    private static final class ModalWithoutWindow extends DialogWrapperPeerFactoryImpl {

        @Override
        public DialogWrapperPeer createPeer(
                DialogWrapper wrapper,
                @Nullable Project project,
                boolean canBeParent,
                DialogWrapper.IdeModalityType modality) {
            return new DialogWrapperPeerImpl(wrapper, project, canBeParent, modality) {
                @Override
                public boolean isModal() {
                    return true;
                }
            };
        }
    }

    @BeforeAll
    static void virtualThreadsStay() {
        ThreadLeakTracker.longRunningThreadCreated(
                ApplicationManager.getApplication(),
                "MasterPoller",
                "VirtualThread-unblocker",
                "ForkJoinPool-1-");
    }

    @BeforeEach
    void watchTheStandIn() throws Exception {
        final Machines machines =
                new Machines(Map.of("XDG_RUNTIME_DIR", dir.toString()), dir.resolve("home"));
        final Path socket = machines.localSocket();
        Files.createDirectories(socket.getParent());
        daemon = HttpStandIn.at(socket);
        answers();
        watch = new PoreloWatch(() -> machines);
        ServiceContainerUtil.replaceService(
                ApplicationManager.getApplication(), PoreloWatch.class, watch, parent);
        ServiceContainerUtil.replaceService(
                ApplicationManager.getApplication(),
                DialogWrapperPeerFactory.class,
                new ModalWithoutWindow(),
                parent);
        final Machine machine = machines.read().machines().getFirst();
        entry =
                new Waiting.Entry(
                        machine,
                        "p",
                        "r",
                        "/m",
                        new PendingPush(
                                "app",
                                SHOWN,
                                "Fix the login",
                                "w",
                                "at",
                                "f",
                                null,
                                new Protection("standard", List.of(), false)),
                        0);
    }

    @AfterEach
    void endTheWatch() throws Exception {
        watch.dispose();
        Disposer.dispose(parent);
        daemon.close();
        // An answer nobody asked for must not reach another test's dialog.
        UiInterceptors.clear();
    }

    @Test
    @DisplayName("OK sends the branch typed with Approve, and the reason typed with Reject")
    void okSendsWhatWasTyped() {
        EdtTestUtil.runInEdtAndWait(
                () -> {
                    answer("main", true);
                    approve();
                    awaitClosed(1);
                    answer("Tests are missing", true);
                    reject();
                    awaitClosed(2);
                });

        assertThat(asked)
                .as("the fields typed into, with what they offered")
                .extracting(Asked::field, Asked::offered)
                .containsExactly(
                        tuple(UiNames.APPROVE_BRANCH.id(), "porelo/app"),
                        tuple(UiNames.REJECT_REASON.id(), ""));
        assertThat(sent)
                .as("what the daemon was asked")
                .containsExactly(
                        new Sent("Approve", "main"), new Sent("Reject", "Tests are missing"));
    }

    @Test
    @DisplayName("Cancel, an empty field and a field of blanks decide nothing")
    void cancelAndBlankDecideNothing() {
        EdtTestUtil.runInEdtAndWait(
                () -> {
                    for (final Runnable decision : List.<Runnable>of(this::approve, this::reject)) {
                        answer("typed, then cancelled", false);
                        decision.run();
                        answer("", true);
                        decision.run();
                        answer("  \t ", true);
                        decision.run();
                    }
                    // The same daemon takes a decision made after them: one sent before would
                    // stand in front of it.
                    answer("main", true);
                    approve();
                    awaitClosed(1);
                    answer("Tests are missing", true);
                    reject();
                    awaitClosed(2);
                });

        assertThat(asked).as("the questions answered").hasSize(8);
        assertThat(sent)
                .as("what the daemon was asked, the last two answers alone")
                .containsExactly(
                        new Sent("Approve", "main"), new Sent("Reject", "Tests are missing"));
    }

    @Test
    @DisplayName("A taken branch is asked for again, saying why and offering the next name")
    void aTakenBranchIsAskedForAgain() {
        EdtTestUtil.runInEdtAndWait(
                () -> {
                    answer(TAKEN, true);
                    answer(null, true);
                    approve();
                    awaitClosed(1);
                });

        assertThat(asked).as("the questions").hasSize(2);
        assertThat(asked.get(1).question())
                .as("the second question")
                .contains(TAKEN + " already holds 4d2e9a1");
        assertThat(asked.get(1).offered()).as("the name offered then").isEqualTo(TAKEN + "-2");
        assertThat(sent)
                .as("what the daemon was asked")
                .containsExactly(new Sent("Approve", TAKEN), new Sent("Approve", TAKEN + "-2"));
    }

    @Test
    @DisplayName("Approve and Reject are disabled while the push waits at another commit")
    void aMovedPushCannotBeDecided() {
        EdtTestUtil.runInEdtAndWait(
                () -> {
                    final ReviewEditor review =
                            new ReviewEditor(
                                    PROJECT.get(),
                                    new ReviewFile(
                                            entry, UiNamesInViewsTest.read("A.txt"), List.of()));
                    try {
                        final JComponent view = review.getComponent();
                        UiNamesInViewsTest.showToolbars(
                                view, UiNames.REVIEW_APPROVE, UiNames.REVIEW_REJECT);
                        awaitDecidable(view, true);

                        waitsAt = NEWER;
                        watch.readNow();
                        awaitDecidable(view, false);

                        waitsAt = SHOWN;
                        watch.readNow();
                        awaitDecidable(view, true);
                    } finally {
                        Disposer.dispose(review);
                    }
                });
    }

    private void approve() {
        Decisions.approve(PROJECT.get(), entry, closed::incrementAndGet);
    }

    private void reject() {
        Decisions.reject(PROJECT.get(), entry, closed::incrementAndGet);
    }

    private void awaitClosed(int times) {
        PlatformTestUtil.waitWithEventsDispatching(
                "decision " + times + " done", () -> closed.get() >= times, 20);
    }

    private static void awaitDecidable(JComponent view, boolean decidable) {
        for (final UiNames name : List.of(UiNames.REVIEW_APPROVE, UiNames.REVIEW_REJECT)) {
            PlatformTestUtil.waitWithEventsDispatching(
                    name.id() + (decidable ? " enabled" : " disabled"),
                    () ->
                            UiNamesInViewsTest.named(view, name, ActionButton.class).isEnabled()
                                    == decidable,
                    20);
        }
    }

    /**
     * Answers the next question in place of a person, without its window.
     *
     * @param typed What is typed over the field's text; {@code null} leaves what is offered.
     * @param ok Whether OK ends it, else Cancel.
     */
    private void answer(@Nullable String typed, boolean ok) {
        UiInterceptors.register(
                new UiInterceptors.UiInterceptor<>(Ask.class) {
                    @Override
                    protected void doIntercept(Ask ask) {
                        final JTextField field = (JTextField) ask.getPreferredFocusedComponent();
                        asked.add(
                                new Asked(
                                        UiNamesInViewsTest.named(
                                                        ask.createCenterPanel(),
                                                        ask.getTitle().equals("Reject")
                                                                ? UiNames.REJECT_QUESTION
                                                                : UiNames.APPROVE_QUESTION,
                                                        javax.swing.JTextArea.class)
                                                .getText(),
                                        field.getName(),
                                        field.getText()));
                        if (typed != null) {
                            field.setText(typed);
                        }
                        final JButton button = ok ? ask.okButton() : ask.cancelButton();
                        Objects.requireNonNull(button).doClick();
                    }
                });
    }

    private void answers() {
        daemon.on(
                org.fuin.porelo.contracts.daemon.machine.Operation.LIMITS,
                (received, answer) ->
                        answer.document(
                                DaemonDocuments.limits(
                                        Map.of(
                                                "line",
                                                "services=1.0,machines=1.0,polling=1.0,retries=1.0"))));
        daemon.on(
                org.fuin.porelo.contracts.daemon.taskcontrol.Operation.PROJECTS,
                (received, answer) ->
                        answer.document(
                                DaemonDocuments.projects(
                                        Map.of(
                                                "projects",
                                                List.of(
                                                        Map.of(
                                                                "name",
                                                                "p",
                                                                "pending",
                                                                1,
                                                                "repositories",
                                                                List.of(
                                                                        Map.of(
                                                                                "name",
                                                                                "r",
                                                                                "own",
                                                                                true,
                                                                                "upstream",
                                                                                "u",
                                                                                "pending",
                                                                                1))))))));
        daemon.on(
                Operation.PENDING,
                (received, answer) ->
                        answer.document(
                                DaemonDocuments.pending(
                                        Map.of(
                                                "mirror",
                                                "/m",
                                                "pending",
                                                List.of(
                                                        Map.of(
                                                                "name",
                                                                "app",
                                                                "commit",
                                                                waitsAt,
                                                                "subject",
                                                                "Fix the login",
                                                                "waiting",
                                                                "w",
                                                                "at",
                                                                "2026-10-07T16:00:00Z",
                                                                "fetch",
                                                                "f"))))));
        daemon.on(
                Operation.REVIEW,
                (received, answer) ->
                        answer.document(
                                Map.of(
                                        "diff", "", "log", "", "asked", "", "base", "", "files",
                                        List.of())));
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answer) -> answer.document(Map.of("items", List.of())));
        daemon.on(
                Operation.APPROVE,
                (received, answer) -> {
                    final Object branch = received.document().get("branch");
                    sent.add(new Sent("Approve", branch));
                    if (TAKEN.equals(branch)) {
                        answer.error("BranchExists", 409, Map.of("branch", TAKEN, "at", "4d2e9a1"));
                    } else {
                        answer.document(
                                Map.of("forwarded", "app", "branch", String.valueOf(branch)));
                    }
                });
        daemon.on(
                Operation.REJECT,
                (received, answer) -> {
                    sent.add(new Sent("Reject", received.document().get("reason")));
                    answer.document(Map.of("rejected", "app", "told", true));
                });
    }
}

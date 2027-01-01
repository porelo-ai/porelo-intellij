package org.fuin.porelo.intellij.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.contracts.daemon.gate.Operation;
import org.fuin.porelo.contracts.http.standin.HttpStandIn;
import org.fuin.porelo.intellij.DaemonDocuments;
import org.fuin.porelo.intellij.gate.Causes;
import org.fuin.porelo.intellij.gate.FailureLog;
import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.gate.GateException;
import org.fuin.porelo.intellij.gate.PendingPush;
import org.fuin.porelo.intellij.gate.Protection;
import org.fuin.porelo.intellij.gate.Rejected;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.machine.Machine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** Approves and rejects a push against a stand-in daemon on a real unix socket. */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason =
                "its stand-in daemon, porelo-contracts-http-stand-in's HttpStandIn, makes its socket owner-only with POSIX permissions, which Windows has not")
class DecideTest {

    private static final String COMMIT = "9119cf0a6a99d1e2b3c4d5e6f708192a3b4c5d6e";

    private static final String NOW = "0123456789abcdef0123456789abcdef01234567";

    @TempDir Path dir;

    private HttpStandIn daemon;

    private final AtomicReference<Map<String, Object>> asked = new AtomicReference<>();

    /** What was noted of each refusal that came to a result. */
    private final List<String> noted = new CopyOnWriteArrayList<>();

    @BeforeEach
    void startTheDaemon() throws IOException {
        daemon = HttpStandIn.at(dir.resolve("porelod.sock"));
    }

    @AfterEach
    void stopTheDaemon() throws Exception {
        daemon.close();
    }

    @Test
    @DisplayName(
            "A branch that holds earlier work forwards nothing and offers the next name, with the daemon's words")
    void aTakenBranchOffersTheNextName() {
        daemon.on(
                Operation.APPROVE,
                (received, answering) -> {
                    answering.error(
                            "BranchExists", 409, Map.of("branch", "porelo/app", "at", "4d2e9a1"));
                });

        assertThat(decide().approve(entry(), "porelo/app"))
                .as("approving onto a taken branch")
                .isEqualTo(
                        new Decide.BranchTaken(
                                "porelo/app already holds 4d2e9a1, from earlier work. Nothing was"
                                        + " forwarded.",
                                "porelo/app-2"));
        assertThat(noted)
                .as("what is noted of the refusal, which only the question tells the person")
                .singleElement()
                .asString()
                .startsWith("Approving app on ")
                .contains("BranchExists (409)");
    }

    @Test
    @DisplayName(
            "An approval forwards exactly the commit shown onto the branch named, and hands over an end not kept")
    void forwardsTheCommitShown() {
        daemon.on(
                Operation.APPROVE,
                (received, answering) -> {
                    asked.set(received.document());
                    answering.document(
                            Map.of(
                                    "forwarded",
                                    "app",
                                    "branch",
                                    "porelo/app",
                                    "endUnkept",
                                    "Approved, but its task's end could not be kept."));
                });

        assertThat(decide().approve(entry(), "  porelo/app \n"))
                .as("what was forwarded")
                .isEqualTo(
                        new Decide.Forwarded(
                                "app",
                                "porelo/app",
                                "Approved, but its task's end could not be kept.",
                                null));
        assertThat(asked.get())
                .as("what the daemon was asked")
                .isEqualTo(
                        Map.of(
                                "project",
                                "p",
                                "repository",
                                "r",
                                "name",
                                "app",
                                "branch",
                                "porelo/app",
                                "commit",
                                COMMIT));
    }

    @Test
    @DisplayName(
            "A push that moved since it was shown forwards nothing and names what it holds now")
    void aMovedPushForwardsNothing() {
        daemon.on(
                Operation.APPROVE,
                (received, answering) -> {
                    answering.error(
                            "MovedSinceReview",
                            409,
                            Map.of("name", "app", "reviewed", COMMIT, "now", NOW));
                });

        assertThat(decide().approve(entry(), "main"))
                .as("approving a push that moved")
                .isEqualTo(
                        new Decide.Moved(
                                "app moved from "
                                        + COMMIT
                                        + " to "
                                        + NOW
                                        + " after it was shown; nothing was forwarded"
                                        + " (MovedSinceReview (409))"));
    }

    @Test
    @DisplayName("Any other refusal of an approval stays a GateException, in the daemon's words")
    void anotherRefusalIsThrown() {
        daemon.on(
                Operation.APPROVE,
                (received, answering) -> {
                    answering.error("SecondPersonNeeded", 409, Map.of("name", "app"));
                });

        assertThatThrownBy(() -> decide().approve(entry(), "main"))
                .as("an approval the daemon refuses otherwise")
                .isInstanceOf(GateException.class)
                .hasMessageContaining("SecondPersonNeeded");
    }

    @Test
    @DisplayName("A rejection passes the reason, stripped, and says whether the task was told")
    void rejectsWithTheReason() {
        daemon.on(
                Operation.REJECT,
                (received, answering) -> {
                    asked.set(received.document());
                    answering.document(Map.of("rejected", "app", "told", false));
                });

        assertThat(decide().reject(entry(), " Tests are missing\n"))
                .as("whether the task was told")
                .isEqualTo(new Decide.Dropped(new Rejected(false, null)));
        assertThat(asked.get())
                .as("what the daemon was asked")
                .containsEntry("name", "app")
                .containsEntry("reviewed", COMMIT)
                .containsEntry("reason", "Tests are missing");
    }

    @Test
    @DisplayName(
            "A rejection of a push that moved since it was shown drops nothing and names what waits now")
    void aMovedPushIsNotDropped() {
        daemon.on(
                Operation.REJECT,
                (received, answering) -> {
                    answering.error(
                            "NewerPushWaits",
                            409,
                            Map.of("name", "app", "reviewed", COMMIT, "now", NOW));
                });

        assertThat(decide().reject(entry(), "why"))
                .as("rejecting a push that moved")
                .isEqualTo(
                        new Decide.Moved(
                                "app moved from "
                                        + COMMIT
                                        + " to "
                                        + NOW
                                        + " after it was shown; nothing was discarded"
                                        + " (NewerPushWaits (409))"));
    }

    @Test
    @DisplayName("A daemon that cannot be reached decides nothing and says so")
    void anUnreachableDaemonIsThrown() {
        final Decide unreachable =
                new Decide(machine -> new Gate(dir.resolve("nobody.sock")), FailureLog.NONE);

        assertThatThrownBy(() -> unreachable.reject(entry(), "why"))
                .as("rejecting at a daemon that is not there")
                .isInstanceOf(GateException.class);
    }

    @Test
    @DisplayName("The gate is closed once a decision stood, whatever it came to")
    void closesTheGate() {
        daemon.on(
                Operation.APPROVE,
                (received, answering) -> {
                    answering.error(
                            "BranchExists", 409, Map.of("branch", "porelo/app", "at", "4d2e9a1"));
                });
        daemon.on(
                Operation.REJECT,
                (received, answering) ->
                        answering.document(Map.of("rejected", "app", "told", true)));
        daemon.on(
                org.fuin.porelo.contracts.daemon.taskcontrol.Operation.PROJECTS,
                (received, answering) ->
                        answering.document(
                                DaemonDocuments.projects(Map.of("projects", List.of()))));
        final List<Gate> opened = new java.util.ArrayList<>();
        final Decide decide =
                new Decide(
                        machine -> {
                            final Gate gate = new Gate(daemon.socket());
                            opened.add(gate);
                            return gate;
                        },
                        FailureLog.NONE);

        decide.approve(entry(), "porelo/app");
        decide.reject(entry(), "why");

        assertThat(opened).as("the gates opened").hasSize(2);
        for (final Gate gate : opened) {
            assertThatThrownBy(gate::projects)
                    .as("a call on a gate the decision opened")
                    .isInstanceOf(GateException.class);
        }
    }

    @Test
    @DisplayName(
            "An approval and a rejection that stood are given even when closing the connection then fails, so the person does not decide twice")
    void aDecisionStandsWhenTheCloseFails() {
        daemon.on(
                Operation.APPROVE,
                (received, answering) ->
                        answering.document(Map.of("forwarded", "app", "branch", "porelo/app")));
        daemon.on(
                Operation.REJECT,
                (received, answering) ->
                        answering.document(Map.of("rejected", "app", "told", true)));
        final List<Gate> closed = new CopyOnWriteArrayList<>();
        final Decide failingClose =
                new Decide(
                        machine -> new Gate(daemon.socket()),
                        FailureLog.NONE,
                        gate -> {
                            closed.add(gate);
                            gate.close();
                            throw new GateException("Cannot close the connection to the daemon");
                        });

        assertThat(failingClose.approve(entry(), "porelo/app"))
                .as("the approval")
                .isEqualTo(new Decide.Forwarded("app", "porelo/app", null, null));
        assertThat(failingClose.reject(entry(), "why"))
                .as("the rejection")
                .isEqualTo(new Decide.Dropped(new Rejected(true, null)));
        assertThat(closed).as("the connections whose close failed").hasSize(2);
    }

    private Decide decide() {
        return new Decide(
                machine -> new Gate(daemon.socket()),
                (what, failure) -> {
                    noted.add(what + ": " + Causes.words(failure));
                    return FailureLog.NONE.failed(what, failure);
                });
    }

    private Waiting.Entry entry() {
        return new Waiting.Entry(
                new Machine("m", dir.resolve("d.sock")),
                "p",
                "r",
                "/m",
                new PendingPush(
                        "app",
                        COMMIT,
                        "s",
                        "w",
                        "at",
                        "f",
                        null,
                        new Protection("standard", List.of(), false)),
                0);
    }

    @Test
    @DisplayName(
            "A branch that is checked out writes nothing and offers the same name again, since checking out another one frees it")
    void aCheckedOutBranchOffersItsNameAgain() {
        daemon.on(
                Operation.APPROVE,
                (received, answering) ->
                        answering.error(
                                "BranchCheckedOut",
                                409,
                                Map.of("branch", "porelo/app", "checkout", "/w/app")));

        assertThat(decide().approve(entry(), ""))
                .as("approving onto a branch that is checked out")
                .isEqualTo(
                        new Decide.BranchTaken(
                                "porelo/app is checked out in /w/app. Nothing was written. Name"
                                        + " another branch, or check out another one there and"
                                        + " approve again.",
                                "porelo/app"));
    }

    @Test
    @DisplayName("An approval that names no branch sends none")
    void sendsNoBlankBranch() {
        daemon.on(
                Operation.APPROVE,
                (received, answering) -> {
                    asked.set(received.document());
                    answering.document(Map.of("forwarded", "app", "branch", "porelo/app"));
                });

        assertThat(decide().approve(entry(), ""))
                .as("what came of it")
                .isEqualTo(new Decide.Forwarded("app", "porelo/app", null, null));
        assertThat(asked.get()).as("what the daemon was asked").doesNotContainKey("branch");
    }

    @Test
    @DisplayName(
            "An approval whose answer is lost is sent once, and what waits then says what is known and no more")
    void aLostApprovalSaysWhatWaits() {
        daemon.on(Operation.APPROVE, (received, answering) -> answering.breakOff());

        waits();
        final Decide.Approval decided = decide().approve(entry(), "");
        waits(COMMIT);
        final Decide.Approval open = decide().approve(entry(), "");
        waits(NOW);
        final Decide.Approval moved = decide().approve(entry(), "");
        daemon.on(
                Operation.PENDING,
                (received, answering) ->
                        answering.error("NoSuchProject", 404, Map.of("project", "p")));
        final Decide.Approval unknown = decide().approve(entry(), "");

        assertThat(decided)
                .as("once the push waits no more")
                .isInstanceOfSatisfying(
                        Decide.Lost.class,
                        lost -> {
                            assertThat(lost.waitsNoMore()).as("whether it waits no more").isTrue();
                            assertThat(lost.words())
                                    .startsWith("The answer to Approve was lost: ")
                                    .endsWith(
                                            "app waits no more, so it was decided; whether by this"
                                                    + " Approve is not known.");
                        });
        assertThat(open)
                .as("while the push still waits at the commit shown")
                .isInstanceOfSatisfying(
                        Decide.Lost.class,
                        lost -> {
                            assertThat(lost.waitsNoMore()).as("whether it waits no more").isFalse();
                            assertThat(lost.words())
                                    .contains("app still waits, so it is not decided yet.")
                                    .contains("some of its sources may have their part already");
                        });
        assertThat(moved)
                .as("once the push waits at another commit")
                .isInstanceOfSatisfying(
                        Decide.Moved.class,
                        lost -> assertThat(lost.words()).contains("app waits at " + NOW));
        assertThat(unknown)
                .as("when what waits cannot be read")
                .isInstanceOfSatisfying(
                        Decide.Lost.class,
                        lost -> {
                            assertThat(lost.waitsNoMore()).as("whether it waits no more").isFalse();
                            assertThat(lost.words())
                                    .contains("is not known")
                                    .contains("NoSuchProject");
                        });
        assertThat(sent(Operation.APPROVE.path()))
                .as("approvals sent in four decisions")
                .isEqualTo(4);
    }

    @Test
    @DisplayName("A rejection whose answer is lost is sent once and names no sources")
    void aLostRejectionIsSentOnce() {
        daemon.on(Operation.REJECT, (received, answering) -> answering.breakOff());
        waits(COMMIT);

        assertThat(decide().reject(entry(), "why"))
                .as("what is said of it")
                .isInstanceOfSatisfying(
                        Decide.Lost.class,
                        lost ->
                                assertThat(lost.words())
                                        .contains("The daemon may still be rejecting it.")
                                        .doesNotContain("sources"));
        assertThat(sent(Operation.REJECT.path())).as("rejections sent").isEqualTo(1);
    }

    private long sent(String path) {
        return daemon.received().stream().filter(call -> call.target().equals(path)).count();
    }

    /** Lets the push wait at the commit given, or not at all. */
    private void waits(String... commits) {
        daemon.on(
                Operation.PENDING,
                (received, answering) ->
                        answering.document(
                                DaemonDocuments.pending(
                                        Map.of(
                                                "mirror",
                                                "/m",
                                                "mode",
                                                "gatekeeping",
                                                "seededFrom",
                                                "",
                                                "pending",
                                                java.util.stream.Stream.of(commits)
                                                        .map(
                                                                commit ->
                                                                        Map.of(
                                                                                "name", "app",
                                                                                "commit", commit,
                                                                                "subject", "s",
                                                                                "waiting", "w",
                                                                                "at",
                                                                                        "2026-10-07T16:00:00Z",
                                                                                "fetch", "f"))
                                                        .toList()))));
    }
}

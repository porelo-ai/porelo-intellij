package org.fuin.porelo.intellij.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.gate.GateException;
import org.fuin.porelo.intellij.gate.PendingPush;
import org.fuin.porelo.intellij.gate.Rejected;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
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
                "its stand-in daemon, porelo-wire-varlink's VarlinkServer, makes its socket owner-only with POSIX permissions, which Windows has not")
class DecideTest {

    private static final String COMMIT = "9119cf0a6a99d1e2b3c4d5e6f708192a3b4c5d6e";

    private static final String NOW = "0123456789abcdef0123456789abcdef01234567";

    @TempDir Path dir;

    private VarlinkServer daemon;

    private final AtomicReference<Map<String, Object>> asked = new AtomicReference<>();

    @BeforeEach
    void startTheDaemon() {
        daemon = new VarlinkServer(dir.resolve("porelod.sock"), Gate.INTERFACE);
        Thread.ofVirtual().start(daemon);
    }

    @AfterEach
    void stopTheDaemon() throws Exception {
        daemon.close();
    }

    @Test
    @DisplayName(
            "A branch that holds earlier work forwards nothing and offers the next name, with the daemon's words")
    void aTakenBranchOffersTheNextName() {
        daemon.method(
                "Approve",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    throw new VarlinkException(
                            Gate.INTERFACE + ".BranchExists",
                            Map.of("branch", "porelo/app", "at", "4d2e9a1"));
                });

        assertThat(decide().approve(entry(), "porelo/app"))
                .as("approving onto a taken branch")
                .isEqualTo(
                        new Decide.BranchTaken(
                                "porelo/app already holds 4d2e9a1, from earlier work. Nothing was"
                                        + " forwarded.",
                                "porelo/app-2"));
    }

    @Test
    @DisplayName(
            "An approval forwards exactly the commit shown onto the branch named, and hands over an end not kept")
    void forwardsTheCommitShown() {
        daemon.method(
                "Approve",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    asked.set(parameters);
                    replies.last(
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
                                "app onto porelo/app",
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
        daemon.method(
                "Approve",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    throw new VarlinkException(
                            Gate.INTERFACE + ".MovedSinceReview",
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
                                        + " after it was shown; nothing was forwarded"));
    }

    @Test
    @DisplayName("Any other refusal of an approval stays a GateException, in the daemon's words")
    void anotherRefusalIsThrown() {
        daemon.method(
                "Approve",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    throw new VarlinkException(
                            Gate.INTERFACE + ".SecondPersonNeeded", Map.of("name", "app"));
                });

        assertThatThrownBy(() -> decide().approve(entry(), "main"))
                .as("an approval the daemon refuses otherwise")
                .isInstanceOf(GateException.class)
                .hasMessageContaining("SecondPersonNeeded");
    }

    @Test
    @DisplayName("A rejection passes the reason, stripped, and says whether the task was told")
    void rejectsWithTheReason() {
        daemon.method(
                "Reject",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    asked.set(parameters);
                    replies.last(Map.of("rejected", "app", "told", false));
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
        daemon.method(
                "Reject",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    throw new VarlinkException(
                            Gate.INTERFACE + ".NewerPushWaits",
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
                                        + " after it was shown; nothing was discarded"));
    }

    @Test
    @DisplayName("A daemon that cannot be reached decides nothing and says so")
    void anUnreachableDaemonIsThrown() {
        final Decide unreachable = new Decide(machine -> new Gate(dir.resolve("nobody.sock")));

        assertThatThrownBy(() -> unreachable.reject(entry(), "why"))
                .as("rejecting at a daemon that is not there")
                .isInstanceOf(GateException.class);
    }

    @Test
    @DisplayName("The gate is closed once a decision stood, whatever it came to")
    void closesTheGate() {
        daemon.method(
                "Approve",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    throw new VarlinkException(
                            Gate.INTERFACE + ".BranchExists",
                            Map.of("branch", "porelo/app", "at", "4d2e9a1"));
                });
        daemon.method(
                "Reject",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        replies.last(Map.of("rejected", "app", "told", true)));
        daemon.method(
                "Projects",
                Allowed.OWNER,
                (caller, parameters, replies) -> replies.last(Map.of("projects", List.of())));
        final List<Gate> opened = new java.util.ArrayList<>();
        final Decide decide =
                new Decide(
                        machine -> {
                            final Gate gate = new Gate(daemon.socketPath());
                            opened.add(gate);
                            return gate;
                        });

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
        daemon.method(
                "Approve",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        replies.last(Map.of("forwarded", "app", "branch", "porelo/app")));
        daemon.method(
                "Reject",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        replies.last(Map.of("rejected", "app", "told", true)));
        final List<Gate> closed = new CopyOnWriteArrayList<>();
        final Decide failingClose =
                new Decide(
                        machine -> new Gate(daemon.socketPath()),
                        gate -> {
                            closed.add(gate);
                            gate.close();
                            throw new GateException("Cannot close the connection to the daemon");
                        });

        assertThat(failingClose.approve(entry(), "porelo/app"))
                .as("the approval")
                .isEqualTo(new Decide.Forwarded("app onto porelo/app", null, null));
        assertThat(failingClose.reject(entry(), "why"))
                .as("the rejection")
                .isEqualTo(new Decide.Dropped(new Rejected(true, null)));
        assertThat(closed).as("the connections whose close failed").hasSize(2);
    }

    private Decide decide() {
        return new Decide(machine -> new Gate(daemon.socketPath()));
    }

    private Waiting.Entry entry() {
        return new Waiting.Entry(
                new Machine("m", dir.resolve("d.sock")),
                "p",
                "r",
                "u",
                "/m",
                new PendingPush("app", COMMIT, "s", "w", "at", "f", "I1", "", "C1", 1, null, null),
                0);
    }
}

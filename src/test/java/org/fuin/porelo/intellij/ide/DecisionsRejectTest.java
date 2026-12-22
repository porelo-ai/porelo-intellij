package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;

import com.intellij.notification.NotificationType;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.gate.PendingPush;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.usecase.Decide;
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

/**
 * A rejection against a stand-in daemon updates the person's projects only once the push was
 * dropped. Harm: a refused rejection updating them as if the push were gone.
 */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason =
                "its stand-in daemon, porelo-wire-varlink's VarlinkServer, makes its socket owner-only with POSIX permissions, which Windows has not")
class DecisionsRejectTest {

    private static final String COMMIT = "9119cf0a6a99d1e2b3c4d5e6f708192a3b4c5d6e";

    @TempDir Path dir;

    private VarlinkServer daemon;

    private final AtomicInteger dropped = new AtomicInteger();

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
            "A rejection refused as NewerPushWaits leaves the person's projects alone and closes the review as an error")
    void aMovedPushLeavesTheProjects() {
        daemon.method(
                "Reject",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    throw new VarlinkException(
                            Gate.INTERFACE + ".NewerPushWaits",
                            Map.of("name", "app", "reviewed", COMMIT));
                });

        final Decisions.Outcome outcome =
                Decisions.rejectNow(
                        decide(), entry(), "why", "Rejecting app", dropped::incrementAndGet);

        assertThat(dropped.get()).as("updates of the projects").isZero();
        assertThat(outcome.type()).as("how it is marked").isEqualTo(NotificationType.ERROR);
        assertThat(outcome.closes()).as("whether the review closes").isTrue();
    }

    @Test
    @DisplayName("A rejection that dropped the push updates the person's projects once")
    void aDroppedPushUpdatesTheProjects() {
        daemon.method(
                "Reject",
                Allowed.OWNER,
                (caller, parameters, replies) ->
                        replies.last(Map.of("rejected", "app", "told", true)));

        Decisions.rejectNow(decide(), entry(), "why", "Rejecting app", dropped::incrementAndGet);

        assertThat(dropped.get()).as("updates of the projects").isEqualTo(1);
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

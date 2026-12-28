package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.contracts.http.standin.HttpStandIn;
import org.fuin.porelo.intellij.DaemonDocuments;
import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.gate.GateException;
import org.fuin.porelo.intellij.gate.PausedException;
import org.fuin.porelo.intellij.gate.UnansweredException;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.machine.MachinesException;
import org.fuin.porelo.intellij.machine.UnreachedException;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Asks a machine again only where that may help and can do no harm: a refusal asked again is noise
 * at the daemon, and a lost connection not asked again shows a machine as gone.
 */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason =
                "its stand-in daemon, porelo-contracts-http-stand-in's HttpStandIn, makes its socket owner-only with POSIX permissions, which Windows has not")
class MachineCallsTest {

    private static final Duration PAUSE = Duration.ofMillis(20);

    @TempDir Path dir;

    private HttpStandIn daemon;

    private Machine machine;

    private final List<String> lines = new CopyOnWriteArrayList<>();

    private final List<Machine> changed = new CopyOnWriteArrayList<>();

    private final AtomicReference<Instant> clock =
            new AtomicReference<>(Instant.parse("2026-10-07T16:00:00Z"));

    @BeforeEach
    void startTheDaemon() throws Exception {
        daemon = HttpStandIn.at(dir.resolve("porelod.sock"));
        machine = new Machine("lab", daemon.socket());
    }

    @AfterEach
    void stopTheDaemon() {
        daemon.close();
    }

    @Test
    @DisplayName(
            "A read whose connection drops is asked again on a new gate and answers, and only the failed try and the wait are written down")
    void asksAgainAfterALostConnection() {
        final AtomicInteger asked = new AtomicInteger();
        daemon.on(
                org.fuin.porelo.contracts.daemon.taskcontrol.Operation.PROJECTS,
                (received, answering) -> {
                    if (asked.incrementAndGet() == 1) {
                        answering.breakOff();
                    } else {
                        answering.document(DaemonDocuments.projects(Map.of("projects", List.of())));
                    }
                });

        assertThat(calls(PAUSE).read(machine, "Reading lab", Gate::projects))
                .as("what the second try read")
                .isEmpty();
        assertThat(asked).as("how often the daemon was asked").hasValue(2);
        assertThat(lines).as("the lines").hasSize(2);
        assertThat(lines.get(0))
                .as("the failed try")
                .matches("Reading lab: try 1 failed after \\d+\\.\\d s: Projects failed: .+");
        assertThat(lines.get(1))
                .as("the wait")
                .matches("Reading lab: waits \\d+\\.\\d s before try 2");
    }

    @Test
    @DisplayName("A lost connection is tried three times and a silent daemon asked twice")
    void givesUpAfterItsTries() {
        assertThat(tries(new UnansweredException("lost", false, false, new Exception())))
                .as("tries of a lost connection")
                .isEqualTo(3);
        assertThat(tries(new UnreachedException("ssh ended")))
                .as("tries of a tunnel that does not come up")
                .isEqualTo(3);
        assertThat(tries(new UnansweredException("silent", true, true, new Exception())))
                .as("times a silent daemon is asked")
                .isEqualTo(2);
    }

    @Test
    @DisplayName(
            "A refusal and what this computer rules out are asked once, and no line is written")
    void neverAsksARefusalAgain() {
        assertThat(tries(new GateException("DecideItem was refused: NoSuchItem")))
                .as("times a refusal is asked")
                .isEqualTo(1);
        assertThat(tries(new MachinesException("names a host ssh would read as an option")))
                .as("times a machine that cannot be reached is tried")
                .isEqualTo(1);
        assertThat(lines).as("the lines").isEmpty();
    }

    @Test
    @Timeout(30)
    @DisplayName(
            "An interrupt while a read waits between two tries ends it at once, and nothing is asked afterwards")
    void anInterruptEndsTheWait() throws Exception {
        final AtomicInteger asked = new AtomicInteger();
        final AtomicReference<Throwable> ended = new AtomicReference<>();
        final AtomicReference<Boolean> flag = new AtomicReference<>();
        final Thread reading =
                Thread.ofVirtual()
                        .start(
                                () -> {
                                    try {
                                        calls(Duration.ofHours(1))
                                                .fetch(
                                                        machine,
                                                        "Reading lab",
                                                        () -> {
                                                            asked.incrementAndGet();
                                                            throw new UnreachedException("gone");
                                                        });
                                    } catch (RuntimeException ex) {
                                        ended.set(ex);
                                        flag.set(Thread.currentThread().isInterrupted());
                                    }
                                });
        while (lines.size() < 2) {
            Thread.sleep(5);
        }

        reading.interrupt();
        reading.join(Duration.ofSeconds(10));

        assertThat(ended.get())
                .as("what the interrupted read throws")
                .isInstanceOf(GateException.class)
                .hasMessage("Reading lab was interrupted");
        assertThat(flag.get()).as("the thread's interrupt, by which a cancel is told").isTrue();
        assertThat(asked).as("times it was asked").hasValue(1);
    }

    @Test
    @DisplayName("A gate that does not open is tried again, since nothing was sent yet")
    void opensAGateAgain() {
        final AtomicInteger opened = new AtomicInteger();
        final MachineCalls calls =
                new MachineCalls(
                        any -> {
                            if (opened.incrementAndGet() < 3) {
                                throw new UnreachedException("ssh ended");
                            }
                            return new Gate(any.socket());
                        },
                        any -> LimitFactors.DEFAULT,
                        lines::add,
                        changed::add,
                        clock::get,
                        PAUSE);

        assertThatThrownBy(() -> calls.open(machine).projects())
                .as("a call the caller makes on the gate, which the daemon does not know")
                .isInstanceOf(GateException.class);
        assertThat(opened).as("times the gate was opened").hasValue(3);
        assertThat(daemon.received()).as("calls sent").hasSize(1);
    }

    @Test
    @DisplayName(
            "After five calls without an answer nothing reaches the machine for a minute, a write included; then one call does, and an answer ends the pause")
    void pausesAndAsksOnce() {
        final MachineCalls calls = calls(PAUSE);
        final AtomicInteger asked = new AtomicInteger();
        for (int call = 1; call <= 5; call++) {
            assertThat(calls.pausedUntil(machine)).as("before call %s", call).isNull();
            fails(calls, asked);
        }
        final int before = asked.get();
        lines.clear();

        assertThat(calls.pausedUntil(machine))
                .as("until when it is paused")
                .isEqualTo(clock.get().plusSeconds(60));
        assertThatThrownBy(() -> calls.open(machine))
                .as("opening a gate to write")
                .isInstanceOf(PausedException.class)
                .hasMessageContaining("lab was not asked: it is paused until ")
                .hasMessageContaining("ssh ended");
        clock.updateAndGet(now -> now.plusSeconds(59));
        refused(calls);
        assertThat(asked).as("what reached the machine while it was paused").hasValue(before);
        assertThat(daemon.received()).as("calls the daemon got").isEmpty();
        assertThat(lines).as("lines of calls that were not made").isEmpty();

        clock.updateAndGet(now -> now.plusSeconds(1));
        fails(calls, asked);
        assertThat(asked).as("tries once the pause was over").hasValue(before + 1);
        assertThat(calls.pausedUntil(machine))
                .as("until when it is paused after that failed")
                .isEqualTo(clock.get().plusSeconds(60));
        refused(calls);

        clock.updateAndGet(now -> now.plusSeconds(60));
        assertThat(calls.fetch(machine, "Reading lab", () -> "read"))
                .as("the answer")
                .isEqualTo("read");
        assertThat(calls.pausedUntil(machine)).as("until when it is paused then").isNull();
        assertThat(lines)
                .as("the last line")
                .last()
                .isEqualTo("lab answers again; its pause is over");
        assertThat(changed).as("the beginnings and the end of the pause").hasSize(3);
    }

    @Test
    @DisplayName(
            "Only one call goes through when the pause is over, and a cancelled one is not lost")
    void letsExactlyOneThrough() {
        final MachineCalls calls = paused();

        calls.askNow(machine);
        final String answer =
                calls.fetch(
                        machine,
                        "Reading lab",
                        () -> {
                            refused(calls);
                            calls.askNow(machine);
                            refused(calls);
                            Thread.currentThread().interrupt();
                            return "cancelled later";
                        });
        assertThat(Thread.interrupted()).as("the interrupt").isTrue();
        assertThat(answer).as("the one call").isEqualTo("cancelled later");

        final MachineCalls again = paused();
        again.askNow(machine);
        assertThatThrownBy(
                        () ->
                                again.fetch(
                                        machine,
                                        "Reading lab",
                                        () -> {
                                            Thread.currentThread().interrupt();
                                            throw new UnreachedException("cancelled");
                                        }))
                .as("a cancelled call")
                .isInstanceOf(UnreachedException.class);
        assertThat(Thread.interrupted()).as("the interrupt").isTrue();
        assertThat(again.fetch(machine, "Reading lab", () -> "read"))
                .as("the call after the cancelled one")
                .isEqualTo("read");
    }

    @Test
    @DisplayName(
            "Asking a paused machine now brings one call, and its failure starts the pause anew")
    void askingNowBringsOneCall() {
        final MachineCalls calls = paused();
        final AtomicInteger asked = new AtomicInteger();
        clock.updateAndGet(now -> now.plusSeconds(10));

        calls.askNow(machine);
        fails(calls, asked);
        refused(calls);

        assertThat(asked).as("tries").hasValue(1);
        assertThat(calls.pausedUntil(machine))
                .as("until when it is paused")
                .isEqualTo(clock.get().plusSeconds(60));
    }

    @Test
    @DisplayName("A refusal is an answer: it never pauses a machine and starts the count over")
    void aRefusalNeverPauses() {
        final MachineCalls calls = calls(PAUSE);
        final AtomicInteger asked = new AtomicInteger();
        for (int call = 0; call < 12; call++) {
            if (call % 4 == 3) {
                assertThatThrownBy(
                                () ->
                                        calls.fetch(
                                                machine,
                                                "Reading lab",
                                                () -> {
                                                    throw new GateException("refused");
                                                }))
                        .isInstanceOf(GateException.class);
            } else {
                fails(calls, asked);
            }
        }
        assertThat(calls.pausedUntil(machine)).as("until when it is paused").isNull();
    }

    @Test
    @Timeout(30)
    @DisplayName(
            "An open stream does not hold the one call, and a stream waits for the end of the pause")
    void aStreamWaitsForTheEndOfThePause() throws Exception {
        final MachineCalls calls = paused();
        calls.askNow(machine);
        final Thread waiting =
                Thread.ofVirtual()
                        .start(
                                () -> {
                                    try {
                                        calls.awaitAnswering(machine);
                                    } catch (InterruptedException ex) {
                                        Thread.currentThread().interrupt();
                                    }
                                });
        assertThat(waiting.join(Duration.ofMillis(200))).as("ended while paused").isFalse();

        try (Gate stream = calls.connect(machine)) {
            assertThat(stream).as("the open stream's gate").isNotNull();
            assertThat(waiting.join(Duration.ofSeconds(10))).as("ended once it answers").isTrue();
            assertThat(calls.fetch(machine, "Reading lab", () -> "read"))
                    .as("a call while the stream is open")
                    .isEqualTo("read");
        }
    }

    @Test
    @DisplayName("Another machine under the same name is asked, whatever paused the one before")
    void anotherMachineOfTheNameStartsAnew() {
        final MachineCalls calls = paused();

        assertThat(
                        calls.fetch(
                                new Machine("lab", dir.resolve("other.sock")),
                                "Reading lab",
                                () -> "read"))
                .as("the answer of the machine listed now")
                .isEqualTo("read");
    }

    @Test
    @DisplayName("A read under way when other calls pause the machine is not tried again")
    void aReadUnderWayIsNotTriedAgainWhilePaused() {
        final MachineCalls calls = calls(PAUSE);
        final AtomicInteger tries = new AtomicInteger();

        assertThatThrownBy(
                        () ->
                                calls.fetch(
                                        machine,
                                        "Reading lab",
                                        () -> {
                                            tries.incrementAndGet();
                                            for (int call = 0; call < 5; call++) {
                                                fails(calls, new AtomicInteger());
                                            }
                                            throw new UnreachedException("ssh ended");
                                        }))
                .as("the read")
                .isInstanceOf(PausedException.class);

        assertThat(tries).as("its tries").hasValue(1);
        assertThat(calls.pausedUntil(machine))
                .as("until when the machine is paused, which that read does not end")
                .isEqualTo(clock.get().plusSeconds(60));
    }

    private MachineCalls paused() {
        final MachineCalls calls = calls(PAUSE);
        for (int call = 0; call < 5; call++) {
            fails(calls, new AtomicInteger());
        }
        refused(calls);
        return calls;
    }

    private void fails(MachineCalls calls, AtomicInteger asked) {
        assertThatThrownBy(
                        () ->
                                calls.fetch(
                                        machine,
                                        "Reading lab",
                                        () -> {
                                            asked.incrementAndGet();
                                            throw new UnreachedException("ssh ended");
                                        }))
                .as("a call no answer comes to")
                .isInstanceOf(UnreachedException.class);
    }

    private void refused(MachineCalls calls) {
        assertThatThrownBy(() -> calls.fetch(machine, "Reading lab", () -> "asked"))
                .as("a call while the machine is paused")
                .isInstanceOf(PausedException.class);
    }

    private int tries(RuntimeException failure) {
        final AtomicInteger tried = new AtomicInteger();
        assertThatThrownBy(
                        () ->
                                calls(PAUSE)
                                        .read(
                                                machine,
                                                "Reading lab",
                                                gate -> {
                                                    tried.incrementAndGet();
                                                    throw failure;
                                                }))
                .as("what the last try throws")
                .isSameAs(failure);
        return tried.get();
    }

    private MachineCalls calls(Duration pause) {
        return new MachineCalls(
                any -> new Gate(any.socket()),
                any -> LimitFactors.DEFAULT,
                lines::add,
                changed::add,
                clock::get,
                pause);
    }
}

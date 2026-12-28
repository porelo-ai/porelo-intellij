package org.fuin.porelo.intellij.ide;

import dev.failsafe.CircuitBreaker;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.concurrent.CountDownLatch;
import org.fuin.porelo.intellij.gate.PausedException;
import org.fuin.porelo.intellij.machine.Machine;
import org.jspecify.annotations.Nullable;

/**
 * Pauses one machine that gave no answer several calls in a row, lets one call through when the
 * pause is over, and ends the pause once the machine answers.
 */
final class MachineBreaker {

    /** How many calls in a row without an answer pause a machine. */
    static final int FAILURES = 5;

    /** Never reached: when the pause ends is told by the clock given, which a test can move. */
    private static final Duration UNTIMED = Duration.ofDays(10_000);

    /**
     * One call let through.
     *
     * @param turn Which of the breaker's states let it through.
     * @param only Whether it is the one call after a pause.
     */
    record Permit(int turn, boolean only) {}

    /** How a call ended, as far as it says whether the machine answers. */
    enum Ended {
        /** It answered, a refusal included. */
        ANSWERED,
        /** No answer came. */
        UNANSWERED,
        /** The machine was not really asked, as when the call was cancelled. */
        NEITHER
    }

    private record Pause(Instant until, String why) {}

    private final Machine machine;

    private final InstantSource clock;

    private final CircuitBreaker<Object> breaker =
            CircuitBreaker.builder()
                    .withFailureThreshold(FAILURES)
                    .withSuccessThreshold(1)
                    .withDelay(UNTIMED)
                    .build();

    private int turn;

    private @Nullable Pause pause;

    /** Open while the machine is not paused. */
    private CountDownLatch answering = new CountDownLatch(0);

    /**
     * Lets every call through until the machine gives no answer.
     *
     * @param machine The machine.
     * @param clock Tells the time.
     */
    MachineBreaker(Machine machine, InstantSource clock) {
        this.machine = machine;
        this.clock = clock;
    }

    Machine machine() {
        return machine;
    }

    /**
     * Lets a call through, or refuses it while the machine is paused.
     *
     * @return The permit, given back with {@link #ended}.
     * @throws PausedException If the machine is paused.
     */
    synchronized Permit enter() {
        final Pause paused = pause;
        if (paused == null) {
            return new Permit(turn, false);
        }
        if (breaker.isHalfOpen() || clock.instant().isBefore(paused.until())) {
            throw new PausedException(machine.name(), paused.until(), paused.why());
        }
        breaker.halfOpen();
        turn++;
        return new Permit(turn, true);
    }

    /**
     * Refuses another try of a call let through before the machine was paused.
     *
     * @param permit The call's permit.
     * @throws PausedException If the machine was paused meanwhile.
     */
    synchronized void again(Permit permit) {
        final Pause paused = pause;
        if (paused != null && permit.turn() != turn) {
            throw new PausedException(machine.name(), paused.until(), paused.why());
        }
    }

    /**
     * Takes a permit back.
     *
     * @param permit The permit.
     * @param how How its call ended.
     * @param why What came instead of an answer.
     * @param length How long a pause that begins now lasts.
     * @return Whether a pause began or ended with it.
     */
    synchronized boolean ended(Permit permit, Ended how, String why, Duration length) {
        final Pause paused = pause;
        if (how == Ended.ANSWERED) {
            // Whenever it was asked, it answers.
            breaker.recordSuccess();
            if (paused == null) {
                return false;
            }
            breaker.close();
            turn++;
            pause = null;
            answering.countDown();
            return true;
        }
        // A call let through before the last change says nothing of the machine since.
        if (permit.turn() != turn) {
            return false;
        }
        if (how == Ended.NEITHER) {
            if (permit.only() && paused != null) {
                breaker.open();
                turn++;
                pause = new Pause(clock.instant(), paused.why());
            }
            return false;
        }
        breaker.recordFailure();
        if (!breaker.isOpen()) {
            return false;
        }
        turn++;
        pause = new Pause(clock.instant().plus(length), why);
        if (answering.getCount() == 0) {
            answering = new CountDownLatch(1);
        }
        return true;
    }

    /** Ends the wait of a pause now, so the next call is let through as its one call. */
    synchronized void askNow() {
        final Pause paused = pause;
        if (paused != null && !breaker.isHalfOpen()) {
            pause = new Pause(clock.instant(), paused.why());
        }
    }

    /**
     * Returns until when the machine is paused.
     *
     * @return The time, or {@code null} when it is not.
     */
    synchronized @Nullable Instant until() {
        final Pause paused = pause;
        return paused == null ? null : paused.until();
    }

    /**
     * Waits until the machine is not paused.
     *
     * @throws InterruptedException If the thread was interrupted.
     */
    void awaitAnswering() throws InterruptedException {
        final CountDownLatch now;
        synchronized (this) {
            now = answering;
        }
        now.await();
    }

    /** Lets go of whoever waits for the machine, as it is no longer listed. */
    synchronized void drop() {
        answering.countDown();
    }
}

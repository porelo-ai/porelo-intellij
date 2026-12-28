package org.fuin.porelo.intellij.ide;

import dev.failsafe.Failsafe;
import dev.failsafe.FailsafeException;
import dev.failsafe.RetryPolicy;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.intellij.cache.UnfetchedException;
import org.fuin.porelo.intellij.gate.Causes;
import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.gate.GateException;
import org.fuin.porelo.intellij.gate.Gates;
import org.fuin.porelo.intellij.gate.UnansweredException;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.machine.UnreachedException;
import org.fuin.porelo.wire.LimitFactors;

/**
 * Asks machines, and asks again after a growing wait where no answer came. Only what reads or
 * connects is asked again; what a daemon refuses is an answer, and a call that writes is its
 * caller's, sent once on the gate opened here.
 */
final class MachineCalls implements Gates {

    /** How often a lost connection is tried, before the retries factor. */
    private static final int LOST = 3;

    /** How often a silent daemon is asked, and git fetches, before the retries factor. */
    private static final int SILENT = 2;

    /** The wait before the second try, doubled for each one after it, before the factor. */
    private static final Duration PAUSE = Duration.ofSeconds(1);

    /** The longest wait, as a multiple of the first. */
    private static final int LONGEST = 4;

    /** How much a wait differs by chance, so what failed together is not tried together. */
    private static final double JITTER = 0.25;

    private final Function<Machine, Gate> opening;

    private final Function<Machine, LimitFactors> factors;

    private final Consumer<String> lines;

    private final Duration pause;

    /**
     * Asks through the gates given.
     *
     * @param opening Opens a machine's gate, once.
     * @param factors The factors last read from a machine.
     * @param lines Takes a line for each failed try and each wait.
     */
    MachineCalls(
            Function<Machine, Gate> opening,
            Function<Machine, LimitFactors> factors,
            Consumer<String> lines) {
        this(opening, factors, lines, PAUSE);
    }

    // The wait given, so a test sees several tries without waiting seconds.
    MachineCalls(
            Function<Machine, Gate> opening,
            Function<Machine, LimitFactors> factors,
            Consumer<String> lines,
            Duration pause) {
        this.opening = opening;
        this.factors = factors;
        this.lines = lines;
        this.pause = pause;
    }

    @Override
    public Gate open(Machine machine) {
        return asked(machine, "Connecting to " + machine.name(), () -> opening.apply(machine));
    }

    @Override
    public <A> A read(Machine machine, String what, Function<Gate, A> work) {
        return asked(
                machine,
                what,
                () -> {
                    final Gate gate = opening.apply(machine);
                    try {
                        return work.apply(gate);
                    } finally {
                        Gates.closeQuietly(gate);
                    }
                });
    }

    @Override
    public <A> A fetch(Machine machine, String what, Supplier<A> work) {
        return asked(machine, what, work);
    }

    /**
     * Tells whether a call failed without any answer, so that asking again may bring one.
     *
     * @param failure Why it failed.
     * @return {@code false} for a refusal, an answer that cannot be read and what this computer or
     *     the list of machines rules out.
     */
    static boolean unanswered(Throwable failure) {
        return failure instanceof UnansweredException
                || failure instanceof UnreachedException
                || failure instanceof UnfetchedException;
    }

    private <A> A asked(Machine machine, String what, Supplier<A> call) {
        final LimitFactors by = factors.apply(machine);
        final AtomicInteger tried = new AtomicInteger();
        final AtomicInteger silent = new AtomicInteger();
        final Duration first = by.retryPause(pause);
        final RetryPolicy<A> again =
                RetryPolicy.<A>builder()
                        .handleIf(
                                failure ->
                                        unanswered(failure)
                                                && silent.get() < by.tries(SILENT)
                                                && !Thread.currentThread().isInterrupted())
                        .withMaxAttempts(by.tries(LOST))
                        .withBackoff(first, first.multipliedBy(LONGEST))
                        .withJitter(JITTER)
                        .onRetryScheduled(
                                next ->
                                        lines.accept(
                                                what
                                                        + ": waits "
                                                        + seconds(next.getDelay())
                                                        + " before try "
                                                        + (tried.get() + 1)))
                        .build();
        try {
            return Failsafe.with(again)
                    .get(
                            () -> {
                                final long start = System.nanoTime();
                                tried.incrementAndGet();
                                try {
                                    return call.get();
                                } catch (RuntimeException ex) {
                                    if (unanswered(ex) && !Thread.currentThread().isInterrupted()) {
                                        if (!(ex instanceof UnreachedException
                                                || ex instanceof UnansweredException lost
                                                        && !lost.silent())) {
                                            silent.incrementAndGet();
                                        }
                                        lines.accept(
                                                what
                                                        + ": try "
                                                        + tried.get()
                                                        + " failed after "
                                                        + seconds(
                                                                Duration.ofNanos(
                                                                        System.nanoTime() - start))
                                                        + ": "
                                                        + Failures.line(Causes.words(ex)));
                                    }
                                    throw ex;
                                }
                            });
        } catch (FailsafeException ex) {
            // An interrupt ended the wait between two tries; Failsafe set it again on the thread.
            throw new GateException(what + " was interrupted", ex);
        }
    }

    private static String seconds(Duration time) {
        return String.format(java.util.Locale.ROOT, "%.1f s", time.toMillis() / 1000.0);
    }
}

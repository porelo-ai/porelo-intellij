package org.fuin.porelo.intellij.ide;

import dev.failsafe.Failsafe;
import dev.failsafe.FailsafeException;
import dev.failsafe.RetryPolicy;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.intellij.cache.UnfetchedException;
import org.fuin.porelo.intellij.gate.Causes;
import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.gate.GateException;
import org.fuin.porelo.intellij.gate.Gates;
import org.fuin.porelo.intellij.gate.PausedException;
import org.fuin.porelo.intellij.gate.UnansweredException;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.machine.UnreachedException;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * Asks machines, and asks again after a growing wait where no answer came. Only what reads or
 * connects is asked again; what a daemon refuses is an answer, and a call that writes is its
 * caller's, sent once on the gate opened here. A machine that gave no answer several calls in a row
 * is paused: until its pause is over it is not asked at all, then once.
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

    /** How long a machine is paused, before the retries factor. */
    private static final Duration PAUSED = Duration.ofSeconds(60);

    private final Map<String, MachineBreaker> breakers = new ConcurrentHashMap<>();

    private final Function<Machine, Gate> opening;

    private final Function<Machine, LimitFactors> factors;

    private final Consumer<String> lines;

    private final Consumer<Machine> changed;

    private final InstantSource clock;

    private final Duration pause;

    /**
     * Asks through the gates given.
     *
     * @param opening Opens a machine's gate, once.
     * @param factors The factors last read from a machine.
     * @param lines Takes a line for each failed try, each wait and each change of a pause.
     * @param changed Is told of a machine whose pause began or ended, on the thread that asked it.
     */
    MachineCalls(
            Function<Machine, Gate> opening,
            Function<Machine, LimitFactors> factors,
            Consumer<String> lines,
            Consumer<Machine> changed) {
        this(opening, factors, lines, changed, InstantSource.system(), PAUSE);
    }

    // The clock and the wait given, so a test sees a pause end and several tries without waiting.
    MachineCalls(
            Function<Machine, Gate> opening,
            Function<Machine, LimitFactors> factors,
            Consumer<String> lines,
            Consumer<Machine> changed,
            InstantSource clock,
            Duration pause) {
        this.opening = opening;
        this.factors = factors;
        this.lines = lines;
        this.changed = changed;
        this.clock = clock;
        this.pause = pause;
    }

    @Override
    public Gate open(Machine machine) {
        return through(
                machine, "Connecting to " + machine.name(), true, () -> opening.apply(machine));
    }

    /**
     * Opens a gate for a stream, whose own wait takes the place of trying again. Only the opening
     * counts for a pause: the stream may then stay open for hours.
     *
     * @param machine The machine.
     * @return The gate; the caller closes it.
     */
    Gate connect(Machine machine) {
        return through(
                machine, "Connecting to " + machine.name(), false, () -> opening.apply(machine));
    }

    @Override
    public <A> A read(Machine machine, String what, Function<Gate, A> work) {
        return through(
                machine,
                what,
                true,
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
        return through(machine, what, true, work);
    }

    /**
     * Lets one call through to a machine at once if it is paused.
     *
     * @param machine The machine.
     */
    void askNow(Machine machine) {
        of(machine).askNow();
    }

    /**
     * Returns until when a machine is paused.
     *
     * @param machine The machine.
     * @return The time, or {@code null} when it is not.
     */
    @Nullable Instant pausedUntil(Machine machine) {
        return of(machine).until();
    }

    /**
     * Waits until a machine is not paused, or no longer listed.
     *
     * @param machine The machine.
     * @throws InterruptedException If the thread was interrupted.
     */
    void awaitAnswering(Machine machine) throws InterruptedException {
        of(machine).awaitAnswering();
    }

    /**
     * Forgets the pauses of all machines but those listed.
     *
     * @param listed The machines.
     */
    void only(Collection<Machine> listed) {
        breakers.values()
                .removeIf(
                        breaker -> {
                            if (listed.contains(breaker.machine())) {
                                return false;
                            }
                            breaker.drop();
                            return true;
                        });
    }

    // Another machine under the name, as after a change of the list, starts anew.
    private MachineBreaker of(Machine machine) {
        return Objects.requireNonNull(
                breakers.compute(
                        machine.name(),
                        (name, known) -> {
                            if (known != null && known.machine().equals(machine)) {
                                return known;
                            }
                            if (known != null) {
                                known.drop();
                            }
                            return new MachineBreaker(machine, clock);
                        }));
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

    private <A> A through(Machine machine, String what, boolean again, Supplier<A> call) {
        final MachineBreaker breaker = of(machine);
        final MachineBreaker.Permit permit = breaker.enter();
        if (permit.only()) {
            lines.accept(machine.name() + " is asked once after its pause");
        }
        MachineBreaker.Ended how = MachineBreaker.Ended.NEITHER;
        String why = "";
        try {
            final A answer = asked(breaker, permit, what, again && !permit.only(), call);
            how = MachineBreaker.Ended.ANSWERED;
            return answer;
        } catch (PausedException ex) {
            // Paused by other calls before its next try, which was not made.
            throw ex;
        } catch (RuntimeException ex) {
            if (!Thread.currentThread().isInterrupted()) {
                if (unanswered(ex)) {
                    how = MachineBreaker.Ended.UNANSWERED;
                    why = Causes.words(ex);
                } else if (ex instanceof GateException) {
                    how = MachineBreaker.Ended.ANSWERED;
                }
            }
            throw ex;
        } finally {
            if (breaker.ended(permit, how, why, factors.apply(machine).retryPause(PAUSED))) {
                said(machine, breaker, why);
            }
        }
    }

    private void said(Machine machine, MachineBreaker breaker, String why) {
        final Instant until = breaker.until();
        lines.accept(
                until == null
                        ? machine.name() + " answers again; its pause is over"
                        : machine.name()
                                + " is paused until "
                                + until.truncatedTo(ChronoUnit.SECONDS)
                                + ": "
                                + Failures.line(why));
        changed.accept(machine);
    }

    private <A> A asked(
            MachineBreaker breaker,
            MachineBreaker.Permit permit,
            String what,
            boolean again,
            Supplier<A> call) {
        final LimitFactors by = factors.apply(breaker.machine());
        final AtomicInteger tried = new AtomicInteger();
        final AtomicInteger silent = new AtomicInteger();
        final Duration first = by.retryPause(pause);
        final RetryPolicy<A> policy =
                RetryPolicy.<A>builder()
                        .handleIf(
                                failure ->
                                        unanswered(failure)
                                                && silent.get() < by.tries(SILENT)
                                                && !Thread.currentThread().isInterrupted())
                        .withMaxAttempts(again ? by.tries(LOST) : 1)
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
            return Failsafe.with(policy)
                    .get(
                            () -> {
                                breaker.again(permit);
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

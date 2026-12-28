package org.fuin.porelo.intellij.ide;

import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import org.fuin.porelo.intellij.gate.Causes;
import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.gate.Gates;
import org.fuin.porelo.intellij.gate.PausedException;
import org.fuin.porelo.intellij.machine.Machine;
import org.jspecify.annotations.Nullable;

/**
 * Follows one kind of stream of every machine listed, each on a thread of its own, and opens one
 * that ended again after a growing wait, or once the machine's pause is over.
 */
final class Streams {

    /** What is done with one machine's stream, however often it is opened again. */
    interface Followed {

        /**
         * Follows the stream until it ends.
         *
         * @param gate The gate to follow it at.
         * @param delivered Run with every answer.
         */
        void follow(Gate gate, Runnable delivered);

        /**
         * Is told that the stream ended.
         *
         * @param why Why, or {@code null} when the daemon ended it.
         */
        void ended(@Nullable String why);
    }

    private static final class One {

        private final Machine machine;

        private @Nullable Thread thread;

        private @Nullable Gate gate;

        private boolean over;

        One(Machine machine) {
            this.machine = machine;
        }

        // A gate opened while this ended is closed here, since ending it did not see it.
        synchronized boolean holds(Gate opened) {
            gate = opened;
            return !over;
        }

        synchronized boolean over() {
            return over;
        }

        void end() {
            final @Nullable Gate open;
            synchronized (this) {
                over = true;
                open = gate;
            }
            if (thread != null) {
                thread.interrupt();
            }
            if (open != null) {
                Gates.closeQuietly(open);
            }
        }
    }

    private final PoreloWatch watch;

    private final String kind;

    private final Function<Machine, Followed> followed;

    private final Map<String, One> streams = new HashMap<>();

    private boolean ended;

    /**
     * Follows nothing yet.
     *
     * @param watch The watch whose machines these are.
     * @param kind What the streams tell of, as a line in the log names it.
     * @param followed Makes what is done with a machine's stream.
     */
    Streams(PoreloWatch watch, String kind, Function<Machine, Followed> followed) {
        this.watch = watch;
        this.kind = kind;
        this.followed = followed;
    }

    /**
     * Follows the machines listed and ends the streams of all others.
     *
     * @param listed The machines.
     * @param gone Gets the name of each machine whose stream ended, also of one listed otherwise
     *     now, before that one's stream begins.
     */
    synchronized void only(Collection<Machine> listed, Consumer<String> gone) {
        if (ended) {
            return;
        }
        streams.values()
                .removeIf(
                        one -> {
                            if (listed.contains(one.machine)) {
                                return false;
                            }
                            one.end();
                            gone.accept(one.machine.name());
                            return true;
                        });
        for (final Machine machine : listed) {
            if (!streams.containsKey(machine.name())) {
                final One one = new One(machine);
                streams.put(machine.name(), one);
                one.thread =
                        Thread.ofVirtual()
                                .name("Porelo " + kind + " of " + machine.name())
                                .unstarted(() -> run(one));
                one.thread.start();
            }
        }
    }

    /** Ends every stream and follows no more. */
    synchronized void end() {
        ended = true;
        streams.values().forEach(One::end);
        streams.clear();
    }

    private void run(One one) {
        final Machine machine = one.machine;
        final Followed told = followed.apply(machine);
        final Reopening reopening = new Reopening();
        try {
            while (!one.over()) {
                watch.calls().awaitAnswering(machine);
                @Nullable String why = null;
                try {
                    follow(one, told, reopening);
                } catch (PausedException ex) {
                    // Paused since; its end is waited for.
                    continue;
                } catch (RuntimeException ex) {
                    why = Causes.words(ex);
                }
                if (one.over()) {
                    return;
                }
                final Duration wait = reopening.next(watch.factorsOf(machine));
                PoreloWatch.LOG.info(
                        "The stream of "
                                + kind
                                + " of "
                                + machine.name()
                                + " ended"
                                + (why == null ? "" : ": " + Failures.line(why))
                                + "; it is opened again after "
                                + wait.toSeconds()
                                + " s");
                told.ended(why);
                Thread.sleep(wait);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private void follow(One one, Followed told, Reopening reopening) {
        final Gate gate = watch.calls().connect(one.machine);
        try {
            if (one.holds(gate)) {
                told.follow(gate, reopening::delivered);
            }
        } finally {
            Gates.closeQuietly(gate);
        }
    }
}

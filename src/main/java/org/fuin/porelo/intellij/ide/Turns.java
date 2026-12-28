package org.fuin.porelo.intellij.ide;

import java.util.HashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Runs work for several machines side by side and for one machine in turn, each on a thread of its
 * own. Work asked for while the machine's last still runs is done once after it, however often it
 * was asked for, so a silent machine gathers no queue.
 */
final class Turns {

    private static final class Turn {

        private final Thread thread;

        private @Nullable Runnable next;

        Turn(Thread thread) {
            this.thread = thread;
        }
    }

    private final String name;

    private final Map<String, Turn> turns = new HashMap<>();

    private boolean ended;

    /**
     * Runs nothing yet.
     *
     * @param name What the threads are named by, before the machine.
     */
    Turns(String name) {
        this.name = name;
    }

    /**
     * Runs work for a machine, now or once what runs for it has ended.
     *
     * @param machine The machine's name.
     * @param work The work; it says itself what failed.
     */
    synchronized void ask(String machine, Runnable work) {
        if (ended) {
            return;
        }
        final Turn running = turns.get(machine);
        if (running != null) {
            running.next = work;
            return;
        }
        final Thread thread =
                Thread.ofVirtual().name(name + machine).unstarted(() -> run(machine, work));
        turns.put(machine, new Turn(thread));
        thread.start();
    }

    /** Interrupts what runs and runs nothing more. */
    synchronized void end() {
        ended = true;
        turns.values().forEach(turn -> turn.thread.interrupt());
    }

    private void run(String machine, Runnable first) {
        @Nullable Runnable work = first;
        while (work != null) {
            try {
                work.run();
            } catch (RuntimeException ex) {
                PoreloWatch.LOG.warn(name + machine + " failed", ex);
            }
            work = next(machine);
        }
    }

    private synchronized @Nullable Runnable next(String machine) {
        final Turn turn = turns.get(machine);
        final @Nullable Runnable next = turn == null || ended ? null : turn.next;
        if (next == null) {
            turns.remove(machine);
        } else if (turn != null) {
            turn.next = null;
        }
        return next;
    }
}

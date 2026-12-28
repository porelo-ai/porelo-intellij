package org.fuin.porelo.intellij.ide;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.intellij.gate.Causes;
import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.gate.Gates;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.machine.Machine;
import org.jspecify.annotations.Nullable;

/**
 * Holds the per-machine streams of projects and reads a machine again when its pending work
 * changes.
 */
final class ProjectStreams {

    private final PoreloWatch watch;

    private final java.util.Set<Gate> streaming;

    /** The machines whose stream of projects is followed, by name, each on a thread of its own. */
    private final Map<String, Thread> streams = new java.util.concurrent.ConcurrentHashMap<>();

    ProjectStreams(PoreloWatch watch, java.util.Set<Gate> streaming) {
        this.watch = watch;
        this.streaming = streaming;
    }

    void follow(Machine machine) {
        streams.computeIfAbsent(
                machine.name(),
                name ->
                        Thread.ofVirtual()
                                .name("Porelo watch of " + name)
                                .start(() -> stream(machine)));
    }

    private void stream(Machine machine) {
        final Reopening reopening = new Reopening();
        // Kept across a stream that is opened again, so what moved meanwhile is read.
        final java.util.concurrent.atomic.AtomicReference<
                        @Nullable List<org.fuin.porelo.intellij.gate.Project>>
                seen = new java.util.concurrent.atomic.AtomicReference<>();
        try {
            while (!watch.disposed() && PoreloWatch.listed(machine)) {
                Gate gate = null;
                try {
                    gate = watch.opened(machine);
                    streaming.add(gate);
                    gate.watch(
                            projects -> {
                                reopening.delivered();
                                final List<org.fuin.porelo.intellij.gate.Project> before =
                                        seen.getAndSet(projects);
                                if (before != null && Waiting.pendingMoved(before, projects)) {
                                    watch.read(machine);
                                }
                            });
                } catch (RuntimeException ex) {
                    PoreloWatch.LOG.info(
                            "The stream of projects of "
                                    + machine.name()
                                    + " ended: "
                                    + Failures.line(Causes.words(ex)));
                } finally {
                    if (gate != null) {
                        streaming.remove(gate);
                        Gates.closeQuietly(gate);
                    }
                }
                if (watch.disposed()) {
                    return;
                }
                // A stream that ended may be a daemon that went; reading it again says so.
                watch.read(machine);
                final Duration wait = reopening.next(watch.factorsOf(machine));
                PoreloWatch.LOG.info(
                        "The stream of projects of "
                                + machine.name()
                                + " waits "
                                + wait.toSeconds()
                                + " s before it is opened again");
                Thread.sleep(wait.toMillis());
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            streams.remove(machine.name());
        }
    }
}

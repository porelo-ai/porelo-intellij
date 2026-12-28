package org.fuin.porelo.intellij.ide;

import java.util.List;
import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.gate.Project;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.machine.Machine;
import org.jspecify.annotations.Nullable;

/** Reads a machine again when its stream of projects says that its pending work changed. */
final class ProjectStreams implements Streams.Followed {

    private final PoreloWatch watch;

    private final Machine machine;

    /** Kept across a stream that is opened again, so what moved meanwhile is read. */
    private @Nullable List<Project> seen;

    ProjectStreams(PoreloWatch watch, Machine machine) {
        this.watch = watch;
        this.machine = machine;
    }

    @Override
    public void follow(Gate gate, Runnable delivered) {
        gate.watch(
                projects -> {
                    delivered.run();
                    final @Nullable List<Project> before = seen;
                    seen = projects;
                    if (before != null && Waiting.pendingMoved(before, projects)) {
                        watch.read(machine);
                    }
                });
    }

    // A stream that ended may be a daemon that went; reading it again says so.
    @Override
    public void ended(@Nullable String why) {
        watch.read(machine);
    }
}

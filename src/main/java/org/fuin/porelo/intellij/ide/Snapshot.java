package org.fuin.porelo.intellij.ide;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.machine.Machines;
import org.jspecify.annotations.Nullable;

/**
 * What the watch last read.
 *
 * @param waiting What waits, and which machines did not answer.
 * @param unreadable Why the machines could not be read at all, or {@code null} when they could.
 * @param at When it was read, or {@code null} before the first read.
 * @param machines The machines listed now, the only ones whose answers count.
 */
public record Snapshot(
        Waiting waiting, @Nullable String unreadable, @Nullable Instant at, Set<Machine> machines) {

    /** Nothing read yet. */
    public static final Snapshot NONE = new Snapshot(Waiting.NONE, null, null, Set.of());

    /**
     * Says what the push an open review shows is now, as {@link Waiting#now} does, and unknown when
     * nothing was read yet, the last read failed or its machine is listed no longer or otherwise
     * now: what is known then is older than the review, or another machine's.
     *
     * @param shown The push as the review was opened with it.
     * @return What it is now.
     */
    public Waiting.Now now(Waiting.Entry shown) {
        return at == null || unreadable != null || !machines.contains(shown.machine())
                ? new Waiting.Now.Unknown()
                : waiting.now(shown);
    }

    /**
     * Returns this with the machines listed now. It stays unread until the first machine answered,
     * as long as one is to be asked.
     *
     * @param listed The machines.
     * @return The new snapshot.
     */
    Snapshot listed(Machines.Listed listed) {
        return new Snapshot(
                waiting.listed(listed),
                null,
                at == null && !listed.machines().isEmpty() ? null : Instant.now(),
                Set.copyOf(listed.machines()));
    }

    /**
     * Returns this with why the machines cannot be read, keeping what was read before.
     *
     * @param why Why.
     * @return The new snapshot.
     */
    Snapshot unlisted(String why) {
        return new Snapshot(waiting, why, Instant.now(), machines);
    }

    /**
     * Returns this with what one machine answered, or that it did not.
     *
     * @param machine The machine's name.
     * @param read What reading it alone said.
     * @return The new snapshot.
     */
    Snapshot with(String machine, Waiting read) {
        return new Snapshot(
                waiting.withMachine(machine, read), unreadable, Instant.now(), machines);
    }

    /**
     * Returns this with one machine waited on, which is no answer yet.
     *
     * @param machine The machine's name.
     * @return The new snapshot.
     */
    Snapshot waitedOn(String machine) {
        return new Snapshot(waiting.waitedOn(machine), unreadable, at, machines);
    }

    /**
     * Tells whether something else is shown than before; when it was read is not shown.
     *
     * @param before The snapshot before.
     * @return Whether anybody has to be told.
     */
    boolean differs(Snapshot before) {
        return (at == null) != (before.at == null)
                || !Objects.equals(unreadable, before.unreadable)
                || !waiting.equals(before.waiting);
    }
}

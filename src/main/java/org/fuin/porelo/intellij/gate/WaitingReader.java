package org.fuin.porelo.intellij.gate;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.fuin.porelo.intellij.gate.Waiting.Entry;
import org.fuin.porelo.intellij.gate.Waiting.Silent;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.machine.Machines;

/** Reads the waiting pushes and their rankings from the gates of the listed machines. */
public final class WaitingReader {

    private WaitingReader() {}

    /**
     * Asks every machine the plugin reaches what waits at its gates, as {@link #read(List,
     * Function)} does, and says the entries it keeps but does not reach after the machines that did
     * not answer.
     *
     * @param listed The machines, as porelo-connections' list names them.
     * @param connect Opens a gate to a machine.
     * @return What waits, and who did not answer or is not reached.
     */
    public static Waiting read(Machines.Listed listed, Function<Machine, Gate> connect) {
        return read(listed, connect, Waiting.NONE, FailureLog.NONE);
    }

    /**
     * Asks every machine the plugin reaches what waits, as {@link #read(Machines.Listed, Function)}
     * does, taking how far a push reaches from what was read before where it is the same push at
     * the same commit.
     *
     * @param listed The machines, as porelo-connections' list names them.
     * @param connect Opens a gate to a machine.
     * @param before What was read last.
     * @param failures Notes a machine that did not answer.
     * @return What waits, and who did not answer or is not reached.
     */
    public static Waiting read(
            Machines.Listed listed,
            Function<Machine, Gate> connect,
            Waiting before,
            FailureLog failures) {
        final Waiting read = read(listed.machines(), connect, before, failures);
        final List<Silent> silent = new ArrayList<>(read.silent());
        final Set<String> asked = new HashSet<>(read.asked());
        listed.unreachable()
                .forEach(
                        entry -> {
                            silent.add(new Silent(entry.name(), entry.why()));
                            asked.add(entry.name());
                        });
        return new Waiting(read.pushes(), silent, asked);
    }

    /**
     * Asks every machine what waits at its gates.
     *
     * <p>Only a repository that says something waits is asked what; each push is reviewed for its
     * ranking. A machine that fails anywhere is silent as a whole, so its list is never shown half
     * read.
     *
     * @param machines The machines.
     * @param connect Opens a gate to a machine; the caller keeps what it needs, such as a tunnel,
     *     and this closes only the gate.
     * @return What waits, and who did not answer.
     */
    public static Waiting read(List<Machine> machines, Function<Machine, Gate> connect) {
        return read(machines, connect, Waiting.NONE, FailureLog.NONE);
    }

    /**
     * Asks machines what waits at their gates, as {@link #read(List, Function)} does, taking how
     * far a push reaches from what was read before where it is the same push at the same commit.
     *
     * @param machines The machines.
     * @param connect Opens a gate to a machine.
     * @param before What was read last.
     * @param failures Notes a machine that did not answer.
     * @return What waits, and who did not answer.
     */
    public static Waiting read(
            List<Machine> machines,
            Function<Machine, Gate> connect,
            Waiting before,
            FailureLog failures) {
        final java.util.Map<String, Integer> known = new java.util.HashMap<>();
        before.pushes().forEach(entry -> known.put(entry.key(), entry.farReaching()));
        final List<Entry> pushes = new ArrayList<>();
        final List<Silent> silent = new ArrayList<>();
        for (final Machine machine : machines) {
            final List<Entry> read;
            Gate gate = null;
            try {
                gate = connect.apply(machine);
                read = atOnceMore(machine, gate, known);
            } catch (RuntimeException ex) {
                // An interrupted read is no machine that did not answer; it is given up whole.
                if (Thread.currentThread().isInterrupted()) {
                    throw new GateException("Interrupted while reading what waits", ex);
                }
                silent.add(
                        new Silent(
                                machine.name(),
                                "does not answer: "
                                        + failures.failed(
                                                "Reading what waits on " + machine.name(), ex)));
                continue;
            } finally {
                if (gate != null) {
                    close(gate);
                }
            }
            pushes.addAll(read);
        }
        pushes.sort(Comparator.comparing((Entry entry) -> entry.push().at()).reversed());
        return new Waiting(
                pushes, silent, machines.stream().map(Machine::name).collect(Collectors.toSet()));
    }

    // A machine read in full stays read, even if closing its connection then fails.
    private static void close(Gate gate) {
        try {
            gate.close();
        } catch (RuntimeException ex) {
            // See above.
        }
    }

    // A push that moved while its review's pages were read is listed anew at its new commit; one
    // that moves again leaves the machine unread, saying why.
    private static List<Entry> atOnceMore(
            Machine machine, Gate gate, java.util.Map<String, Integer> known) {
        try {
            return at(machine, gate, known);
        } catch (MovedSinceReviewException moved) {
            return at(machine, gate, known);
        }
    }

    private static List<Entry> at(
            Machine machine, Gate gate, java.util.Map<String, Integer> known) {
        final List<Entry> pushes = new ArrayList<>();
        for (final Project project : gate.projects()) {
            for (final Project.Repository repository : project.repositories()) {
                if (repository.pending() == 0) {
                    continue;
                }
                final Gate.Pending pending = gate.pending(project.name(), repository.name());
                for (final PendingPush push : pending.pushes()) {
                    final Entry unranked =
                            new Entry(
                                    machine,
                                    project.name(),
                                    repository.name(),
                                    pending.mirror(),
                                    push,
                                    0);
                    // A push at the same commit changes the same files: its whole diff is read
                    // once, not on every read.
                    final Integer ranked = known.get(unranked.key());
                    final int farReaching =
                            ranked != null
                                    ? ranked
                                    : (int)
                                            gate
                                                    .review(
                                                            project.name(),
                                                            repository.name(),
                                                            push.name(),
                                                            push.commit())
                                                    .files()
                                                    .stream()
                                                    .filter(Review.File::farReaching)
                                                    .count();
                    pushes.add(
                            new Entry(
                                    machine,
                                    project.name(),
                                    repository.name(),
                                    pending.mirror(),
                                    push,
                                    farReaching));
                }
            }
        }
        return pushes;
    }
}

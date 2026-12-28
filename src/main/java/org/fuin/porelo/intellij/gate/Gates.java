package org.fuin.porelo.intellij.gate;

import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.intellij.machine.Machine;

/**
 * Opens the gates of machines. What only reads is given as work to do with a gate, so that whoever
 * opens the gate may do it again on a new one: a gate whose call got no answer is closed for good.
 */
@FunctionalInterface
public interface Gates {

    /**
     * Opens the gate of a machine, through a tunnel when it needs one.
     *
     * @param machine The machine.
     * @return The gate; the caller closes it.
     * @throws GateException If the daemon cannot be reached.
     */
    Gate open(Machine machine);

    /**
     * Reads from a machine's gate and closes it.
     *
     * @param <A> What is read.
     * @param machine The machine.
     * @param what What is read, as a line in the log starts.
     * @param work Reads it; it changes nothing at the daemon, since it may run more than once.
     * @return What was read.
     */
    default <A> A read(Machine machine, String what, Function<Gate, A> work) {
        final Gate gate = open(machine);
        try {
            return work.apply(gate);
        } finally {
            closeQuietly(gate);
        }
    }

    /**
     * Fetches with git from a mirror on a machine.
     *
     * @param <A> What the fetch gives.
     * @param machine The machine.
     * @param what What is fetched, as a line in the log starts.
     * @param work Fetches it; it may run more than once.
     * @return What the fetch gave.
     */
    default <A> A fetch(Machine machine, String what, Supplier<A> work) {
        return work.get();
    }

    /**
     * Closes a gate whose work is done: what was read stays read, even if closing then fails.
     *
     * @param gate The gate.
     */
    static void closeQuietly(Gate gate) {
        try {
            gate.close();
        } catch (RuntimeException ex) {
            // See above.
        }
    }
}

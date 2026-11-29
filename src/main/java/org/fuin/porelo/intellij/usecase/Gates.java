package org.fuin.porelo.intellij.usecase;

import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.machine.Machine;

/** Opens the gate of a machine. */
@FunctionalInterface
public interface Gates {

    /**
     * Opens the gate of a machine, through a tunnel when it needs one.
     *
     * @param machine The machine.
     * @return The gate; the caller closes it.
     * @throws org.fuin.porelo.intellij.gate.GateException If the daemon cannot be reached.
     */
    Gate open(Machine machine);
}

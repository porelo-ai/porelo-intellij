package org.fuin.porelo.intellij.machine;

/**
 * A tunnel, relay or WSL bridge to a machine did not come up. It may the next time, unlike one the
 * list of machines or this computer rules out.
 */
public final class UnreachedException extends MachinesException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates it.
     *
     * @param message Which machine, and what ssh or {@code wsl.exe} said.
     */
    public UnreachedException(String message) {
        super(message);
    }
}

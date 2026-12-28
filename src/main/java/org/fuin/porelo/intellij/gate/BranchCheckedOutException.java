package org.fuin.porelo.intellij.gate;

/**
 * Approving was refused because the branch the work would come onto is checked out: nothing was
 * written, since that would move a branch under the person's files.
 */
public final class BranchCheckedOutException extends GateException {

    private static final long serialVersionUID = 1L;

    private final String branch;

    /**
     * Creates it.
     *
     * @param branch The branch that is checked out.
     * @param checkout Where it is checked out, on the daemon's machine.
     * @param cause What the daemon refused with.
     */
    public BranchCheckedOutException(String branch, String checkout, Throwable cause) {
        super(
                branch
                        + " is checked out in "
                        + checkout
                        + ". Nothing was written. Name another branch, or check out another one"
                        + " there and approve again.",
                cause);
        this.branch = branch;
    }

    /**
     * Returns the branch that is checked out.
     *
     * @return Its name.
     */
    public String branch() {
        return branch;
    }
}

package org.fuin.porelo.intellij.gate;

/**
 * No answer came: the connection was lost or the daemon stayed silent. A refusal the daemon names
 * is an answer, and never this.
 */
public final class UnansweredException extends GateException {

    private static final long serialVersionUID = 1L;

    private final boolean silent;

    private final boolean sent;

    /**
     * Creates it.
     *
     * @param message What was asked, and what came instead of an answer.
     * @param silent Whether the time ran out, rather than the connection being lost.
     * @param sent Whether the daemon may have got the call, and so may have done what it asks.
     * @param cause What failed.
     */
    public UnansweredException(String message, boolean silent, boolean sent, Throwable cause) {
        super(message, cause);
        this.silent = silent;
        this.sent = sent;
    }

    /**
     * Tells whether the daemon stayed silent until the time ran out.
     *
     * @return {@code false} when the connection was lost.
     */
    public boolean silent() {
        return silent;
    }

    /**
     * Tells whether the daemon may have done what was asked.
     *
     * @return {@code false} only when nothing was sent.
     */
    public boolean sent() {
        return sent;
    }
}

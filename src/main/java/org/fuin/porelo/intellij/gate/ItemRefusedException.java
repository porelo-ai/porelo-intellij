package org.fuin.porelo.intellij.gate;

/**
 * The daemon refused a decision on a held item, or a change of its text, for a reason it named;
 * nothing was decided or changed, and the message says why in words.
 */
public final class ItemRefusedException extends GateException {

    private static final long serialVersionUID = 1L;

    private final String reason;

    private final String id;

    /**
     * Creates it.
     *
     * @param reason The daemon's error, without its interface, such as {@code DigestChanged}.
     * @param id The item's id, as the error named it, or {@code ""} where it named none.
     * @param message Why, in words.
     * @param cause What the daemon refused with.
     */
    public ItemRefusedException(String reason, String id, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
        this.id = id;
    }

    /**
     * Returns the daemon's error.
     *
     * @return Its name, without the interface.
     */
    public String reason() {
        return reason;
    }

    /**
     * Returns the item the error named.
     *
     * @return Its id, or {@code ""} where it named none.
     */
    public String id() {
        return id;
    }
}

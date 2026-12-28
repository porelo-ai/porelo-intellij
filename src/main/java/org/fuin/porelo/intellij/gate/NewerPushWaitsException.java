package org.fuin.porelo.intellij.gate;

import org.jspecify.annotations.Nullable;

/**
 * A reject was refused because the push under its name is no longer the commit that was shown:
 * nothing was discarded, recorded or told, and what waits now has to be read before it can be
 * decided on.
 */
public final class NewerPushWaitsException extends GateException {

    private static final long serialVersionUID = 1L;

    private final String reviewed;

    private final @Nullable String now;

    /**
     * Creates it.
     *
     * @param name The push.
     * @param reviewed The commit that was shown.
     * @param now The commit that waits under the name now; {@code null} when nothing waits any
     *     more.
     * @param cause What the daemon refused with.
     */
    public NewerPushWaitsException(
            String name, String reviewed, @Nullable String now, Throwable cause) {
        super(
                now == null
                        ? name
                                + " no longer waits as "
                                + reviewed
                                + ", and nothing waits under that name now; nothing was discarded"
                        : name
                                + " moved from "
                                + reviewed
                                + " to "
                                + now
                                + " after it was shown; nothing was discarded",
                cause);
        this.reviewed = reviewed;
        this.now = now;
    }

    /**
     * Returns the commit that was shown.
     *
     * @return Its full id.
     */
    public String reviewed() {
        return reviewed;
    }

    /**
     * Returns the commit that waits under the push's name now.
     *
     * @return Its full id; {@code null} when nothing waits any more.
     */
    public @Nullable String now() {
        return now;
    }
}

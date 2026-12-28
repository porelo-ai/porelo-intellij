package org.fuin.porelo.intellij.cache;

import org.jspecify.annotations.Nullable;

/** The cache could not do what it was asked; the message says what git said. */
public class CacheException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates it.
     *
     * @param message What failed, and what git said.
     */
    public CacheException(String message) {
        super(message);
    }

    /**
     * Creates it with its cause.
     *
     * @param message What failed.
     * @param cause What failed underneath.
     */
    public CacheException(String message, @Nullable Throwable cause) {
        super(message, cause);
    }
}

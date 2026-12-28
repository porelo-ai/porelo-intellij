package org.fuin.porelo.intellij.cache;

/**
 * git got nothing from a mirror. git does not say apart why, so this is a lost connection as well
 * as a mirror that refuses.
 */
public final class UnfetchedException extends CacheException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates it.
     *
     * @param failed The failed git, whose words these are.
     */
    UnfetchedException(CacheException failed) {
        super(String.valueOf(failed.getMessage()), failed.getCause());
    }
}

package org.fuin.porelo.intellij.usecase;

import org.fuin.porelo.intellij.cache.ReviewCache;
import org.fuin.porelo.intellij.machine.Machine;

/** The plugin's own cache, with the waits of the machine it reads from. */
public interface Caches {

    /**
     * Returns the cache with the waits of a machine's daemon.
     *
     * @param machine The machine a push waits on.
     * @return The cache.
     */
    ReviewCache of(Machine machine);

    /**
     * Returns the cache with the widest waits of every machine, for a repository of the person's,
     * which comes from no one machine.
     *
     * @return The cache.
     */
    ReviewCache local();
}

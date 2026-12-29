package org.fuin.porelo.intellij.cache;

import org.jspecify.annotations.Nullable;

/**
 * What the gate read a waiting push against, as its review names it.
 *
 * @param commit The full commit, which the push's history need not hold; {@code ""} for the push's
 *     whole history.
 * @param branch The branch the commit was read from; {@code null} where the gate names none.
 */
public record Base(String commit, @Nullable String branch) {}

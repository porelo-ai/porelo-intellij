package org.fuin.porelo.intellij.gate;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * What one answer of a machine's stream of tasks says of their held items. Two answers that are
 * equal list the same items; the counts alone do not say so, since an item released and come back
 * between two answers leaves them as they were.
 *
 * @param counts How many items each task holds, by its name; {@code null} where the daemon cannot
 *     read them.
 * @param revisions The daemon's mark of what each task's list holds, by its name, compared for
 *     equality alone; without a task whose daemon names none.
 * @param protections Which protection each task lacks, by its name.
 */
public record HeldState(
        Map<String, @Nullable Integer> counts,
        Map<String, String> revisions,
        Map<String, Protection> protections) {

    /**
     * Copies the maps.
     *
     * @param counts Each task's count.
     * @param revisions Each task's revision.
     * @param protections Which protection each task lacks.
     */
    public HeldState {
        // Map.copyOf refuses the null of an unknown count.
        counts = Collections.unmodifiableMap(new LinkedHashMap<>(counts));
        revisions = Map.copyOf(revisions);
        protections = Map.copyOf(protections);
    }
}

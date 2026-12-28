package org.fuin.porelo.intellij.gate;

import org.jspecify.annotations.Nullable;

/**
 * The file a held comment stands on, on both sides of the change the comment was written for.
 *
 * @param commit The full id of the commit the comment's lines are of, the new side.
 * @param base The full id of the commit it is compared with, the old side; {@code null} when the
 *     work has none to compare with.
 * @param before The file on the old side; {@code null} when that side has no such file.
 * @param after The file on the new side; {@code null} when that side has no such file.
 */
public record HeldFile(
        String commit, @Nullable String base, @Nullable Content before, @Nullable Content after) {

    /**
     * Returns one side.
     *
     * @param side {@code old} or {@code new}, as an anchor names it.
     * @return The file there, or {@code null} when that side has none.
     */
    public @Nullable Content on(String side) {
        return side.equals("old") ? before : after;
    }

    /** A file on one side: its bytes, or why the daemon does not give them. */
    public sealed interface Content {

        /**
         * The whole file.
         *
         * @param bytes Its bytes, in whatever encoding it has.
         */
        @SuppressWarnings("ArrayRecordComponent")
        record Whole(byte[] bytes) implements Content {}

        /**
         * A file that is there and not shown.
         *
         * @param reason The daemon's word for why, such as {@code tooLarge}; one this plugin does
         *     not know is possible.
         */
        record Withheld(String reason) implements Content {}
    }
}

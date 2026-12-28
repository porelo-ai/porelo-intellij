package org.fuin.porelo.intellij.ide;

import java.util.List;
import org.fuin.porelo.intellij.gate.HeldItem;
import org.jspecify.annotations.Nullable;

/**
 * A held item whose text the person is changing: what a refresh of the list leaves of it. What was
 * typed stays until it is saved, given up, or the item is held no longer.
 *
 * @param machine The machine that holds it.
 * @param item The item as it was shown when the edit began; its digest goes with a save, so an item
 *     changed elsewhere meanwhile is not overwritten unseen.
 */
record HeldEdit(String machine, HeldItem item) {

    /** What a refresh leaves of an edit. */
    sealed interface Refreshed {}

    /**
     * The edit goes on.
     *
     * @param listed The item as it is listed now, to be chosen in the list; {@code null} while its
     *     task's holds cannot be read.
     */
    record GoesOn(@Nullable HeldItem listed) implements Refreshed {}

    /**
     * The edit ends, as the item is held no longer or may stand at the forge already.
     *
     * @param words What the person is told.
     */
    record Ended(String words) implements Refreshed {}

    /**
     * Returns what a refresh of the held items leaves of this edit.
     *
     * @param held The items as read now.
     * @return Whether it goes on.
     */
    Refreshed after(Held held) {
        final @Nullable HeldItem listed =
                held.items().getOrDefault(machine, List.of()).stream()
                        .filter(this::same)
                        .findFirst()
                        .orElse(null);
        if (listed != null && listed.mayStand()) {
            return new Ended(
                    "Item "
                            + item.id()
                            + " was released elsewhere and may stand at the forge, so its text can"
                            + " no longer be changed. The text you typed was not saved.");
        }
        if (listed != null
                || held.unreadable().containsKey(machine)
                || held.cannotRead().getOrDefault(machine, List.of()).contains(item.task())) {
            return new GoesOn(listed);
        }
        return new Ended(
                "Item "
                        + item.id()
                        + " is no longer held: it was decided elsewhere or lapsed. The text you"
                        + " typed was not saved.");
    }

    // By its place and id alone: another digest is the same item with another text.
    private boolean same(HeldItem other) {
        return other.task().equals(item.task()) && other.id().equals(item.id());
    }

    /**
     * Returns what a person is told once the text was saved.
     *
     * @param changed The item as the daemon holds it now.
     * @return One sentence.
     */
    static String saved(HeldItem changed) {
        return "Saved item "
                + changed.id()
                + ", now "
                + changed.digest()
                + "; nothing was sent, so release it when it should go out";
    }
}

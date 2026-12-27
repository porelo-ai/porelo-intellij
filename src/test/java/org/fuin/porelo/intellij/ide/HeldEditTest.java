package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.intellij.gate.HeldItem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** What a refresh of the held items leaves of a text being changed. */
class HeldEditTest {

    private static final HeldItem SHOWN = item("5", HeldItem.Direction.OUTGOING, "comment", "d1");

    private final HeldEdit edit = new HeldEdit("m", SHOWN);

    private static HeldItem item(
            String id, HeldItem.Direction direction, String operation, String digest) {
        return new HeldItem(
                id,
                "a",
                "p",
                direction,
                "p",
                operation,
                null,
                null,
                null,
                "c",
                "text",
                digest,
                null,
                "2026-11-25T11:30:00Z",
                1,
                null,
                false);
    }

    private static Held held(HeldItem... items) {
        return new Held(Map.of("m", List.of(items)), Map.of(), Map.of(), Map.of());
    }

    @Test
    @DisplayName("Only the text of a comment or a reply that goes out may be changed")
    void onlyOutgoingWordsAreEditable() {
        assertThat(SHOWN.editable()).as("a comment going out").isTrue();
        assertThat(item("1", HeldItem.Direction.OUTGOING, "reply", "d").editable())
                .as("a reply going out")
                .isTrue();
        assertThat(item("1", HeldItem.Direction.OUTGOING, "resolve", "d").editable())
                .as("a resolve")
                .isFalse();
        assertThat(item("1", HeldItem.Direction.OUTGOING, "approve", "d").editable())
                .as("an operation not known")
                .isFalse();
        assertThat(item("1", HeldItem.Direction.INCOMING, "comment", "d").editable())
                .as("a comment that came in")
                .isFalse();
    }

    @Test
    @DisplayName(
            "A refresh keeps the edit while the item is held, even with another digest, and keeps the digest shown for the save")
    void aRefreshKeepsTheEdit() {
        final HeldItem changed = item("5", HeldItem.Direction.OUTGOING, "comment", "d2");

        assertThat(edit.after(held(SHOWN))).isEqualTo(new HeldEdit.GoesOn(SHOWN));
        assertThat(edit.after(held(changed)))
                .as("the item changed elsewhere")
                .isEqualTo(new HeldEdit.GoesOn(changed));
        assertThat(edit.item().digest()).as("the digest a save names").isEqualTo("d1");
    }

    @Test
    @DisplayName(
            "A refresh that could not read the machine or the task keeps the edit, since the item may still be held")
    void anUnreadableRefreshKeepsTheEdit() {
        assertThat(edit.after(new Held(Map.of(), Map.of("m", "gone"), Map.of(), Map.of())))
                .as("the machine does not answer")
                .isEqualTo(new HeldEdit.GoesOn(null));
        assertThat(edit.after(new Held(Map.of(), Map.of(), Map.of(), Map.of("m", List.of("a")))))
                .as("the task's holds cannot be read")
                .isEqualTo(new HeldEdit.GoesOn(null));
    }

    @Test
    @DisplayName("A refresh without the item ends the edit and says the text was not saved")
    void aGoneItemEndsTheEdit() {
        assertThat(edit.after(held(item("6", HeldItem.Direction.OUTGOING, "comment", "d"))))
                .isEqualTo(
                        new HeldEdit.Ended(
                                "Item 5 is no longer held: it was decided elsewhere or lapsed. The"
                                        + " text you typed was not saved."));
    }

    @Test
    @DisplayName("A saved text names the new digest and says the item still has to be released")
    void aSaveSaysWhatIsLeftToDo() {
        assertThat(HeldEdit.saved(item("5", HeldItem.Direction.OUTGOING, "comment", "d2")))
                .isEqualTo(
                        "Saved item 5, now d2; nothing was sent, so release it when it should go"
                                + " out");
    }
}

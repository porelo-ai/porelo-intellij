package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.intellij.gate.HeldItem;
import org.fuin.porelo.intellij.gate.Protection;
import org.jspecify.annotations.Nullable;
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
                false,
                null,
                new Protection("standard", List.of(), false));
    }

    private static HeldItem undelivered(HeldItem item, String outcome, @Nullable String reason) {
        return new HeldItem(
                item.id(),
                item.task(),
                item.place(),
                item.direction(),
                item.destination(),
                item.operation(),
                item.anchor(),
                item.thread(),
                item.suggestion(),
                item.commit(),
                item.text(),
                item.digest(),
                item.from(),
                item.at(),
                item.run(),
                item.mark(),
                item.edited(),
                new HeldItem.Undelivered(outcome, reason),
                item.protection());
    }

    private static Held held(HeldItem... items) {
        return new Held(Map.of("m", List.of(items)), Map.of(), Map.of(), Map.of(), Map.of());
    }

    @Test
    @DisplayName("A comment on more lines than the forge takes is only advised to be refused")
    void tooManyLinesAreOnlyRefused() {
        final String region = "NotInProfile: runs[0].results[0].region";

        assertThat(Arrival.fact(undelivered(SHOWN, "refused", region)))
                .as("a comment on more lines than the forge takes")
                .contains("it spans more lines than the forge takes")
                .endsWith("Refuse it; the agent can write it again on fewer lines.")
                .doesNotContain("release it again", "region");
        assertThat(Arrival.fact(undelivered(SHOWN, "refused", region + ".snippet")))
                .as("the same word with another detail")
                .contains(
                        "release it again", "cannot write to a forge: runs[0].results[0].region.");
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
            "An item that may stand at the forge is only taken off the list, never sent or changed"
                    + " again, and one known not to be written is decided anew")
    void neverSendsTwiceWhatMayStand() {
        final HeldItem refused = undelivered(SHOWN, "refused", "NotInProfile");

        assertThat(refused.decisions())
                .as("what an item that was not written offers")
                .containsExactly(HeldItem.Decision.RELEASE, HeldItem.Decision.REFUSE);
        assertThat(refused.editable()).as("whether its text may be changed").isTrue();
        for (final String outcome : List.of("unknown", "a word of a later daemon")) {
            final HeldItem item = undelivered(SHOWN, outcome, null);

            assertThat(item.decisions())
                    .as("what an item offers whose release ended as " + outcome)
                    .containsExactly(HeldItem.Decision.REFUSE);
            assertThat(item.editable()).as("whether its text may be changed").isFalse();
        }
    }

    @Test
    @DisplayName("An edit ends once its item was released elsewhere and may stand at the forge")
    void endsTheEditOfWhatMayStand() {
        final HeldItem refused = undelivered(SHOWN, "refused", "Unreachable");

        assertThat(edit.after(held(undelivered(SHOWN, "unknown", null))))
                .as("the edit of an item of unknown outcome")
                .isInstanceOf(HeldEdit.Ended.class);
        assertThat(edit.after(held(refused)))
                .as("the edit of an item that was not written")
                .isEqualTo(new HeldEdit.GoesOn(refused));
    }

    @Test
    @DisplayName(
            "A refresh keeps the edit while the item is held, even with another digest, and keeps"
                    + " the digest shown for the save")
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
            "A refresh that could not read the machine or the task keeps the edit, since the item"
                    + " may still be held")
    void anUnreadableRefreshKeepsTheEdit() {
        assertThat(edit.after(Held.NONE.unreadable("m", "gone")))
                .as("the machine does not answer")
                .isEqualTo(new HeldEdit.GoesOn(null));
        assertThat(
                        edit.after(
                                new Held(
                                        Map.of(),
                                        Map.of(),
                                        Map.of(),
                                        Map.of("m", List.of("a")),
                                        Map.of())))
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

package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.intellij.gate.HeldItem;
import org.fuin.porelo.intellij.gate.HeldState;
import org.fuin.porelo.intellij.gate.PendingPush;
import org.fuin.porelo.intellij.gate.Protection;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.gate.WorkTarget;
import org.fuin.porelo.intellij.machine.Machine;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Each place that shows a task's work says which protection the task lacked. Harm: a person
 * approves or releases work without having seen that.
 */
class ProtectionShownTest {

    private static final String CREDENTIAL = "A real credential may be inside a task's container.";

    private static final String GATE = "A task's work cannot be held at the git gate for a person.";

    /** What a daemon says of a task, and the words every view must show; none for no mark. */
    static Stream<Arguments> tasks() {
        return Stream.of(
                Arguments.of(new Protection("standard", List.of(), false), null),
                Arguments.of(new Protection("gvisor", List.of("security_label"), false), null),
                Arguments.of(
                        new Protection("later", List.of("credentials_outside", "gate"), true),
                        "Weaker protection under later: " + CREDENTIAL + " " + GATE),
                Arguments.of(
                        Protection.UNKNOWN,
                        "Its runtime is not known, so no protection is certain."),
                Arguments.of(
                        new Protection("<b>x</b>", List.of("moat"), true),
                        "Weaker protection under <b>x</b>: moat"));
    }

    @ParameterizedTest
    @MethodSource("tasks")
    @DisplayName("The review's header says it, every outside word as text")
    void theHeaderSaysIt(Protection protection, @Nullable String words) {
        says(ReviewEditor.about(entry(protection, null), "main", ""), escaped(words));
    }

    @ParameterizedTest
    @MethodSource("tasks")
    @DisplayName("The Approve dialog says it before it asks for a branch")
    void theApproveDialogSaysIt(Protection protection, @Nullable String words) {
        final WorkTarget checkout =
                new WorkTarget(WorkTarget.Kind.CHECKOUT, "/w/app", "porelo/app", null);
        for (final @Nullable WorkTarget target : new WorkTarget[] {null, checkout}) {
            final String asked = ApprovalWords.question("", entry(protection, target), true);
            says(asked, words);
            if (words != null) {
                assertThat(asked.substring(asked.indexOf(words)))
                        .as("what follows the words")
                        .containsIgnoringCase("branch");
            }
            says(ApprovalWords.question("", entry(protection, target), false), words);
        }
    }

    @ParameterizedTest
    @MethodSource("tasks")
    @DisplayName("The notices of a new push and of held items say it, every outside word as text")
    void theNoticesSayIt(Protection protection, @Nullable String words) {
        says(Notices.content(entry(protection, null)), escaped(words));
        says(Notices.heldContent("app", "m", protection), escaped(words));
    }

    @ParameterizedTest
    @MethodSource("tasks")
    @DisplayName("A held item's facts say it")
    void theFactsSayIt(Protection protection, @Nullable String words) {
        says(
                String.join("\n", Held.facts("m", item(HeldItem.Direction.OUTGOING, protection))),
                words);
    }

    @Test
    @DisplayName("An item that came from the forge says nothing of a task's protection")
    void anIncomingItemSaysNothing() {
        says(String.join("\n", Held.facts("m", item(HeldItem.Direction.INCOMING, null))), null);
    }

    @Test
    @DisplayName(
            "A task's row says what its items recorded as weaker, else what its machine says now, also once the task is gone")
    void aTasksRowNeverSaysLessThanItsItems() {
        final Protection fine = new Protection("standard", List.of(), false);
        final Protection weak = new Protection("later", List.of("gate"), true);
        final Held fineNow = listed(fine);

        assertThat(holding(fineNow, fine).protection("m", "a")).as("nothing lacks").isEqualTo(fine);
        assertThat(holding(fineNow, weak).protection("m", "a"))
                .as("an item recorded as weaker")
                .isEqualTo(weak);
        assertThat(holding(listed(weak), fine).protection("m", "a"))
                .as("a task that is weaker now")
                .isEqualTo(weak);
        assertThat(holding(Held.NONE, weak).protection("m", "a"))
                .as("a task that is gone")
                .isEqualTo(weak);
        assertThat(holding(Held.NONE, null).protection("m", "a"))
                .as("a task that is gone and holds only what came in")
                .isNull();
        assertThat(listed(weak).without("m").protection("m", "a"))
                .as("a machine listed no longer")
                .isNull();
    }

    private static Held listed(Protection protection) {
        return Held.NONE.counted(
                "m", new HeldState(Map.of("a", 1), Map.of(), Map.of("a", protection)));
    }

    private static Held holding(Held held, @Nullable Protection protection) {
        final HeldItem.Direction direction =
                protection == null ? HeldItem.Direction.INCOMING : HeldItem.Direction.OUTGOING;
        return new Held(
                Map.of("m", List.of(item(direction, protection))),
                Map.of(),
                Map.of(),
                Map.of(),
                held.protections());
    }

    private static void says(String shown, @Nullable String words) {
        if (words == null) {
            assertThat(shown).doesNotContainIgnoringCase("protection").doesNotContain("⚠");
        } else {
            assertThat(shown).contains(words);
        }
    }

    private static @Nullable String escaped(@Nullable String words) {
        return words == null ? null : Notices.escaped(words);
    }

    private static Waiting.Entry entry(Protection protection, @Nullable WorkTarget target) {
        return new Waiting.Entry(
                new Machine("m", Path.of("/m.sock").toAbsolutePath()),
                "p",
                "r",
                "/m",
                new PendingPush("app", "c0ffee", "Fix it", "w", "at", "f", target, protection),
                0);
    }

    private static HeldItem item(HeldItem.Direction direction, @Nullable Protection protection) {
        return new HeldItem(
                "1",
                "a",
                "p",
                direction,
                "d",
                "reply",
                null,
                "4021",
                null,
                "c",
                "text",
                "d1",
                direction == HeldItem.Direction.INCOMING ? "octo" : null,
                "2026-11-25T11:30:00Z",
                1,
                null,
                false,
                null,
                protection);
    }
}

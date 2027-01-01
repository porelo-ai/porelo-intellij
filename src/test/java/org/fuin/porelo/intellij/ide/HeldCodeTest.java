package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;

import com.intellij.diff.util.Side;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.intellij.gate.GateException;
import org.fuin.porelo.intellij.gate.HeldFile;
import org.fuin.porelo.intellij.gate.HeldItem;
import org.fuin.porelo.intellij.gate.Protection;
import org.fuin.porelo.intellij.review.Marks;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Harm: a person releases one comment to a forge while reading the code of another, or reads a mark
 * that stands at another comment's line.
 */
class HeldCodeTest {

    private static final HeldItem.Anchor NEW_2 = new HeldItem.Anchor("a/A.java", "new", 2, 3);

    private static final HeldItem.Anchor OLD_2 = new HeldItem.Anchor("a/A.java", "old", 2, 2);

    /** The reads asked for and not answered yet. */
    private final Deque<Runnable> reads = new ArrayDeque<>();

    private final List<HeldItem> picked = new ArrayList<>();

    private final List<String> pickedOn = new ArrayList<>();

    private HeldFile file = whole("one\ntwo\nthree\n", "one\n2\n3\nfour\n");

    private @Nullable RuntimeException refusal;

    private int opened;

    private final HeldCode code =
            new HeldCode(
                    (machine, item) -> {
                        if (refusal != null) {
                            throw refusal;
                        }
                        return file;
                    },
                    reads::add,
                    Runnable::run,
                    () -> opened++,
                    (machine, item) -> {
                        picked.add(item);
                        pickedOn.add(machine);
                    });

    private HeldCode.@Nullable Shown shown;

    private Marks.@Nullable Shown marked;

    HeldCodeTest() {
        code.follow(now -> shown = now);
        code.marks().follow(now -> marked = now);
    }

    @Test
    @DisplayName(
            "The code of the comment before goes at once with another choice, and its late answer is dropped")
    void neverShowsAnotherCommentsCode() {
        final HeldItem first = comment("1", "a", 1, NEW_2);
        final HeldItem second = comment("2", "a", 1, new HeldItem.Anchor("b/B.java", "new", 1, 1));
        code.choose("m", first);
        reads.remove().run();
        assertThat(path()).as("the first comment's file").isEqualTo("a/A.java");

        code.choose("m", second);

        assertThat(shown).as("what stands while the second is read").isInstanceOf(WORDS);
        assertThat(marked.marks()).as("its marks").isEmpty();
        final Runnable late = reads.remove();
        code.choose("m", first);
        final Runnable now = reads.remove();
        now.run();
        late.run();
        assertThat(path()).as("the file once the late answer came").isEqualTo("a/A.java");
    }

    @Test
    @DisplayName(
            "Comments share a mark by side and first line, and only those of the same machine, task, run, commit and file are marked")
    void marksOnlyWhatStandsOnTheShownFile() {
        final HeldItem chosen = comment("1", "a", 1, NEW_2);
        final HeldItem sameLine =
                comment("2", "a", 1, new HeldItem.Anchor("a/A.java", "new", 2, 2));
        final HeldItem gone = comment("3", "a", 1, OLD_2);
        final HeldItem laterRun = comment("4", "a", 2, NEW_2);
        final HeldItem otherTask = comment("5", "b", 1, NEW_2);
        final HeldItem otherFile =
                comment("6", "a", 1, new HeldItem.Anchor("b/A.java", "new", 2, 2));
        final HeldItem beyond = comment("7", "a", 1, new HeldItem.Anchor("a/A.java", "new", 5, 5));
        final HeldItem outdated =
                comment("8", "a", 1, new HeldItem.Anchor("a/A.java", "new", 2, 2, "older"));
        code.listed(
                new Held(
                        Map.of(
                                "m",
                                List.of(
                                        chosen, sameLine, gone, laterRun, otherTask, otherFile,
                                        beyond, outdated),
                                "n",
                                List.of(comment("1", "a", 1, NEW_2))),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of()),
                null);

        code.choose("m", chosen);
        reads.remove().run();

        assertThat(marked.marks())
                .as("the marks: side, line from 0 and count")
                .extracting(Marks.Mark::side, Marks.Mark::line, Marks.Mark::count)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(Side.RIGHT, 1, 2),
                        org.assertj.core.groups.Tuple.tuple(Side.LEFT, 1, 1));
        assertThat(marked.pointed().side()).as("the side pointed out").isEqualTo(Side.RIGHT);
        assertThat(marked.pointed().range().start).as("its first line").isEqualTo(1);
        assertThat(marked.pointed().range().end).as("after its last").isEqualTo(3);
        marked.marks().get(1).clicked().run();
        assertThat(picked).as("what a click on the old line picks").containsExactly(gone);
        assertThat(pickedOn).as("the machine it picks it on").containsExactly("m");
    }

    @Test
    @DisplayName(
            "A click selects the first comment of the line, each further one the next, and the first again after the last")
    void aClickGoesOnThroughTheLine() {
        final HeldItem one = comment("1", "a", 1, NEW_2);
        final HeldItem two = comment("2", "a", 1, NEW_2);
        final HeldItem three = comment("3", "a", 1, NEW_2);
        final List<HeldItem> place = List.of(one, two, three);

        assertThat(HeldCode.next(place, null)).as("none chosen").isSameAs(one);
        assertThat(HeldCode.next(place, comment("9", "a", 1, OLD_2)))
                .as("another line's chosen")
                .isSameAs(one);
        assertThat(HeldCode.next(place, one)).as("the first chosen").isSameAs(two);
        assertThat(HeldCode.next(place, two)).as("the second chosen").isSameAs(three);
        assertThat(HeldCode.next(place, three)).as("the last chosen").isSameAs(one);
        assertThat(HeldCode.next(List.of(one), one)).as("the only one chosen").isSameAs(one);
    }

    @Test
    @DisplayName(
            "A comment that leaves the list takes its mark with it; the file stays with no line pointed out, and nothing is opened")
    void aDecidedCommentTakesItsMark() {
        final HeldItem one = comment("1", "a", 1, NEW_2);
        final HeldItem two = comment("2", "a", 1, NEW_2);
        code.listed(held(one, two), null);
        code.choose("m", one);
        reads.remove().run();
        assertThat(marked.marks().getFirst().count()).as("both on the line").isEqualTo(2);

        code.listed(held(two), null);

        assertThat(marked.marks()).as("the mark left").hasSize(1);
        assertThat(marked.marks().getFirst().count()).as("what it stands for").isEqualTo(1);
        assertThat(marked.pointed()).as("the lines pointed out").isNull();
        code.listed(held(), null);
        assertThat(marked.marks()).as("the marks once all are decided").isEmpty();
        assertThat(path()).as("the file still shown").isEqualTo("a/A.java");
        assertThat(opened).as("how often the tab was opened").isEqualTo(1);
    }

    @Test
    @DisplayName("Another comment on the file shown is pointed out without reading the file again")
    void staysOnTheSameFile() {
        final HeldItem one = comment("1", "a", 1, NEW_2);
        final HeldItem gone = comment("2", "a", 1, OLD_2);
        code.listed(held(one, gone), null);
        code.choose("m", one);
        reads.remove().run();

        code.choose("m", gone);

        assertThat(reads).as("reads asked for").isEmpty();
        assertThat(marked.pointed().side()).as("the side pointed out").isEqualTo(Side.LEFT);
    }

    @Test
    @DisplayName("Where no code can be shown the reason is said, never another file")
    void saysWhyThereIsNoCode() {
        final HeldItem comment = comment("1", "a", 1, NEW_2);
        assertThat(words(reply()))
                .as("a reply")
                .isEqualTo(
                        "No code to show: this reply answers thread 4021, and the daemon does not"
                                + " say at which lines that thread is.");

        file = new HeldFile("c", "b", null, new HeldFile.Content.Withheld("tooLarge"));
        assertThat(words(comment)).as("its side too large").contains("too large to show");
        file = new HeldFile("c", "b", null, new HeldFile.Content.Withheld("inAnotherCastle"));
        assertThat(words(comment)).as("an unknown reason").contains("inAnotherCastle");
        file = new HeldFile("c", "b", whole("one\ntwo\n").after(), null);
        assertThat(words(comment)).as("no file on its side").contains("has no a/A.java");
        file = whole("one\n", "one\n\0\n\n");
        assertThat(words(comment)).as("a file that is not text").contains("is not text");
        file = whole("one\n", "one\n");
        assertThat(words(comment)).as("lines past the end").contains("lines are not in the file");
        refusal = new GateException("the machine no longer has the commit");
        assertThat(words(comment)).as("a refusal").contains("no longer has the commit");
    }

    @Test
    @DisplayName("Words about an item that is decided go with it, and its file does not come later")
    void forgetsADecidedItemsWords() {
        final HeldItem comment = comment("1", "a", 1, NEW_2);
        code.choose("m", comment);

        code.listed(held(), null);
        reads.remove().run();

        assertThat(shown)
                .as("what is shown once nothing is chosen")
                .isEqualTo(
                        new HeldCode.Shown.Words(
                                null, "Choose a held comment to see the code it refers to."));
    }

    @Test
    @DisplayName("The comment's side is shown though the other one is withheld")
    void showsTheCommentsSideAlone() {
        file =
                new HeldFile(
                        "c",
                        "b",
                        new HeldFile.Content.Withheld("tooLarge"),
                        whole("1\n2\n3\n").after());

        code.choose("m", comment("1", "a", 1, NEW_2));
        reads.remove().run();

        assertThat(path()).as("the file shown").isEqualTo("a/A.java");
        assertThat(marked.pointed()).as("its lines").isNotNull();
    }

    private static final Class<HeldCode.Shown.Words> WORDS = HeldCode.Shown.Words.class;

    private String words(HeldItem item) {
        code.choose("m", item);
        while (!reads.isEmpty()) {
            reads.remove().run();
        }
        assertThat(shown).as("what is shown for " + item.id()).isInstanceOf(WORDS);
        return ((HeldCode.Shown.Words) shown).said();
    }

    private String path() {
        assertThat(shown).as("what is shown").isInstanceOf(HeldCode.Shown.Code.class);
        return ((HeldCode.Shown.Code) shown).of().path();
    }

    private static Held held(HeldItem... items) {
        return new Held(Map.of("m", List.of(items)), Map.of(), Map.of(), Map.of(), Map.of());
    }

    private static HeldFile whole(String after) {
        return whole("", after);
    }

    private static HeldFile whole(String before, String after) {
        return new HeldFile(
                "c",
                "b",
                new HeldFile.Content.Whole(before.getBytes(StandardCharsets.UTF_8)),
                new HeldFile.Content.Whole(after.getBytes(StandardCharsets.UTF_8)));
    }

    private static HeldItem reply() {
        return item("8", "a", 1, "reply", null, "4021");
    }

    static HeldItem comment(String id, String task, int run, HeldItem.Anchor anchor) {
        return item(id, task, run, "comment", anchor, null);
    }

    private static HeldItem item(
            String id,
            String task,
            int run,
            String operation,
            HeldItem.@Nullable Anchor anchor,
            @Nullable String thread) {
        return new HeldItem(
                id,
                task,
                "https://forge.example/a/p/pull/12",
                HeldItem.Direction.OUTGOING,
                "https://forge.example/a/p/pull/12",
                operation,
                anchor,
                thread,
                null,
                "c",
                "text " + id,
                "d" + id,
                null,
                "2026-11-25T11:30:00Z",
                run,
                null,
                false,
                null,
                new Protection("standard", List.of(), false));
    }
}

package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;

import com.intellij.diff.util.LineRange;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.intellij.review.CommentThread;
import org.fuin.porelo.intellij.review.Lines;
import org.fuin.porelo.intellij.review.ReviewContext;
import org.fuin.porelo.intellij.sarif.Note;
import org.fuin.porelo.intellij.usecase.ReadReview;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Hands each file's diff the threads placed at its lines. */
class ReviewThreadsTest {

    private static final String BASE = "0123456789abcdef0123456789abcdef01234567";

    private static final String COMMIT = "1123456789abcdef0123456789abcdef01234567";

    @Test
    @DisplayName(
            "Each file's diff gets its own threads at their lines, each note under its writer in the plugin's words, and no control to start one")
    void eachFilesDiffGetsItsOwnThreads() {
        final Note opened = line("t1", "g1", "new", 2, 3);
        final Note answered = reply(opened, "g2");
        final ReviewThreads threads =
                new ReviewThreads(
                        new ReadReview.Placed(
                                Map.of(
                                        "A.java",
                                        List.of(
                                                new ReadReview.Discussion(
                                                        "t1",
                                                        List.of(opened, answered),
                                                        "A.java",
                                                        Lines.toViewer("new", 2, 3, 5),
                                                        null))),
                                List.of()));
        final List<List<CommentThread>> told = new java.util.ArrayList<>();

        threads.follow(new ReviewContext("p", "r", BASE, COMMIT, "A.java"), told::add);
        threads.follow(new ReviewContext("p", "r", BASE, COMMIT, "B.java"), told::add);

        assertThat(told).as("what each follower was told").hasSize(2);
        assertThat(told.get(0))
                .extracting(CommentThread::id, CommentThread::range, CommentThread::notes)
                .as("A.java's thread, at its lines, its notes in order")
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                "t1",
                                new LineRange(1, 3),
                                List.of(
                                        new CommentThread.Said("a task", null, "text of g1"),
                                        new CommentThread.Said("a task", null, "reply"))));
        assertThat(told.get(1)).as("the threads of a file without any").isEmpty();
        assertThat(threads.canStart()).as("whether a new thread is offered").isFalse();
    }

    @Test
    @DisplayName(
            "An unsigned task's note says so on its writer line and below it, in the words the held items use, and a signed one's does not")
    void anUnsignedNoteSaysSo() {
        final Note signed = line("t1", "g1", "new", 2, 3);
        final Note unsigned = unsigned(reply(signed, "g2"));

        final List<CommentThread.Said> said = ReviewThreads.said(List.of(signed, unsigned));

        assertThat(said.get(0))
                .as("the signed note")
                .isEqualTo(new CommentThread.Said("a task", null, "text of g1"));
        assertThat(said.get(1).who())
                .as("the unsigned note's writer line")
                .isEqualTo("a task · unsigned");
        assertThat(said.get(1).mark())
                .as("the line below the unsigned note's writer")
                .startsWith(Held.UNSIGNED_FACT)
                .isEqualTo(
                        "Unsigned. No certified key of the task signed this item; weigh it as what"
                                + " the task wrote, not as certified.");
        assertThat(said.get(1).text())
                .as("the unsigned note's text, as written")
                .isEqualTo("reply");
    }

    @Test
    @DisplayName("A resolved thread's unsigned note says both on its writer line")
    void aResolvedUnsignedNoteSaysBoth() {
        final Note note = line("t1", "g1", "new", 2, 3);
        final Note resolved =
                unsigned(
                        new Note(
                                note.guid(),
                                note.kind(),
                                note.level(),
                                note.text(),
                                note.anchor(),
                                new Note.Threading("t1", null, "resolved"),
                                note.origin(),
                                false,
                                null));

        assertThat(ReviewThreads.who(resolved))
                .as("the writer line")
                .isEqualTo("a task · unsigned · resolved");
    }

    @Test
    @DisplayName(
            "A note of a task with weaker protection says so on its writer line, beside unsigned and before resolved, and another's does not")
    void aNoteOfAWeakerTaskSaysSo() {
        final Note plain = line("t1", "g1", "new", 2, 3);

        assertThat(ReviewThreads.who(plain)).as("a note without the mark").isEqualTo("a task");
        assertThat(ReviewThreads.who(stamped(plain, "open", false)))
                .as("a note with the mark")
                .isEqualTo("a task · weaker protection");
        assertThat(ReviewThreads.who(stamped(plain, "resolved", true)))
                .as("an unsigned note with the mark in a resolved thread")
                .isEqualTo("a task · unsigned · weaker protection · resolved");
    }

    private static Note stamped(Note note, String state, boolean unsigned) {
        return new Note(
                note.guid(),
                note.kind(),
                note.level(),
                note.text(),
                note.anchor(),
                new Note.Threading(note.thread().id(), null, state),
                new Note.Origin("task", null, note.origin().author(), unsigned, true),
                false,
                null);
    }

    private static Note unsigned(Note note) {
        final Note.Origin origin = note.origin();
        return new Note(
                note.guid(),
                note.kind(),
                note.level(),
                note.text(),
                note.anchor(),
                note.thread(),
                new Note.Origin(
                        origin.sourceKind(), origin.sourceLevel(), origin.author(), true, false),
                false,
                null);
    }

    private static Note line(String thread, String guid, String side, int start, int end) {
        return new Note(
                guid,
                "review",
                "none",
                "text of " + guid,
                new Note.Anchor("line", "A.java", side, new Note.Region(start, end)),
                new Note.Threading(thread, null, "open"),
                new Note.Origin("task", "A", "a task", false, false),
                false,
                null);
    }

    private static Note reply(Note to, String guid) {
        return new Note(
                guid,
                to.kind(),
                to.level(),
                "reply",
                to.anchor(),
                new Note.Threading(to.thread().id(), to.guid(), "open"),
                to.origin(),
                false,
                null);
    }
}

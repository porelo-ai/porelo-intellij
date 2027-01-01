package org.fuin.porelo.intellij.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.intellij.diff.util.LineRange;
import com.intellij.diff.util.Side;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.contracts.daemon.gate.Operation;
import org.fuin.porelo.contracts.http.standin.HttpStandIn;
import org.fuin.porelo.intellij.cache.Changes;
import org.fuin.porelo.intellij.gate.FailureLog;
import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.gate.GateException;
import org.fuin.porelo.intellij.gate.PendingPush;
import org.fuin.porelo.intellij.gate.Protection;
import org.fuin.porelo.intellij.gate.Review;
import org.fuin.porelo.intellij.gate.UnansweredException;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.review.Lines;
import org.fuin.porelo.intellij.sarif.Note;
import org.fuin.porelo.intellij.sarif.NoteReader;
import org.fuin.porelo.intellij.sarif.Page;
import org.fuin.porelo.intellij.sarif.SarifRefusedException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Puts what the cache says a push changes in the order the daemon ranks it, and each comment thread
 * on the lines the cache pinned for its side, or in the discussion panel.
 */
class ReadReviewTest {

    private static final String BASE = "0123456789abcdef0123456789abcdef01234567";

    private static final String COMMIT = "1123456789abcdef0123456789abcdef01234567";

    @TempDir Path dir;

    @Test
    @DisplayName(
            "A file the daemon ranks far-reaching but the cache's diff lacks is refused, so a review never shows less than what is approved")
    void aRankedFileTheDiffLacksIsRefused() {
        final Review review =
                new Review(
                        "",
                        "",
                        List.of(
                                new Review.File(
                                        ".github/workflows/x.yml",
                                        "M",
                                        1,
                                        1,
                                        "DANGEROUS",
                                        "a workflow")),
                        "",
                        BASE,
                        "main");
        final Changes changes =
                new Changes(
                        "main",
                        "0123456789abcdef0123456789abcdef01234567",
                        "1123456789abcdef0123456789abcdef01234567",
                        List.of(new Changes.Change("M", "A.java", "100644", "100644")));

        assertThatThrownBy(() -> ReadReview.ordered(review, changes))
                .as("a ranked file the diff does not show")
                .isInstanceOf(GateException.class)
                .hasMessageContaining(".github/workflows/x.yml");
    }

    @Test
    @DisplayName(
            "A line thread is placed on its side's lines of the pinned file, its first note first, wherever the daemon sent it")
    void aLineThreadIsPlacedOnItsSide() {
        final Note reply = reply(line("t1", "g1", "new", 2, 3), "g2");
        final ReadReview.Placed placed =
                ReadReview.place(List.of(file()), List.of(reply, line("t1", "g1", "new", 2, 3)));

        assertThat(placed.panel()).as("threads for the panel").isEmpty();
        final ReadReview.Discussion thread = placed.lines().get("A.java").get(0);
        assertThat(thread.at())
                .as("where the thread is")
                .isEqualTo(new Lines.Located(Side.RIGHT, new LineRange(1, 3)));
        assertThat(thread.notes())
                .extracting(Note::guid)
                .as("the first note, then its reply")
                .containsExactly("g1", "g2");
    }

    @Test
    @DisplayName(
            "An old-side thread is placed against the base's file, so lines only the push has send it to the panel")
    void anOldSideThreadIsPlacedAgainstTheBase() {
        final ReadReview.Placed placed =
                ReadReview.place(
                        List.of(file()),
                        List.of(line("t1", "g1", "old", 1, 2), line("t2", "g2", "old", 4, 4)));

        assertThat(placed.lines().get("A.java"))
                .extracting(ReadReview.Discussion::id)
                .as("the thread on the base's lines")
                .containsExactly("t1");
        assertThat(placed.lines().get("A.java").get(0).at())
                .as("where it is")
                .isEqualTo(new Lines.Located(Side.LEFT, new LineRange(0, 2)));
        assertThat(placed.panel())
                .extracting(ReadReview.Discussion::id)
                .as("the thread on lines the base lacks")
                .containsExactly("t2");
    }

    @Test
    @DisplayName(
            "A thread on lines beyond the file, on a path that is no regular file at its side, or on a path the push does not change goes to the panel as unplaced, never onto the diff")
    void aThreadWithoutAPlaceGoesToThePanel() {
        final ReadReview.Side link =
                new ReadReview.Side(
                        new Changes.Change("A", "link", "000000", "120000"),
                        null,
                        null,
                        bytes("A.java"));
        final ReadReview.Side removed =
                new ReadReview.Side(
                        new Changes.Change("D", "gone.txt", "100644", "000000"),
                        null,
                        bytes("x\n"),
                        null);
        final ReadReview.Side wasLink =
                new ReadReview.Side(
                        new Changes.Change("T", "was-link", "120000", "100644"),
                        null,
                        bytes("A.java"),
                        bytes("x\n"));
        final ReadReview.Placed placed =
                ReadReview.place(
                        List.of(file(), link, removed, wasLink),
                        List.of(
                                line("beyond", "g1", "new", 5, 6),
                                line("link", "g2", "new", 1, 1, "link"),
                                line("gone", "g3", "new", 1, 1, "gone.txt"),
                                line("unchanged", "g4", "new", 1, 1, "B.java"),
                                line("was-link", "g5", "old", 1, 1, "was-link")));

        assertThat(placed.lines()).as("threads on the diff").isEmpty();
        assertThat(placed.panel())
                .extracting(ReadReview.Discussion::id, ReadReview.Discussion::unplaced)
                .as("each thread, with why it has no place")
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                "beyond", "Lines 5-6 are not on the new side, which has 5"),
                        org.assertj.core.groups.Tuple.tuple(
                                "link", "On link, which is no regular file on the new side"),
                        org.assertj.core.groups.Tuple.tuple(
                                "gone", "On gone.txt, which is no regular file on the new side"),
                        org.assertj.core.groups.Tuple.tuple(
                                "unchanged", "On B.java, which the push does not change"),
                        org.assertj.core.groups.Tuple.tuple(
                                "was-link",
                                "On was-link, which is no regular file on the old side"));
        assertThat(placed.panel())
                .extracting(ReadReview.Discussion::at)
                .as("no place for any of them")
                .containsOnlyNulls();
    }

    @Test
    @DisplayName(
            "File, general and outdated threads, and a kind of place the plugin does not know, go to the panel")
    void fileGeneralAndOutdatedThreadsGoToThePanel() {
        final Note onFile = note("t1", "g1", new Note.Anchor("file", "A.java", null, null), false);
        final Note general = note("t2", "g2", new Note.Anchor("general", null, null, null), false);
        final Note outdated =
                note(
                        "t3",
                        "g3",
                        new Note.Anchor("line", "A.java", "new", new Note.Region(1, 1)),
                        true);
        final Note newer = note("t4", "g4", new Note.Anchor("symbol", "A.java", null, null), false);

        final ReadReview.Placed placed =
                ReadReview.place(List.of(file()), List.of(onFile, general, outdated, newer));

        assertThat(placed.lines()).as("threads on the diff").isEmpty();
        assertThat(placed.panel())
                .extracting(ReadReview.Discussion::unplaced)
                .as("why each is in the panel")
                .containsExactly(
                        "On the whole of a file",
                        "On the review",
                        "Outdated: its place is gone since it was written",
                        "On a place of the kind 'symbol'");
    }

    @Test
    @DisplayName("A file's lines are counted as SARIF counts them")
    void countsLinesAsSarifDoes() {
        assertThat(ReadReview.lineCount(bytes(""))).as("an empty file").isZero();
        assertThat(ReadReview.lineCount(bytes("a\n"))).as("one ended line").isEqualTo(1);
        assertThat(ReadReview.lineCount(bytes("a\nb"))).as("a last line unended").isEqualTo(2);
        assertThat(ReadReview.lineCount(bytes("\n\n"))).as("two empty lines").isEqualTo(2);
        assertThat(ReadReview.lineCount(bytes("a\rb\rc")))
                .as("lone carriage returns, which end no line")
                .isEqualTo(1);
        assertThat(ReadReview.lineCount(bytes("a\r\nb")))
                .as("a carriage return and line feed, ended by the line feed")
                .isEqualTo(2);
        assertThat(ReadReview.lineCount(bytes("a\r")))
                .as("a last line ended by a lone carriage return")
                .isEqualTo(1);
    }

    @Test
    @DisplayName(
            "A page the reader refuses leaves every thread of the push out and says why, never a part shown")
    @DisabledOnOs(
            value = OS.WINDOWS,
            disabledReason =
                    "its stand-in daemon, porelo-contracts-http-stand-in's HttpStandIn, makes its socket owner-only with POSIX permissions, which Windows has not")
    void aRefusedPageLeavesEveryThreadOut() throws Exception {
        final ReadReview.Comments comments =
                readPages(
                        List.of("p1", "p2"),
                        page -> {
                            if (page.equals("p2")) {
                                throw new SarifRefusedException(
                                        "unicode-format", "/runs/0", "a bidi control");
                            }
                            return new Page(
                                    List.of(line("t-" + page, page, "new", 1, 1)), "partial");
                        });

        assertThat(comments.notes()).as("the notes of the page read before").isEmpty();
        assertThat(comments.unread()).as("why").isEqualTo("a bidi control");
    }

    @Test
    @DisplayName(
            "Threads whose last page does not say complete, or whose earlier page does, are left out and said: a cut read would pass for all there is")
    @DisabledOnOs(
            value = OS.WINDOWS,
            disabledReason =
                    "its stand-in daemon, porelo-contracts-http-stand-in's HttpStandIn, makes its socket owner-only with POSIX permissions, which Windows has not")
    void anIncompleteReadIsLeftOutAndSaid() throws Exception {
        final ReadReview.Comments cut =
                readPages(
                        List.of("p1", "p2"),
                        page -> new Page(List.of(line("t-" + page, page, "new", 1, 1)), "partial"));
        final ReadReview.Comments early =
                readPages(
                        List.of("p1", "p2"),
                        page ->
                                new Page(
                                        List.of(line("t-" + page, page, "new", 1, 1)), "complete"));
        final ReadReview.Comments failed =
                readPages(List.of("p1"), page -> new Page(List.of(), "failed"));

        assertThat(cut.notes()).as("notes of a read whose last page is partial").isEmpty();
        assertThat(cut.unread())
                .as("why")
                .isEqualTo("Page 2 of 2 says the threads are partial, not complete");
        assertThat(early.notes()).as("notes of a read whose first page is complete").isEmpty();
        assertThat(early.unread())
                .as("why")
                .isEqualTo("Page 1 of 2 says the threads are complete, not partial");
        assertThat(failed.unread())
                .as("why")
                .isEqualTo("Page 1 of 1 says the threads are failed, not complete");
    }

    @Test
    @DisplayName("An item the daemon sends twice leaves every thread out, as it could stand twice")
    @DisabledOnOs(
            value = OS.WINDOWS,
            disabledReason =
                    "its stand-in daemon, porelo-contracts-http-stand-in's HttpStandIn, makes its socket owner-only with POSIX permissions, which Windows has not")
    void anItemSentTwiceIsRefused() throws Exception {
        final ReadReview.Comments comments =
                readPages(
                        List.of("p1", "p2"),
                        page ->
                                new Page(
                                        List.of(line("t1", "same", "new", 1, 1)),
                                        page.equals("p1") ? "partial" : "complete"));

        assertThat(comments.notes()).as("notes").isEmpty();
        assertThat(comments.unread()).as("why").isEqualTo("The daemon sent the item same twice");
    }

    @Test
    @DisplayName(
            "A thread no note opens, one two notes open, and one whose reply stands elsewhere go to the list with why, never onto the diff")
    void aThreadThatIsNoneGoesToTheList() {
        final Note root = line("two", "g1", "new", 1, 1);
        final Note otherRoot = line("two", "g2", "new", 2, 2);
        final Note orphan = reply(line("none", "g3", "new", 1, 1), "g4");
        final Note opener = line("away", "g5", "new", 1, 1);
        final Note away = reply(line("away", "g6", "new", 3, 3), "g7");

        final ReadReview.Placed placed =
                ReadReview.place(List.of(file()), List.of(root, otherRoot, orphan, opener, away));

        assertThat(placed.lines()).as("threads on the diff").isEmpty();
        assertThat(placed.panel())
                .extracting(ReadReview.Discussion::id, ReadReview.Discussion::unplaced)
                .as("each thread, with why")
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("two", "2 notes open this thread"),
                        org.assertj.core.groups.Tuple.tuple("none", "No note opens this thread"),
                        org.assertj.core.groups.Tuple.tuple(
                                "away", "A reply stands away from its thread's place"));
    }

    @Test
    @DisplayName(
            "A push without review runs still shows its threads: the owner's comments are read from the push itself")
    @DisabledOnOs(
            value = OS.WINDOWS,
            disabledReason =
                    "its stand-in daemon, porelo-contracts-http-stand-in's HttpStandIn, makes its socket owner-only with POSIX permissions, which Windows has not")
    void aPushWithoutRunsReadsItsThreads() throws Exception {
        final java.util.List<Map<String, Object>> calls =
                java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        try (HttpStandIn daemon = HttpStandIn.at(dir.resolve("d.sock"))) {
            daemon.on(
                    Operation.COMMENTS,
                    (received, answering) -> {
                        calls.add(received.document());
                        answering.document(Map.of("sarif", "owner"));
                    });
            final ReadReview.Comments comments;
            try (Gate gate = startedGate(daemon)) {
                comments =
                        ReadReview.comments(
                                gate,
                                entry(),
                                page ->
                                        new Page(
                                                List.of(line("t-" + page, page, "new", 3, 3)),
                                                "complete"),
                                FailureLog.NONE);
            }

            assertThat(comments.notes())
                    .extracting(Note::guid)
                    .as("the owner's thread on a push nothing reviewed")
                    .containsExactly("owner");
            assertThat(calls).as("reads of the push").hasSize(1);
            assertThat(calls.getFirst())
                    .as("the push asked, by the fields the daemon takes")
                    .containsEntry("name", "app")
                    .doesNotContainKeys("run", "round");
        }
    }

    /** Reads a push whose daemon answers these pages, one per cursor, with a reader of them. */
    private ReadReview.Comments readPages(List<String> pages, NoteReader reader) throws Exception {
        try (HttpStandIn daemon = HttpStandIn.at(dir.resolve("p" + System.nanoTime() + ".sock"))) {
            daemon.on(
                    Operation.COMMENTS,
                    (received, answering) -> {
                        final Object cursor = received.document().get("cursor");
                        final int index = cursor == null ? 0 : Integer.parseInt((String) cursor);
                        answering.document(
                                index == pages.size() - 1
                                        ? Map.of("sarif", pages.get(index))
                                        : Map.of(
                                                "sarif",
                                                pages.get(index),
                                                "cursor",
                                                String.valueOf(index + 1)));
                    });
            try (Gate gate = startedGate(daemon)) {
                return ReadReview.comments(gate, entry(), reader, FailureLog.NONE);
            }
        }
    }

    @Test
    @DisabledOnOs(
            value = OS.WINDOWS,
            disabledReason =
                    "its stand-in daemon, porelo-contracts-http-stand-in's HttpStandIn, makes its socket owner-only with POSIX permissions, which Windows has not")
    @DisplayName(
            "A review is read whole: the daemon's ranking, both sides of each file from the cache in the daemon's order, and why its threads were not read")
    void readsAReviewWhole() throws Exception {
        final Mirror mirror = new Mirror(dir);
        try (HttpStandIn daemon = HttpStandIn.at(dir.resolve("porelod.sock"))) {
            daemon.on(
                    Operation.REVIEW,
                    (received, answering) ->
                            answering.document(
                                    Map.of(
                                            "diff",
                                            "",
                                            "log",
                                            "",
                                            "base",
                                            mirror.started,
                                            "files",
                                            List.of(
                                                    rankedFile("src/A.java", "A", "DANGEROUS"),
                                                    rankedFile("notes.txt", "M", "ORDINARY")))));

            final ReadReview.Read read =
                    new ReadReview(
                                    machine -> new Gate(daemon.socket()),
                                    mirror.caches(),
                                    FailureLog.NONE)
                            .read(mirror.entry());

            assertThat(read.changes().base())
                    .as("the base the cache read against")
                    .isEqualTo(mirror.started);
            assertThat(read.files())
                    .extracting(one -> one.change().path())
                    .as("the files, in the daemon's order")
                    .containsExactly("src/A.java", "notes.txt");
            assertThat(read.files().get(0).base()).as("A.java at the base").isNull();
            assertThat(new String(read.files().get(0).pushed(), StandardCharsets.UTF_8))
                    .as("A.java in the push")
                    .isEqualTo("class A {}\n");
            assertThat(new String(read.files().get(1).base(), StandardCharsets.UTF_8))
                    .as("notes.txt at the base")
                    .isEqualTo("hello\n");
            assertThat(read.files().get(0).farReaching()).as("whether A.java reaches far").isTrue();
            assertThat(read.unread())
                    .as("why the threads were not read, from a daemon without them")
                    .isNotNull();
            assertThat(read.threads().panel()).as("the threads, none shown").isEmpty();
        }
    }

    @Test
    @DisabledOnOs(
            value = OS.WINDOWS,
            disabledReason =
                    "its stand-in daemon, porelo-contracts-http-stand-in's HttpStandIn, makes its socket owner-only with POSIX permissions, which Windows has not")
    @DisplayName("Work rescued from a removed task opens with the files it changes")
    void readsRescuedWork() throws Exception {
        final Mirror mirror = new Mirror(dir);
        try (HttpStandIn daemon = HttpStandIn.at(dir.resolve("porelod.sock"))) {
            daemon.on(
                    Operation.REVIEW,
                    (received, answering) ->
                            answering.document(
                                    Map.of(
                                            "diff",
                                            "",
                                            "log",
                                            "",
                                            "base",
                                            mirror.started,
                                            "files",
                                            List.of(
                                                    rankedFile("notes.txt", "M", "ORDINARY"),
                                                    rankedFile("src/A.java", "A", "ORDINARY")))));

            final ReadReview.Read read =
                    new ReadReview(
                                    machine -> new Gate(daemon.socket()),
                                    mirror.caches(),
                                    FailureLog.NONE)
                            .read(mirror.rescued());

            assertThat(read.files())
                    .extracting(one -> one.change().path())
                    .as("the files of the rescued work")
                    .containsExactly("notes.txt", "src/A.java");
        }
    }

    @Test
    @DisabledOnOs(
            value = OS.WINDOWS,
            disabledReason =
                    "its stand-in daemon, porelo-contracts-http-stand-in's HttpStandIn, makes its socket owner-only with POSIX permissions, which Windows has not")
    @DisplayName(
            "A review page in the daemon's SARIF is read and each thread placed on its side, or in the panel when the file has no such lines")
    void placesTheThreadsOfARealPage() throws Exception {
        final Mirror mirror = new Mirror(dir);
        final String page;
        try (var in = getClass().getResourceAsStream("mirror-page.sarif.json")) {
            page =
                    new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8)
                            .strip()
                            .replace("PUSHED", mirror.pushed)
                            .replace("STARTED", mirror.started);
        }
        try (HttpStandIn daemon = HttpStandIn.at(dir.resolve("porelod.sock"))) {
            daemon.on(
                    Operation.REVIEW,
                    (received, answering) ->
                            answering.document(
                                    Map.of(
                                            "diff",
                                            "",
                                            "log",
                                            "",
                                            "base",
                                            mirror.started,
                                            "files",
                                            List.of(
                                                    rankedFile("src/A.java", "A", "ORDINARY"),
                                                    rankedFile("notes.txt", "M", "ORDINARY")))));
            daemon.on(
                    Operation.COMMENTS,
                    (received, answering) -> answering.document(Map.of("sarif", page)));

            final ReadReview.Read read =
                    new ReadReview(
                                    machine -> new Gate(daemon.socket()),
                                    mirror.caches(),
                                    FailureLog.NONE)
                            .read(mirror.entry());

            assertThat(read.unread()).as("why the threads were not read").isNull();
            assertThat(read.threads().lines().get("src/A.java"))
                    .as("the thread on A.java's first line in the push")
                    .singleElement()
                    .satisfies(
                            thread -> {
                                assertThat(thread.first().text()).isEqualTo("Give A a body.");
                                assertThat(thread.at())
                                        .isEqualTo(
                                                new Lines.Located(Side.RIGHT, new LineRange(0, 1)));
                            });
            assertThat(read.threads().lines().get("notes.txt"))
                    .as("the thread on notes.txt's first line at the base")
                    .singleElement()
                    .satisfies(
                            thread -> {
                                assertThat(thread.first().text())
                                        .isEqualTo("Why was hello replaced?");
                                assertThat(thread.at())
                                        .isEqualTo(
                                                new Lines.Located(Side.LEFT, new LineRange(0, 1)));
                            });
            assertThat(read.threads().panel())
                    .as("the thread on lines A.java does not have, in the panel")
                    .singleElement()
                    .satisfies(
                            thread -> {
                                assertThat(thread.first().text()).isEqualTo("Line 30 is gone.");
                                assertThat(thread.unplaced()).isNotNull();
                            });
        }
    }

    @Test
    @DisabledOnOs(
            value = OS.WINDOWS,
            disabledReason =
                    "its stand-in daemon, porelo-contracts-http-stand-in's HttpStandIn, makes its socket owner-only with POSIX permissions, which Windows has not")
    @DisplayName(
            "A push that moved while its review was read is said as Moved, naming what it holds now, and nothing is fetched")
    void aPushThatMovedIsSaid() throws Exception {
        final Mirror mirror = new Mirror(dir);
        try (HttpStandIn daemon = HttpStandIn.at(dir.resolve("porelod.sock"))) {
            daemon.on(
                    Operation.REVIEW,
                    (received, answering) -> {
                        answering.error(
                                "MovedSinceReview",
                                409,
                                Map.of("name", "app", "reviewed", mirror.pushed, "now", BASE));
                    });

            assertThatThrownBy(
                            () ->
                                    new ReadReview(
                                                    machine -> new Gate(daemon.socket()),
                                                    mirror.caches(),
                                                    FailureLog.NONE)
                                            .read(mirror.entry()))
                    .as("reading a push that moved")
                    .isInstanceOf(ReadReview.MovedWhileRead.class)
                    .hasMessage(
                            "app moved to "
                                    + BASE
                                    + " while its review was read; what waits is read again, open"
                                    + " it from there");
            assertThat(dir.resolve("cache")).as("the cache, never fetched into").doesNotExist();
        }
    }

    @Test
    @DisabledOnOs(
            value = OS.WINDOWS,
            disabledReason =
                    "its stand-in daemon, porelo-contracts-http-stand-in's HttpStandIn, makes its socket owner-only with POSIX permissions, which Windows has not")
    @DisplayName(
            "A read of the threads that is cancelled ends the read, never a review whose threads read as unread")
    void aCancelledReadOfTheThreadsEndsTheRead() throws Exception {
        try (HttpStandIn daemon = HttpStandIn.at(dir.resolve("porelod.sock"))) {
            daemon.on(
                    Operation.COMMENTS,
                    (received, answering) -> answering.document(Map.of("sarif", "{}")));
            try (Gate gate = startedGate(daemon)) {
                Thread.currentThread().interrupt();
                try {
                    assertThatThrownBy(
                                    () ->
                                            ReadReview.comments(
                                                    gate,
                                                    entry(),
                                                    page -> new Page(List.of(), "complete"),
                                                    FailureLog.NONE))
                            .as("reading the threads of a cancelled read")
                            .isInstanceOf(GateException.class);
                } finally {
                    Thread.interrupted();
                }
            }
        }
    }

    private static Map<String, Object> rankedFile(String path, String status, String rank) {
        return Map.of(
                "path", path, "status", status, "added", 1, "removed", 0, "rank", rank, "reason",
                "r");
    }

    private static Gate startedGate(HttpStandIn daemon) {
        return new Gate(daemon.socket());
    }

    private Waiting.Entry entry() {
        return new Waiting.Entry(
                new Machine("m", dir.resolve("d.sock")),
                "p",
                "r",
                "/m",
                new PendingPush(
                        "app",
                        COMMIT,
                        "s",
                        "w",
                        "at",
                        "f",
                        null,
                        new Protection("standard", List.of(), false)),
                0);
    }

    /** A.java: three lines at the base, five in the push. */
    private static ReadReview.Side file() {
        return new ReadReview.Side(
                new Changes.Change("M", "A.java", "100644", "100644"),
                null,
                bytes("a\nb\nc\n"),
                bytes("a\nb2\nc2\nd\ne\n"));
    }

    private static Note line(String thread, String guid, String side, int start, int end) {
        return line(thread, guid, side, start, end, "A.java");
    }

    private static Note line(
            String thread, String guid, String side, int start, int end, String path) {
        return note(
                thread,
                guid,
                new Note.Anchor("line", path, side, new Note.Region(start, end)),
                false);
    }

    private static Note note(String thread, String guid, Note.Anchor anchor, boolean outdated) {
        return new Note(
                guid,
                "review",
                "none",
                "text of " + guid,
                anchor,
                new Note.Threading(thread, null, "open"),
                new Note.Origin("task", "A", "a task", false, false),
                outdated,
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

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("Threads whose answer is lost go back to whoever may ask again, not said unread")
    void lostThreadsMayBeAskedAgain() throws Exception {
        try (HttpStandIn daemon = HttpStandIn.at(dir.resolve("lost.sock"))) {
            daemon.on(Operation.COMMENTS, (received, answering) -> answering.breakOff());
            try (Gate gate = startedGate(daemon)) {
                assertThatThrownBy(
                                () ->
                                        ReadReview.comments(
                                                gate,
                                                entry(),
                                                page -> new Page(List.of(), "complete"),
                                                FailureLog.NONE))
                        .as("reading threads whose connection is lost")
                        .isInstanceOf(UnansweredException.class);
            }
        }
    }
}

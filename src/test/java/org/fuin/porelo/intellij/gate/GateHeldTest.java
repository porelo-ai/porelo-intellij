package org.fuin.porelo.intellij.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.contracts.daemon.gate.Operation;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.standin.HttpStandIn;
import org.fuin.porelo.intellij.DaemonDocuments;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Lists and decides the items a task's run holds for the owner account, and follows how many each
 * task holds, with a stand-in daemon on a real unix socket whose answers carry the fields the
 * daemon's interface definition gives them.
 */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason =
                "its stand-in daemon, porelo-contracts-http-stand-in's HttpStandIn, makes its"
                        + " socket owner-only with POSIX permissions, which Windows has not")
class GateHeldTest {

    private static final String COMMIT = "9119cf0a6a99d1e2b3c4d5e6f708192a3b4c5d6e";

    @TempDir Path dir;

    private HttpStandIn daemon;

    @BeforeEach
    void startTheDaemon() throws IOException {
        daemon = HttpStandIn.at(dir.resolve("porelod.sock"));
    }

    @AfterEach
    void stopTheDaemon() throws Exception {
        daemon.close();
    }

    @Test
    @DisplayName(
            "A list of held items over two pages is read to its end, each page asked with the"
                    + " cursor the one before answered")
    void readsHeldItemsToTheirEnd() {
        final List<Map<String, Object>> asked = new CopyOnWriteArrayList<>();
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) -> {
                    asked.add(received.document());
                    if (received.document().get("cursor") == null) {
                        answering.document(
                                Map.of(
                                        "items",
                                        List.of(item("1", "outgoing", null)),
                                        "cursor",
                                        "page-2"));
                    } else {
                        answering.document(
                                Map.of("items", List.of(item("2", "incoming", "octo-reviewer"))));
                    }
                });

        try (Gate gate = new Gate(daemon.socket())) {
            final List<HeldItem> items = gate.heldItems("review-7").items();

            assertThat(items)
                    .as("both pages' items, in the daemon's order")
                    .extracting(HeldItem::id)
                    .containsExactly("1", "2");
            assertThat(items.get(1))
                    .as("the incoming item with its forge account")
                    .isEqualTo(
                            new HeldItem(
                                    "2",
                                    "review-7",
                                    "pull request 12",
                                    HeldItem.Direction.INCOMING,
                                    "github.com/a/p/pull/12",
                                    "reply",
                                    null,
                                    "4021",
                                    null,
                                    COMMIT,
                                    "Looks fine to me.\n<b>not markup</b>",
                                    "sha256:2",
                                    "octo-reviewer",
                                    "2026-11-25T11:30:00Z",
                                    3,
                                    null,
                                    false,
                                    null,
                                    null));
            assertThat(asked)
                    .as("what each page asked")
                    .containsExactly(
                            Map.of("task", "review-7"),
                            Map.of("task", "review-7", "cursor", "page-2"));
        }
    }

    @Test
    @DisplayName(
            "Every mark the interface can name reaches the owner with its item, so none is released"
                    + " unwarned, and an item without one is read as signed")
    void readsAnItemsMark() {
        final Map<String, Object> unsigned = comment();
        unsigned.put("mark", "unsigned");
        final Map<String, Object> signed = item("2", "outgoing", null);
        final Map<String, Object> later = item("3", "outgoing", null);
        later.put("mark", "Key_Revoked");
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) ->
                        answering.document(Map.of("items", List.of(unsigned, signed, later))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.heldItems(null).items())
                    .as("each item's mark")
                    .extracting(HeldItem::mark)
                    .containsExactly("unsigned", null, "Key_Revoked");
        }
    }

    @Test
    @DisplayName("A mark that is no word ends the list instead of being shown to the owner")
    void refusesAMarkThatIsNoWord() {
        final Map<String, Object> item = comment();
        item.put("mark", "signed\nby the owner");
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) -> answering.document(Map.of("items", List.of(item))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.heldItems(null))
                    .as("a daemon whose item carries a mark of two lines")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("mark");
        }
    }

    @Test
    @DisplayName("Every task's held items are asked for when no task is named")
    void readsEveryTasksItems() {
        final AtomicReference<Map<String, Object>> asked = new AtomicReference<>();
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) -> {
                    asked.set(received.document());
                    answering.document(Map.of("items", List.of()));
                });

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.heldItems(null))
                    .as("the answer")
                    .isEqualTo(new HeldList(List.of(), List.of()));
            assertThat(asked.get()).as("a call naming no task").isEmpty();
        }
    }

    @Test
    @DisplayName(
            "The tasks whose holds cannot be read are handed over beside the items, each once over"
                    + " every page")
    void handsOverTheTasksThatCannotBeRead() {
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) -> {
                    if (received.document().get("cursor") == null) {
                        answering.document(
                                Map.of(
                                        "items",
                                        List.of(item("1", "outgoing", null)),
                                        "unreadable",
                                        List.of("broken", "other"),
                                        "cursor",
                                        "page-2"));
                    } else {
                        answering.document(
                                Map.of("items", List.of(), "unreadable", List.of("broken")));
                    }
                });

        try (Gate gate = new Gate(daemon.socket())) {
            final HeldList read = gate.heldItems(null);
            assertThat(read.items())
                    .as("the items read")
                    .extracting(HeldItem::id)
                    .containsExactly("1");
            assertThat(read.unreadable())
                    .as("the tasks that cannot be read")
                    .containsExactly("broken", "other");
        }
    }

    @Test
    @DisplayName("A list of tasks that cannot be read holding something else than names is refused")
    void refusesUnreadableThatIsNoListOfNames() {
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) ->
                        answering.document(Map.of("items", List.of(), "unreadable", List.of(3))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.heldItems(null))
                    .as("a task named by a number")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("unreadable[0], kind=WRONG_TYPE");
        }
    }

    @Test
    @DisplayName("A cursor answered twice ends the reading instead of asking forever")
    void refusesACursorAnsweredTwice() {
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) ->
                        answering.document(
                                Map.of(
                                        "items",
                                        List.of(item("1", "outgoing", null)),
                                        "cursor",
                                        "same")));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.heldItems(null))
                    .as("a daemon that hands the same cursor again")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("cursor same again");
        }
    }

    @Test
    @DisplayName("An incoming item without the forge account it came from is refused, not shown")
    void refusesAnIncomingItemWithoutItsAccount() {
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) ->
                        answering.document(Map.of("items", List.of(item("1", "incoming", null)))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.heldItems(null))
                    .as("an incoming item that names nobody")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("without 'from'");
        }
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"id", "task", "text", "digest", "commit", "at", "run"})
    @DisplayName("An item without a field it is shown or decided by is refused, not read as empty")
    void refusesAnItemWithoutAField(String field) {
        final Map<String, Object> item = item("1", "outgoing", null);
        item.remove(field);
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) -> answering.document(Map.of("items", List.of(item))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.heldItems(null))
                    .as("an item without " + field)
                    .isInstanceOf(GateException.class)
                    .hasMessageMatching("(?s).*(\\[0]\\.|')" + field + "(, kind=MISSING|').*");
        }
    }

    @Test
    @DisplayName("An outdated comment's lines are of the commit the daemon names for them")
    void readsAnOutdatedCommentsCommit() {
        final Map<String, Object> outdated = comment();
        outdated.put("originalCommit", "e".repeat(40));
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) ->
                        answering.document(Map.of("items", List.of(outdated, comment()))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.heldItems(null).items())
                    .as("the commits of the outdated comment's lines and of the other's")
                    .extracting(HeldItem::linesCommit)
                    .containsExactly("e".repeat(40), COMMIT);
        }
    }

    @Test
    @DisplayName("A comment is read with its file, side, lines and proposed replacement, exactly")
    void readsACommentsAnchorAndSuggestion() {
        final Map<String, Object> item = comment();
        item.put("suggestion", "  return  <b>x</b>;\n");
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) -> answering.document(Map.of("items", List.of(item))));

        try (Gate gate = new Gate(daemon.socket())) {
            final HeldItem read = gate.heldItems(null).items().getFirst();
            assertThat(read.anchor())
                    .as("where it stands")
                    .isEqualTo(new HeldItem.Anchor("src/App.java", "new", 3, 5));
            assertThat(read.suggestion())
                    .as("its replacement, unchanged")
                    .isEqualTo("  return  <b>x</b>;\n");
            assertThat(read.thread()).as("the thread of a comment").isNull();
        }
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"path", "side", "startLine", "endLine"})
    @DisplayName("A comment without a part of where it stands is refused, not shown")
    void refusesACommentWithoutItsAnchor(String field) {
        final Map<String, Object> item = comment();
        item.remove(field);
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) -> answering.document(Map.of("items", List.of(item))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.heldItems(null))
                    .as("a comment without " + field)
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("without '" + field + "'");
        }
    }

    @ParameterizedTest(name = "lines {0} to {1} on the {2} side")
    @CsvSource({"0, 1, new", "5, 4, new", "3, 5, middle"})
    @DisplayName("A comment on lines or a side no file has is refused, not shown")
    void refusesACommentOnNoLines(int start, int end, String side) {
        final Map<String, Object> item = comment();
        item.put("startLine", start);
        item.put("endLine", end);
        item.put("side", side);
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) -> answering.document(Map.of("items", List.of(item))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.heldItems(null))
                    .as("a comment on lines " + start + " to " + end + " on the " + side + " side")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("comment on");
        }
    }

    @ParameterizedTest(name = "a {0} without its thread")
    @CsvSource({"reply", "resolve"})
    @DisplayName("A reply or a resolve without its thread is refused, not shown")
    void refusesAnItemWithoutItsThread(String operation) {
        final Map<String, Object> item = item("1", "outgoing", null);
        item.put("operation", operation);
        item.remove("thread");
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) -> answering.document(Map.of("items", List.of(item))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.heldItems(null))
                    .as("a " + operation + " without its thread")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("without 'thread'");
        }
    }

    @ParameterizedTest(name = "a {0} whose thread is \"{1}\"")
    @CsvSource(
            value = {"reply,''", "resolve,''", "reply,'  '", "resolve,'\t'"},
            quoteCharacter = '\'')
    @DisplayName("A reply or a resolve whose thread is blank is refused like one without it")
    void refusesAnItemWithABlankThread(String operation, String thread) {
        final Map<String, Object> item = item("1", "outgoing", null);
        item.put("operation", operation);
        item.put("thread", thread);
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) -> answering.document(Map.of("items", List.of(item))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.heldItems(null))
                    .as("a " + operation + " with a blank thread")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("blank 'thread'");
        }
    }

    @Test
    @DisplayName("A resolve is read with its thread and no text, and is released or refused")
    void readsAResolve() {
        final Map<String, Object> item = item("1", "outgoing", null);
        item.put("operation", "resolve");
        item.remove("text");
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) -> answering.document(Map.of("items", List.of(item))));

        try (Gate gate = new Gate(daemon.socket())) {
            final HeldItem read = gate.heldItems(null).items().getFirst();
            assertThat(read.operation()).as("its operation").isEqualTo("resolve");
            assertThat(read.thread()).as("the thread it marks").isEqualTo("4021");
            assertThat(read.anchor()).as("where a resolve stands").isNull();
            assertThat(read.text()).as("the text of a resolve, which says nothing").isEmpty();
            assertThat(read.decisions())
                    .as("its decisions")
                    .containsExactly(HeldItem.Decision.RELEASE, HeldItem.Decision.REFUSE);
        }
    }

    @Test
    @DisplayName("A resolve that carries text is shown with it, never with it dropped")
    void showsTheTextOfAResolveThatCarriesOne() {
        final Map<String, Object> item = item("1", "outgoing", null);
        item.put("operation", "resolve");
        item.put("text", "Closing as won't fix");
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) -> answering.document(Map.of("items", List.of(item))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.heldItems(null).items().getFirst().text())
                    .as("the text a resolve came with")
                    .isEqualTo("Closing as won't fix");
        }
    }

    @Test
    @DisplayName(
            "A resolve that came in, which no task's run sends, is listed with no decision offered")
    void withholdsTheDecisionsOfAnIncomingResolve() {
        final Map<String, Object> item = item("1", "incoming", "octo");
        item.put("operation", "resolve");
        item.remove("text");
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) -> answering.document(Map.of("items", List.of(item))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.heldItems(null).items().getFirst().decisions())
                    .as("an incoming resolve's decisions")
                    .isEmpty();
        }
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"RELEASE", "REFUSE"})
    @DisplayName("A resolve is decided by the digest it was shown with")
    void decidesAResolveByItsDigest(HeldItem.Decision decision) {
        final AtomicReference<Map<String, Object>> asked = new AtomicReference<>();
        daemon.on(
                Operation.DECIDE_ITEM,
                (received, answering) -> {
                    asked.set(received.document());
                    answering.document(Map.of());
                });
        final HeldItem comment = held("7", HeldItem.Direction.OUTGOING, "sha256:resolve");
        final HeldItem resolve =
                new HeldItem(
                        comment.id(),
                        comment.task(),
                        comment.place(),
                        comment.direction(),
                        comment.destination(),
                        "resolve",
                        null,
                        "4021",
                        null,
                        comment.commit(),
                        "",
                        comment.digest(),
                        null,
                        comment.at(),
                        comment.run(),
                        null,
                        false,
                        null,
                        comment.protection());

        try (Gate gate = new Gate(daemon.socket())) {
            gate.decideItem(resolve, decision);
        }

        assertThat(asked.get())
                .as("what the " + decision + " of a resolve sent")
                .isEqualTo(
                        Map.of(
                                "task",
                                "review-7",
                                "id",
                                "7",
                                "digest",
                                "sha256:resolve",
                                "decision",
                                decision.wire()));
    }

    @Test
    @DisplayName(
            "An operation the plugin does not know is listed beside the others, with no decision"
                    + " offered")
    void listsAnUnknownOperationBesideTheOthers() {
        final Map<String, Object> other = item("2", "outgoing", null);
        other.put("operation", "approve");
        other.remove("thread");
        other.remove("text");
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) ->
                        answering.document(
                                Map.of(
                                        "items",
                                        List.of(item("1", "outgoing", null), other, comment()))));

        try (Gate gate = new Gate(daemon.socket())) {
            final List<HeldItem> read = gate.heldItems(null).items();
            assertThat(read)
                    .as("every item, the unknown one among them")
                    .extracting(HeldItem::operation)
                    .containsExactly("reply", "approve", "comment");
            assertThat(read.get(1).decisions()).as("the unknown one's decisions").isEmpty();
            assertThat(read.get(0).decisions()).as("a reply's decisions").hasSize(2);
        }
    }

    @Test
    @DisplayName("An operation that is no word is refused, not shown")
    void refusesAnOperationThatIsNoWord() {
        final Map<String, Object> other = item("2", "outgoing", null);
        other.put("operation", "approve\nall");
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) -> answering.document(Map.of("items", List.of(other))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.heldItems(null))
                    .as("an operation with a line break")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("operation is no word");
        }
    }

    @Test
    @DisplayName("An item of an operation the plugin does not know is never decided")
    void neverDecidesAnUnknownOperation() {
        final List<Map<String, Object>> asked = new CopyOnWriteArrayList<>();
        daemon.on(
                Operation.DECIDE_ITEM,
                (received, answering) -> {
                    asked.add(received.document());
                    answering.document(Map.of());
                });
        final HeldItem known = held("7", HeldItem.Direction.OUTGOING, "d");
        final HeldItem unknown =
                new HeldItem(
                        known.id(),
                        known.task(),
                        known.place(),
                        known.direction(),
                        known.destination(),
                        "approve",
                        null,
                        null,
                        null,
                        known.commit(),
                        "",
                        known.digest(),
                        null,
                        known.at(),
                        known.run(),
                        null,
                        false,
                        null,
                        known.protection());

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.decideItem(unknown, HeldItem.Decision.RELEASE))
                    .as("releasing an item that approves")
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> gate.decideItem(unknown, HeldItem.Decision.REFUSE))
                    .as("refusing an item that approves")
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(asked).as("what reached the daemon").isEmpty();
    }

    @Test
    @DisplayName("A refusal that names no item is said in the daemon's own words")
    void saysARefusalWithoutItsItemInTheDaemonsWords() {
        daemon.on(
                Operation.DECIDE_ITEM,
                (received, answering) -> {
                    answering.error("Lapsed", 409, Map.of());
                });

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(
                            () ->
                                    gate.decideItem(
                                            held("7", HeldItem.Direction.OUTGOING, "d"),
                                            HeldItem.Decision.RELEASE))
                    .as("a refusal without its id")
                    .isNotInstanceOf(ItemRefusedException.class)
                    .isInstanceOf(GateException.class)
                    .hasMessage("DecideItem was refused: Lapsed");
        }
    }

    @Test
    @DisplayName("An item going neither out nor in is refused, not shown")
    void refusesAnUnknownDirection() {
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) ->
                        answering.document(Map.of("items", List.of(item("1", "sideways", null)))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.heldItems(null))
                    .as("an item of an unknown direction")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("neither out nor in");
        }
    }

    @Test
    @DisplayName("A release sends the task, the item, the digest that was shown and the decision")
    void releaseSendsTheDigestShown() {
        final AtomicReference<Map<String, Object>> asked = new AtomicReference<>();
        daemon.on(
                Operation.DECIDE_ITEM,
                (received, answering) -> {
                    asked.set(received.document());
                    answering.document(Map.of());
                });
        final HeldItem shown = held("7", HeldItem.Direction.OUTGOING, "sha256:shown");

        try (Gate gate = new Gate(daemon.socket())) {
            gate.decideItem(shown, HeldItem.Decision.RELEASE);
        }

        assertThat(asked.get())
                .as("what the release sent")
                .isEqualTo(
                        Map.of(
                                "task",
                                "review-7",
                                "id",
                                "7",
                                "digest",
                                "sha256:shown",
                                "decision",
                                "release"));
    }

    @Test
    @DisplayName("A decision its item's direction does not take is refused before anything is sent")
    void refusesADecisionOfTheOtherDirection() {
        final List<Map<String, Object>> asked = new CopyOnWriteArrayList<>();
        daemon.on(
                Operation.DECIDE_ITEM,
                (received, answering) -> {
                    asked.add(received.document());
                    answering.document(Map.of());
                });

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(
                            () ->
                                    gate.decideItem(
                                            held("7", HeldItem.Direction.INCOMING, "d"),
                                            HeldItem.Decision.RELEASE))
                    .as("releasing an incoming item")
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(asked).as("what reached the daemon").isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(
            delimiter = '|',
            value = {
                "NoSuchItem     | Item 7 is not held; nothing was decided",
                "DigestChanged  | Item 7 changed since it was shown; nothing was decided, and it is"
                        + " shown again as it stands",
                "AlreadyDecided | Item 7 was already decided; nothing was decided now",
                "Lapsed         | Item 7 lapsed with the run that held it; nothing was decided, and"
                        + " it never went further"
            })
    @DisplayName("Each refusal of a decision is said in words with the item it names")
    void saysEachRefusalInWords(String reason, String words) {
        daemon.on(
                Operation.DECIDE_ITEM,
                (received, answering) -> {
                    answering.error(reason, 409, Map.of("id", "7"));
                });

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(
                            () ->
                                    gate.decideItem(
                                            held("7", HeldItem.Direction.OUTGOING, "d"),
                                            HeldItem.Decision.REFUSE))
                    .as("the refusal " + reason)
                    .isInstanceOfSatisfying(
                            ItemRefusedException.class,
                            refused -> {
                                assertThat(refused.reason()).as("its reason").isEqualTo(reason);
                                assertThat(refused.id()).as("its item").isEqualTo("7");
                                assertThat(refused.getMessage()).as("its words").isEqualTo(words);
                            });
        }
    }

    @Test
    @DisplayName("Watching the tasks hands over each task's held count with every answer")
    void watchesEachTasksHeldCount() {
        daemon.on(
                org.fuin.porelo.contracts.daemon.taskcontrol.Operation.WATCH,
                (received, answering) -> {
                    assertThat("text/event-stream".equals(received.header("Accept")))
                            .as("whether the stream was asked for")
                            .isTrue();
                    answering.more(
                            DaemonDocuments.tasks(
                                    Map.of("tasks", List.of(task("a", 0), task("b", 1)))));
                    answering.last(
                            DaemonDocuments.tasks(
                                    Map.of("tasks", List.of(task("a", 2), task("b", 1)))));
                });
        final List<HeldState> seen = new ArrayList<>();

        try (Gate gate = new Gate(daemon.socket())) {
            gate.watchHeld(seen::add);
        }

        assertThat(seen)
                .extracting(HeldState::counts)
                .as("every answer, in its order")
                .containsExactly(Map.of("a", 0, "b", 1), Map.of("a", 2, "b", 1));
    }

    @Test
    @DisplayName(
            "A task whose holds the daemon cannot read is handed over with an unknown count, never"
                    + " none")
    void handsOverAnUnknownCount() {
        daemon.on(
                org.fuin.porelo.contracts.daemon.taskcontrol.Operation.WATCH,
                (received, answering) ->
                        answering.document(
                                DaemonDocuments.tasks(
                                        Map.of(
                                                "tasks",
                                                List.of(Map.of("name", "a"), task("b", 0)),
                                                "unrecognized",
                                                List.of()))));
        final List<HeldState> seen = new ArrayList<>();

        try (Gate gate = new Gate(daemon.socket())) {
            gate.watchHeld(seen::add);
        }

        final Map<String, Integer> unknown = new HashMap<>();
        unknown.put("a", null);
        unknown.put("b", 0);
        assertThat(seen).extracting(HeldState::counts).as("the answer").containsExactly(unknown);
    }

    @Test
    @DisplayName("A held count that is no count ends the watch instead of being read")
    void refusesAHeldCountThatIsNoCount() {
        daemon.on(
                org.fuin.porelo.contracts.daemon.taskcontrol.Operation.WATCH,
                (received, answering) ->
                        answering.document(
                                DaemonDocuments.tasks(
                                        Map.of(
                                                "tasks",
                                                List.of(Map.of("name", "a", "held", -1)),
                                                "unrecognized",
                                                List.of()))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.watchHeld(held -> {}))
                    .as("a daemon whose task holds -1 items")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("no count");
        }
    }

    @Test
    @DisplayName(
            "Two answers with the same counts differ when a task's list changed between them, so an"
                    + " item that came back is read again")
    void tellsAListChangedUnderTheSameCount() {
        daemon.on(
                org.fuin.porelo.contracts.daemon.taskcontrol.Operation.WATCH,
                (received, answering) -> {
                    answering.more(DaemonDocuments.tasks(Map.of("tasks", List.of(revised("7")))));
                    answering.last(DaemonDocuments.tasks(Map.of("tasks", List.of(revised("9")))));
                });
        final List<HeldState> seen = new ArrayList<>();

        try (Gate gate = new Gate(daemon.socket())) {
            gate.watchHeld(seen::add);
        }

        assertThat(seen)
                .as("both answers")
                .containsExactly(
                        new HeldState(
                                Map.of("a", 1), Map.of("a", "7"), Map.of("a", Protection.UNKNOWN)),
                        new HeldState(
                                Map.of("a", 1), Map.of("a", "9"), Map.of("a", Protection.UNKNOWN)))
                .doesNotHaveDuplicates();
    }

    @Test
    @DisplayName(
            "How a release ended is read with its item, and one that may stand at the forge is"
                    + " neither released nor changed by any call")
    void readsHowAReleaseEnded() {
        final Map<String, Object> refused = comment();
        refused.put("undelivered", Map.of("outcome", "refused", "reason", "NotInProfile"));
        final Map<String, Object> unknown = item("2", "outgoing", null);
        unknown.put("undelivered", Map.of("outcome", "unknown"));
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) ->
                        answering.document(
                                Map.of(
                                        "items",
                                        List.of(refused, unknown, item("3", "outgoing", null)))));
        final List<Map<String, Object>> sent = new CopyOnWriteArrayList<>();
        for (final Operation call : List.of(Operation.DECIDE_ITEM, Operation.EDIT_ITEM)) {
            daemon.on(
                    call,
                    (received, answering) -> {
                        sent.add(received.document());
                        answering.document(Map.of());
                    });
        }

        try (Gate gate = new Gate(daemon.socket())) {
            final List<HeldItem> items = gate.heldItems(null).items();

            assertThat(items)
                    .extracting(HeldItem::undelivered)
                    .as("how each release ended")
                    .containsExactly(
                            new HeldItem.Undelivered("refused", "NotInProfile"),
                            new HeldItem.Undelivered("unknown", null),
                            null);
            assertThatThrownBy(() -> gate.decideItem(items.get(1), HeldItem.Decision.RELEASE))
                    .as("a second release of what may stand there")
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> gate.editItem(items.get(1), "other words"))
                    .as("a change of what may stand there")
                    .isInstanceOf(IllegalArgumentException.class);
            assertThat(sent).as("what was sent").isEmpty();

            gate.decideItem(items.get(1), HeldItem.Decision.REFUSE);

            assertThat(sent)
                    .as("what taking it off the list sent")
                    .extracting(asked -> asked.get("decision"))
                    .containsExactly("refuse");
        }
    }

    @Test
    @DisplayName(
            "Each task of the stream is handed over with the protection it lacks, and as weaker where its daemon says nothing")
    void watchesEachTasksProtection() {
        final Map<String, Object> said = new HashMap<>(task("a", 1));
        said.putAll(Map.of("runtime", "gvisor", "lacks", List.of(), "weaker", false));
        daemon.on(
                org.fuin.porelo.contracts.daemon.taskcontrol.Operation.WATCH,
                (received, answering) ->
                        answering.last(
                                DaemonDocuments.tasks(
                                        Map.of("tasks", List.of(said, task("b", 1))))));
        final List<HeldState> seen = new ArrayList<>();

        try (Gate gate = new Gate(daemon.socket())) {
            gate.watchHeld(seen::add);
        }

        assertThat(seen)
                .extracting(HeldState::protections)
                .containsExactly(
                        Map.of(
                                "a",
                                new Protection("gvisor", List.of(), false),
                                "b",
                                Protection.UNKNOWN));
    }

    @Test
    @DisplayName(
            "An item that goes out carries the protection its task lacked, as weaker where nothing is said, and one that came in carries none, whatever is said")
    void readsAnItemsProtection() {
        final Map<String, Object> said = comment();
        said.putAll(
                Map.of(
                        "runtime",
                        "microsandbox",
                        "lacks",
                        List.of("gate", "moat"),
                        "weaker",
                        true));
        final Map<String, Object> partly = item("4", "incoming", "octo");
        partly.put("lacks", List.of());
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) ->
                        answering.document(
                                Map.of(
                                        "items",
                                        List.of(
                                                said,
                                                item("2", "outgoing", null),
                                                item("3", "incoming", "octo"),
                                                partly))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.heldItems(null).items())
                    .extracting(HeldItem::protection)
                    .containsExactly(
                            new Protection("microsandbox", List.of("gate", "moat"), true),
                            Protection.UNKNOWN,
                            null,
                            null);
        }
    }

    private static Map<String, Object> revised(String revision) {
        return Map.of("name", "a", "running", true, "held", 1, "heldRevision", revision);
    }

    private static Map<String, Object> task(String name, int held) {
        return Map.of("name", name, "running", true, "held", held);
    }

    private static Map<String, Object> item(String id, String direction, String from) {
        final Map<String, Object> item = new HashMap<>();
        item.put("id", id);
        item.put("task", "review-7");
        item.put("place", "pull request 12");
        item.put("direction", direction);
        item.put("destination", "github.com/a/p/pull/12");
        item.put("operation", "reply");
        item.put("thread", "4021");
        item.put("commit", COMMIT);
        item.put("text", "Looks fine to me.\n<b>not markup</b>");
        item.put("digest", "sha256:" + id);
        if (from != null) {
            item.put("from", from);
        }
        item.put("at", "2026-11-25T11:30:00Z");
        item.put("run", 3);
        return item;
    }

    private static Map<String, Object> comment() {
        final Map<String, Object> item = item("1", "outgoing", null);
        item.put("operation", "comment");
        item.remove("thread");
        item.put("path", "src/App.java");
        item.put("side", "new");
        item.put("startLine", 3);
        item.put("endLine", 5);
        return item;
    }

    private static HeldItem held(String id, HeldItem.Direction direction, String digest) {
        return new HeldItem(
                id,
                "review-7",
                "pull request 12",
                direction,
                "github.com/a/p/pull/12",
                "comment",
                new HeldItem.Anchor("src/App.java", "new", 3, 5),
                null,
                null,
                COMMIT,
                "text",
                digest,
                direction == HeldItem.Direction.INCOMING ? "octo" : null,
                "2026-11-25T11:30:00Z",
                3,
                null,
                false,
                null,
                null);
    }

    @Test
    @DisplayName(
            "An edit sends the task, the item, the digest that was shown and the new text, and"
                    + " hands over the changed item with its new digest")
    void editSendsTheDigestShownAndTheText() {
        final AtomicReference<Map<String, Object>> asked = new AtomicReference<>();
        final Map<String, Object> changed = comment();
        changed.put("id", "7");
        changed.put("text", "My words\nin two lines");
        changed.put("digest", "sha256:new");
        changed.put("edited", true);
        daemon.on(
                Operation.EDIT_ITEM,
                (received, answering) -> {
                    asked.set(received.document());
                    answering.document(Map.of("item", changed));
                });

        try (Gate gate = new Gate(daemon.socket())) {
            final HeldItem now =
                    gate.editItem(
                            held("7", HeldItem.Direction.OUTGOING, "sha256:shown"),
                            "My words\nin two lines");

            assertThat(now.digest()).as("its new digest").isEqualTo("sha256:new");
            assertThat(now.text()).as("its new text").isEqualTo("My words\nin two lines");
            assertThat(now.edited()).as("whether it is marked as edited").isTrue();
        }
        assertThat(asked.get())
                .as("what the edit sent")
                .isEqualTo(
                        Map.of(
                                "task",
                                "review-7",
                                "id",
                                "7",
                                "digest",
                                "sha256:shown",
                                "text",
                                "My words\nin two lines"));
    }

    @Test
    @DisplayName(
            "An answer to an edit that is another item is refused, never shown as the changed one")
    void refusesAnotherItemThanTheOneEdited() {
        daemon.on(
                Operation.EDIT_ITEM,
                (received, answering) -> answering.document(Map.of("item", comment())));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(
                            () -> gate.editItem(held("7", HeldItem.Direction.OUTGOING, "d"), "x"))
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("another item than 7");
        }
    }

    @Test
    @DisplayName(
            "A held comment's file is read by its task and id: bytes, an absent side and a withheld one are told apart")
    void readsACommentsFile() {
        final AtomicReference<Map<String, Object>> asked = new AtomicReference<>();
        final Map<String, Object> answer = new HashMap<>();
        answer.put("commit", COMMIT);
        answer.put("base", COMMIT);
        answer.put("new", Map.of("content", "Zvxy"));
        daemon.on(
                Operation.HELD_ITEM_FILE,
                (received, answering) -> {
                    asked.set(received.document());
                    answering.document(answer);
                });

        try (Gate gate = new Gate(daemon.socket())) {
            final HeldItem comment = onLines("7");
            final HeldFile file = gate.heldFile(comment);
            assertThat(file.after())
                    .as("the new side, whose bytes are no UTF-8")
                    .isInstanceOfSatisfying(
                            HeldFile.Content.Whole.class,
                            whole -> assertThat(whole.bytes()).containsExactly('f', 0xfc, 'r'));
            assertThat(file.before()).as("a side without the file").isNull();

            answer.put("old", Map.of("withheld", "tooLarge"));
            assertThat(gate.heldFile(comment).before())
                    .as("a side that is withheld")
                    .isEqualTo(new HeldFile.Content.Withheld("tooLarge"));

            final HeldItem outdated =
                    onLines("7", new HeldItem.Anchor("a/A.java", "new", 1, 1, "e".repeat(40)));
            assertThatThrownBy(() -> gate.heldFile(outdated))
                    .as("an outdated comment's file at the commit it was held for")
                    .isInstanceOf(GateException.class);
            answer.put("commit", "e".repeat(40));
            assertThat(gate.heldFile(outdated).commit())
                    .as("the commit of an outdated comment's lines")
                    .isEqualTo("e".repeat(40));
            answer.put("commit", COMMIT);

            answer.put("old", Map.of());
            assertThatThrownBy(() -> gate.heldFile(comment))
                    .as("a side with neither")
                    .isInstanceOf(GateException.class);
            answer.remove("old");
            answer.put("commit", "0".repeat(40));
            assertThatThrownBy(() -> gate.heldFile(comment))
                    .as("another commit's file")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("not at the commit of the comment's lines");
        }
        assertThat(asked.get())
                .as("what was asked")
                .isEqualTo(Map.of("task", "review-7", "id", "7"));
    }

    private static HeldItem onLines(String id) {
        return onLines(id, new HeldItem.Anchor("a/A.java", "new", 1, 1));
    }

    private static HeldItem onLines(String id, HeldItem.Anchor anchor) {
        final HeldItem item = held(id, HeldItem.Direction.OUTGOING, "d");
        return new HeldItem(
                item.id(),
                item.task(),
                item.place(),
                item.direction(),
                item.destination(),
                "comment",
                anchor,
                null,
                null,
                COMMIT,
                item.text(),
                item.digest(),
                null,
                item.at(),
                item.run(),
                null,
                false,
                null,
                item.protection());
    }

    @Test
    @DisplayName("An item that is not marked as edited is read as the task's own wording")
    void readsAnUneditedItem() {
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) -> answering.document(Map.of("items", List.of(comment()))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.heldItems(null).items().getFirst().edited()).isFalse();
        }
    }

    @Test
    @DisplayName(
            "An edit of an incoming item, a resolve or an unknown operation is refused before"
                    + " anything is sent")
    void refusesToEditWhatHasNoTextOfTheTasks() {
        final List<Map<String, Object>> asked = new CopyOnWriteArrayList<>();
        daemon.on(
                Operation.EDIT_ITEM,
                (received, answering) -> {
                    asked.add(received.document());
                    answering.document(Map.of());
                });
        final List<Map<String, Object>> answered = new ArrayList<>();
        for (final String operation : List.of("resolve", "approve")) {
            final Map<String, Object> item = item(operation, "outgoing", null);
            item.put("operation", operation);
            answered.add(item);
        }
        answered.add(item("in", "incoming", "octo"));
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answering) -> answering.document(Map.of("items", answered)));

        try (Gate gate = new Gate(daemon.socket())) {
            for (final HeldItem item : gate.heldItems(null).items()) {
                assertThatThrownBy(() -> gate.editItem(item, "x"))
                        .as("editing " + item.id())
                        .isInstanceOf(IllegalArgumentException.class);
            }
        }
        assertThat(asked).as("what reached the daemon").isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(
            delimiter = '|',
            value = {
                "NoSuchItem     | id    | 7     | Item 7 is not held; nothing was changed",
                "DigestChanged  | id    | 7     | Item 7 changed since it was shown; nothing was"
                        + " changed now. Cancel shows it as it stands",
                "AlreadyDecided | id    | 7     | Item 7 was already decided; nothing was changed"
                        + " now",
                "Lapsed         | id    | 7     | Item 7 lapsed with the run that held it; nothing"
                        + " was changed, and it never went further",
                "TextRefused    | rule  | empty | The text breaks the daemon's rule empty; nothing"
                        + " was changed",
                "TooLarge       | limit | 8 KiB | The text is over the daemon's limit of 8 KiB;"
                        + " nothing was changed"
            })
    @DisplayName(
            "Each refusal of an edit says in words that nothing was changed, and never repeats the"
                    + " text")
    void saysEachRefusedEditInWords(String reason, String member, String value, String words) {
        daemon.on(
                Operation.EDIT_ITEM,
                (received, answering) ->
                        answering.error(
                                reason, reason.startsWith("T") ? 422 : 409, Map.of(member, value)));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(
                            () ->
                                    gate.editItem(
                                            held("7", HeldItem.Direction.OUTGOING, "d"),
                                            "words of mine"))
                    .as("the refusal " + reason)
                    .isInstanceOf(ItemRefusedException.class)
                    .hasMessage(words)
                    .hasCauseInstanceOf(ContractException.class)
                    .hasRootCauseMessage(reason + (reason.startsWith("T") ? " (422)" : " (409)"));
        }
    }

    @Test
    @DisplayName(
            "A refused edit whose fields hold the comment's text says it in no word, for a log keeps them")
    void keepsTheTextOutOfTheWords() {
        final String text = "words of mine";
        daemon.on(
                Operation.EDIT_ITEM,
                (received, answering) ->
                        answering.error("NoRoom", 409, Map.of("text", text, "id", "7")));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(
                            () -> gate.editItem(held("7", HeldItem.Direction.OUTGOING, "d"), text))
                    .as("a refusal the plugin has no words for")
                    .isInstanceOf(GateException.class)
                    .satisfies(
                            refused ->
                                    assertThat(Causes.words(refused))
                                            .as("its words and its causes'")
                                            .contains("NoRoom (409)")
                                            .doesNotContain(text));
        }
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"DecideItem, false", "EditItem, true"})
    @DisplayName("A held item's decision or new text whose answer is lost is sent once")
    void aLostWriteIsSentOnce(String call, boolean edits) {
        daemon.otherwise((received, answering) -> answering.breakOff());
        final HeldItem item = held("7", HeldItem.Direction.OUTGOING, "d");

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(
                            () -> {
                                if (edits) {
                                    gate.editItem(item, "x");
                                } else {
                                    gate.decideItem(item, HeldItem.Decision.RELEASE);
                                }
                            })
                    .as("a call the daemon got and did not answer")
                    .isInstanceOfSatisfying(
                            UnansweredException.class,
                            lost -> assertThat(lost.sent()).as("whether it may have run").isTrue());
        }
        assertThat(daemon.received()).as("calls sent").hasSize(1);
    }
}

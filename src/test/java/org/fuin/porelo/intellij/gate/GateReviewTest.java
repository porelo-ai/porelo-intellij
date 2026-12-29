package org.fuin.porelo.intellij.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.fuin.porelo.contracts.daemon.gate.Operation;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.standin.HttpStandIn;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Speaks the review's calls - a push's files and its comment threads - with a stand-in daemon on a
 * real unix socket, whose answers carry the fields the daemon's interface gives them.
 */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason =
                "its stand-in daemon, porelo-contracts-http-stand-in's HttpStandIn, makes its socket owner-only with POSIX permissions, which Windows has not")
class GateReviewTest {

    private static final String COMMIT = "9119cf0a6a99d1e2b3c4d5e6f708192a3b4c5d6e";

    private static final String BASE = "0123456789abcdef0123456789abcdef01234567";

    private static final String GUID = "3f2b8c1e-0d4a-4b6e-9a7f-1c2d3e4f5a6b";

    private static final String THREAD = "7a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d";

    @TempDir Path dir;

    private HttpStandIn daemon;

    private final AtomicReference<Map<String, Object>> asked = new AtomicReference<>();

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
            "A push that changes a binary file is read, its lines uncounted as the daemon says")
    void readsAPushWithABinaryFile() {
        daemon.on(
                Operation.REVIEW,
                (received, answering) -> answering.document(review(file("logo.png", -1))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.review("porelo", "core", "app", COMMIT).files())
                    .extracting(Review.File::added, Review.File::removed)
                    .as("the lines of a binary file")
                    .containsExactly(tuple(-1, -1));
        }
    }

    @Test
    @DisplayName("Any other count of lines below zero is refused")
    void refusesAnyOtherCountOfLinesBelowZero() {
        daemon.on(
                Operation.REVIEW,
                (received, answering) -> answering.document(review(file("a", -2))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.review("porelo", "core", "app", COMMIT))
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("'added' with -2");
        }
    }

    @Test
    @DisplayName(
            "A push's threads are read page by page, by the fields the daemon takes, until it gives no cursor")
    void readsEveryPageOfAPush() {
        final List<Map<String, Object>> calls = new ArrayList<>();
        daemon.on(
                Operation.COMMENTS,
                (received, answering) -> {
                    calls.add(received.document());
                    final Object cursor = received.document().get("cursor");
                    if (cursor == null) {
                        answering.document(Map.of("sarif", "page 1", "cursor", "c1"));
                    } else if (cursor.equals("c1")) {
                        answering.document(Map.of("sarif", "page 2", "cursor", "c2"));
                    } else {
                        answering.document(Map.of("sarif", "page 3"));
                    }
                });

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.comments("porelo", "core", "app"))
                    .as("the pages, in order")
                    .containsExactly("page 1", "page 2", "page 3");
        }
        assertThat(calls)
                .extracting(call -> call.get("cursor"))
                .as("the cursor each page was asked with")
                .containsExactly(null, "c1", "c2");
        assertThat(calls.getFirst())
                .as("the first page's call")
                .containsEntry("name", "app")
                .doesNotContainKeys("run", "round");
    }

    @Test
    @DisplayName("A daemon that answers the same cursor again is left, never read forever")
    void aCursorAnsweredAgainIsRefused() {
        final AtomicInteger calls = new AtomicInteger();
        daemon.on(
                Operation.COMMENTS,
                (received, answering) -> {
                    calls.incrementAndGet();
                    answering.document(Map.of("sarif", "page", "cursor", "same"));
                });

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.comments("porelo", "core", "app"))
                    .as("a cursor that does not move")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("same");
        }
        assertThat(calls).as("pages asked").hasValue(2);
    }

    @Test
    @DisplayName("A push of more than 100 pages is read to its last page")
    void aLongPushIsReadToItsEnd() {
        final int last = 150;
        daemon.on(
                Operation.COMMENTS,
                (received, answering) -> {
                    final Object cursor = received.document().get("cursor");
                    final int page = cursor == null ? 1 : Integer.parseInt((String) cursor);
                    answering.document(
                            page == last
                                    ? Map.of("sarif", "page " + page)
                                    : Map.of(
                                            "sarif",
                                            "page " + page,
                                            "cursor",
                                            String.valueOf(page + 1)));
                });

        try (Gate gate = new Gate(daemon.socket())) {
            final List<String> pages = gate.comments("porelo", "core", "app");
            assertThat(pages).as("every page of the push").hasSize(last);
            assertThat(pages.getLast()).as("the push's last page").isEqualTo("page " + last);
        }
    }

    @Test
    @DisplayName("A read that never ends is left once its reader is interrupted, as Cancel does")
    void aReadWithoutEndIsLeftOnInterrupt() throws Exception {
        final AtomicInteger calls = new AtomicInteger();
        daemon.on(
                Operation.COMMENTS,
                (received, answering) ->
                        answering.document(
                                Map.of("sarif", "page", "cursor", "c" + calls.incrementAndGet())));
        final AtomicReference<Throwable> failed = new AtomicReference<>();

        try (Gate gate = new Gate(daemon.socket())) {
            final Thread reader =
                    Thread.ofVirtual()
                            .start(
                                    () -> {
                                        try {
                                            gate.comments("porelo", "core", "app");
                                        } catch (RuntimeException ex) {
                                            failed.set(ex);
                                        }
                                    });
            final long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (calls.get() < 3 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertThat(calls.get())
                    .as("pages asked before the interrupt")
                    .isGreaterThanOrEqualTo(3);
            reader.interrupt();
            reader.join(Duration.ofSeconds(10));
            assertThat(reader.isAlive()).as("the reader after its interrupt").isFalse();
        }
        assertThat(failed.get())
                .as("how a run without end is left")
                .isInstanceOf(GateException.class)
                .hasMessageContaining("interrupted");
    }

    @Test
    @DisplayName("Resolving and reopening a thread name it, and read back the state it is in now")
    void resolvesAndReopensAThread() {
        final List<Map<String, Object>> calls = new ArrayList<>();
        daemon.on(
                Operation.RESOLVE_THREAD,
                (received, answering) -> {
                    calls.add(received.document());
                    answering.document(
                            Map.of(
                                    "thread",
                                    THREAD,
                                    "state",
                                    Boolean.TRUE.equals(received.document().get("reopen"))
                                            ? "open"
                                            : "resolved"));
                });

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.resolveThread("porelo", "core", "app", THREAD, false))
                    .as("resolved")
                    .isTrue();
            assertThat(gate.resolveThread("porelo", "core", "app", THREAD, true))
                    .as("resolved after reopening")
                    .isFalse();
        }
        assertThat(calls.getFirst())
                .as("resolving")
                .containsEntry("thread", THREAD)
                .doesNotContainKey("reopen");
        assertThat(calls.getLast()).as("reopening").containsEntry("reopen", true);
    }

    @Test
    @DisplayName(
            "A blank thread is refused before ResolveThread is asked, so a blank answer can never pass as the thread asked for")
    void aBlankThreadIsNeverResolved() {
        final AtomicInteger calls = new AtomicInteger();
        daemon.on(
                Operation.RESOLVE_THREAD,
                (received, answering) -> {
                    calls.incrementAndGet();
                    answering.document(Map.of("thread", " ", "state", "resolved"));
                });

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.resolveThread("porelo", "core", "app", " ", false))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(calls).as("resolves sent").hasValue(0);
    }

    @Test
    @DisplayName(
            "A resolve answered for another thread, or with a state the plugin does not know, is refused rather than shown")
    void aResolveAnsweredWrongIsRefused() {
        final AtomicInteger call = new AtomicInteger();
        daemon.on(
                Operation.RESOLVE_THREAD,
                (received, answering) ->
                        answering.document(
                                call.getAndIncrement() == 0
                                        ? Map.of("thread", GUID, "state", "resolved")
                                        : Map.of("thread", THREAD, "state", "closed")));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.resolveThread("porelo", "core", "app", THREAD, false))
                    .as("an answer for another thread")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining(GUID);
        }
        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.resolveThread("porelo", "core", "app", THREAD, false))
                    .as("a state of 'closed'")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("closed");
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("refusals")
    @DisplayName("Each refusal of a comment call is said in words, with its reason named")
    void eachRefusalIsSaidInWords(String error, Map<String, Object> fields, String words) {
        daemon.on(
                Operation.RESOLVE_THREAD,
                (received, answering) -> {
                    answering.error(error, 409, fields);
                });

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.resolveThread("porelo", "core", "app", THREAD, false))
                    .as("the refusal %s", error)
                    .isInstanceOfSatisfying(
                            ReviewRefusedException.class,
                            refused ->
                                    assertThat(refused.reason()).as("the reason").isEqualTo(error))
                    .hasMessageContaining(words)
                    .hasMessageContaining("nothing was stored or changed")
                    .hasCauseInstanceOf(ContractException.class)
                    .hasRootCauseMessage(error + " (409)");
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("refusedDecisions")
    @DisplayName("Each named refusal of a decision keeps the daemon's own answer as its cause")
    void aRefusedDecisionKeepsTheDaemonsAnswer(
            String error, Map<String, Object> fields, Class<? extends GateException> type) {
        for (final Operation call : List.of(Operation.APPROVE, Operation.REJECT)) {
            daemon.on(call, (received, answering) -> answering.error(error, 409, fields));
        }

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(
                            () -> {
                                if (error.equals("NewerPushWaits")) {
                                    gate.reject("porelo", "core", "app", COMMIT, "why");
                                } else {
                                    gate.approve("porelo", "core", "app", null, COMMIT);
                                }
                            })
                    .as("the refusal %s", error)
                    .isInstanceOf(type)
                    .hasCauseInstanceOf(ContractException.class)
                    .hasRootCauseMessage(error + " (409)");
        }
    }

    static Stream<Arguments> refusedDecisions() {
        return Stream.of(
                Arguments.of(
                        "MovedSinceReview",
                        Map.of("name", "app", "reviewed", COMMIT, "now", BASE),
                        MovedSinceReviewException.class),
                Arguments.of(
                        "NewerPushWaits",
                        Map.of("name", "app", "reviewed", COMMIT, "now", BASE),
                        NewerPushWaitsException.class),
                Arguments.of(
                        "BranchExists",
                        Map.of("branch", "porelo/app", "at", "4d2e9a1"),
                        BranchExistsException.class),
                Arguments.of(
                        "BranchCheckedOut",
                        Map.of("branch", "porelo/app", "checkout", "/w/app"),
                        BranchCheckedOutException.class));
    }

    static Stream<Arguments> refusals() {
        return Stream.of(
                Arguments.of("NoSuchPush", Map.of(), "does not wait"),
                Arguments.of("TooLarge", Map.of("limit", "8 KiB"), "8 KiB"),
                Arguments.of("AnchorOutsideBlob", Map.of(), "not in the file"),
                Arguments.of("FixOutsideAnchor", Map.of(), "suggestion"),
                Arguments.of("OldSideFix", Map.of(), "new side"),
                Arguments.of("NoSuchThread", Map.of(), "not on this push"),
                Arguments.of("CursorRefused", Map.of(), "again"),
                Arguments.of("IdReused", Map.of(), "another comment"));
    }

    @Test
    @DisplayName("A refusal without its fields is said in the daemon's own words, its reason named")
    void aRefusalWithoutItsFieldsIsSaidAsIs() {
        daemon.on(
                Operation.RESOLVE_THREAD,
                (received, answering) -> answering.error("TooLarge", 409, Map.of()));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.resolveThread("porelo", "core", "app", THREAD, false))
                    .as("a refusal without its limit")
                    .isInstanceOf(GateException.class)
                    .hasMessage("ResolveThread was refused: TooLarge");
        }
    }

    private static Map<String, Object> review(Map<String, Object> file) {
        return Map.of("diff", "", "log", "", "asked", "", "base", BASE, "files", List.of(file));
    }

    private static Map<String, Object> file(String path, int lines) {
        return Map.of(
                "path",
                path,
                "status",
                "M",
                "added",
                lines,
                "removed",
                lines,
                "rank",
                "ORDINARY",
                "reason",
                "");
    }
}

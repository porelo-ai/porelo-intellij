package org.fuin.porelo.intellij.gate;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.contracts.daemon.gate.Operation;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.standin.HttpStandIn;
import org.fuin.porelo.contracts.http.standin.Received;
import org.fuin.porelo.intellij.DaemonDocuments;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Speaks the gate's calls with a stand-in daemon on a real unix socket, whose answers carry the
 * fields the daemon's interface definition gives them.
 */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason =
                "its stand-in daemon, porelo-contracts-http-stand-in's HttpStandIn, makes its socket owner-only with POSIX permissions, which Windows has not")
class GateTest {

    private static final String COMMIT = "9119cf0a6a99d1e2b3c4d5e6f708192a3b4c5d6e";

    private static final String BASE = "5a1e0c2b7d9f3e4a6b8c0d1e2f3a4b5c6d7e8f90";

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
            "Projects are read with their repositories, the project's own first, and what waits in each")
    void readsProjects() {
        daemon.on(
                org.fuin.porelo.contracts.daemon.taskcontrol.Operation.PROJECTS,
                (received, answering) ->
                        answering.document(
                                DaemonDocuments.projects(
                                        Map.of(
                                                "projects",
                                                List.of(
                                                        Map.of(
                                                                "name",
                                                                "porelo",
                                                                "securityClass",
                                                                "guarded",
                                                                "file",
                                                                "/home/a/porelo/project.yml",
                                                                "mirror",
                                                                "",
                                                                "pending",
                                                                2,
                                                                "tasks",
                                                                1,
                                                                "running",
                                                                1,
                                                                "prepared",
                                                                true,
                                                                "preparedState",
                                                                "READY",
                                                                "repositories",
                                                                List.of(
                                                                        Map.of(
                                                                                "name",
                                                                                "porelo",
                                                                                "own",
                                                                                true,
                                                                                "upstream",
                                                                                "git@github.com:a/p.git",
                                                                                "mirror",
                                                                                "/m/p",
                                                                                "pending",
                                                                                0),
                                                                        Map.of(
                                                                                "name",
                                                                                "core",
                                                                                "own",
                                                                                false,
                                                                                "upstream",
                                                                                "git@github.com:a/c.git",
                                                                                "mirror",
                                                                                "/m/c",
                                                                                "pending",
                                                                                2))))))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.projects())
                    .as("the projects")
                    .containsExactly(
                            new Project(
                                    "porelo",
                                    List.of(
                                            new Project.Repository("porelo", true, 0),
                                            new Project.Repository("core", false, 2)),
                                    2));
        }
    }

    @Test
    @DisplayName(
            "Watching the projects hands over every answer of the daemon's stream, in its order, until the stream ends")
    void watchesTheProjects() {
        daemon.on(
                org.fuin.porelo.contracts.daemon.projects.Operation.WATCH_PROJECTS,
                (received, answering) -> {
                    assertThat("text/event-stream".equals(received.header("Accept")))
                            .as("whether the stream was asked for")
                            .isTrue();
                    answering.more(
                            DaemonDocuments.projects(
                                    Map.of("projects", List.of(project("one", 0)))));
                    answering.more(
                            DaemonDocuments.projects(
                                    Map.of("projects", List.of(project("one", 1)))));
                    answering.last(
                            DaemonDocuments.projects(
                                    Map.of("projects", List.of(project("one", 2)))));
                });
        final List<Integer> seen = new java.util.ArrayList<>();

        try (Gate gate = new Gate(daemon.socket())) {
            gate.watch(
                    projects -> seen.add(projects.getFirst().repositories().getFirst().pending()));
        }

        assertThat(seen).as("how much waited, answer by answer").containsExactly(0, 1, 2);
    }

    @Test
    @DisplayName("A stream of projects that the daemon cuts off is a failure, never an end")
    void aCutStreamIsAFailure() {
        daemon.on(
                org.fuin.porelo.contracts.daemon.projects.Operation.WATCH_PROJECTS,
                (received, answering) -> {
                    answering.more(
                            DaemonDocuments.projects(
                                    Map.of("projects", List.of(project("one", 0)))));
                    answering.breakOff();
                });

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.watch(projects -> {}))
                    .as("a stream cut off")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("WatchProjects");
        }
    }

    private static Map<String, Object> project(String name, int pending) {
        return Map.of(
                "name",
                name,
                "pending",
                pending,
                "repositories",
                List.of(
                        Map.of(
                                "name",
                                name,
                                "own",
                                true,
                                "upstream",
                                "git@example.org:" + name + ".git",
                                "pending",
                                pending)));
    }

    @Test
    @DisplayName(
            "What waits at a repository's gate is asked of that repository, and listed newest first")
    void readsWhatWaitsNewestFirst() {
        daemon.on(
                Operation.PENDING,
                (received, answering) -> {
                    asked.set(received.document());
                    answering.document(
                            DaemonDocuments.pending(
                                    Map.of(
                                            "mirror",
                                            "/m/c",
                                            "mode",
                                            "gatekeeping",
                                            "seededFrom",
                                            "",
                                            "pending",
                                            List.of(
                                                    push("older", "2026-10-07T16:00:00Z"),
                                                    push("newer", "2026-10-07T17:00:00Z")))));
                });

        try (Gate gate = new Gate(daemon.socket())) {
            final Gate.Pending pending = gate.pending("porelo", "core");

            assertThat(pending.pushes())
                    .extracting(PendingPush::name)
                    .as("the pushes, newest first")
                    .containsExactly("newer", "older");
            assertThat(pending.mirror()).as("the gate's mirror").isEqualTo("/m/c");
        }
        assertThat(asked.get())
                .as("what the daemon was asked")
                .isEqualTo(Map.of("project", "porelo", "repository", "core"));
    }

    @Test
    @DisplayName("A review keeps the daemon's order, and a dangerous file is far-reaching")
    void readsAReview() {
        daemon.on(
                Operation.REVIEW,
                (received, answering) ->
                        answering.document(
                                Map.of(
                                        "diff",
                                        "diff --git",
                                        "log",
                                        "abc x",
                                        "asked",
                                        "Fix the build",
                                        "base",
                                        BASE,
                                        "baseBranch",
                                        "dev",
                                        "files",
                                        List.of(
                                                Map.of(
                                                        "path",
                                                        ".github/workflows/build.yml",
                                                        "status",
                                                        "M",
                                                        "added",
                                                        3,
                                                        "removed",
                                                        1,
                                                        "rank",
                                                        "DANGEROUS",
                                                        "reason",
                                                        "a CI definition"),
                                                Map.of(
                                                        "path",
                                                        "src/A.java",
                                                        "status",
                                                        "A",
                                                        "added",
                                                        10,
                                                        "removed",
                                                        0,
                                                        "rank",
                                                        "ORDINARY",
                                                        "reason",
                                                        "")))));

        try (Gate gate = new Gate(daemon.socket())) {
            final Review review = gate.review("porelo", "core", "app", COMMIT);

            assertThat(review.files())
                    .extracting(Review.File::path)
                    .as("the files in the daemon's order")
                    .containsExactly(".github/workflows/build.yml", "src/A.java");
            assertThat(review.files())
                    .extracting(Review.File::farReaching)
                    .as("which reach far")
                    .containsExactly(true, false);
            assertThat(review.asked()).as("what the task was asked").isEqualTo("Fix the build");
            assertThat(review.base()).as("the commit it was read against").isEqualTo(BASE);
            assertThat(review.baseBranch()).as("the branch of that commit").isEqualTo("dev");
        }
    }

    @Test
    @DisplayName(
            "A review of a task that is gone has no 'asked', which is not the same as an empty one")
    void aReviewOfAGoneTaskAskedNothingKnown() {
        daemon.on(
                Operation.REVIEW,
                (received, answering) ->
                        answering.document(
                                Map.of("diff", "", "log", "", "base", BASE, "files", List.of())));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.review("porelo", "core", "app", COMMIT).asked())
                    .as("what a gone task was asked")
                    .isNull();
        }
    }

    @Test
    @DisplayName("Approve passes the branch and the full commit that was shown")
    void approvesTheCommitThatWasShown() {
        // A real daemon answers 'forwarded' with the push's name, measured against
        // 0.4.2~snapshot.268.
        daemon.on(
                Operation.APPROVE,
                (received, answering) -> {
                    asked.set(received.document());
                    answering.document(Map.of("forwarded", "app", "branch", "main"));
                });

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.approve("porelo", "core", "app", "main", COMMIT))
                    .as("what was forwarded, with its end kept")
                    .isEqualTo(new Approved("app", "main", null, null, List.of(), List.of()));
        }
        assertThat(asked.get())
                .as("what the daemon was asked")
                .isEqualTo(
                        Map.of(
                                "project",
                                "porelo",
                                "repository",
                                "core",
                                "name",
                                "app",
                                "branch",
                                "main",
                                "commit",
                                COMMIT));
    }

    @Test
    @DisplayName(
            "An Approve or Reject whose connection breaks off before an answer is a failure, and is never sent again")
    void aDecisionBrokenOffIsNotSentAgain() {
        daemon.on(Operation.APPROVE, (received, answering) -> answering.breakOff());
        daemon.on(Operation.REJECT, (received, answering) -> answering.breakOff());

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.approve("porelo", "core", "app", "main", COMMIT))
                    .as("an approval broken off")
                    .isInstanceOf(GateException.class)
                    .hasMessageStartingWith("Approve failed: ");
        }
        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.reject("porelo", "core", "app", COMMIT, "No"))
                    .as("a rejection broken off")
                    .isInstanceOf(GateException.class)
                    .hasMessageStartingWith("Reject failed: ");
        }
        assertThat(daemon.received())
                .extracting(Received::target)
                .as("the calls the daemon got")
                .containsExactly("/Gate/Approve", "/Gate/Reject");
    }

    @Test
    @DisplayName(
            "An Approve or Reject answered with success and then broken off or not readable says that it was done")
    void aDecisionDoneIsSaidThoughItsAnswerIsNotReadable() {
        final byte[] whole = "{\"forwarded\":\"app\",\"branch\":\"main\"}".getBytes(UTF_8);
        daemon.on(
                Operation.APPROVE,
                (received, answering) -> answering.breakOffInAnswer(200, List.of(), whole, 5));
        daemon.on(
                Operation.REJECT,
                (received, answering) -> answering.document(Map.of("rejected", "app")));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.approve("porelo", "core", "app", "main", COMMIT))
                    .as("an approval whose answer broke off")
                    .isInstanceOf(GateException.class)
                    .hasMessageStartingWith("The push went, but: ");
        }
        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.reject("porelo", "core", "app", COMMIT, "No"))
                    .as("a rejection answered without 'told'")
                    .isInstanceOf(GateException.class)
                    .hasMessageStartingWith("Dropped app, but: ");
        }
    }

    @Test
    @DisplayName(
            "An Approve answered with success whose rest never comes says that the push went once its time is over")
    void anApprovalThatStallsAfterItsSuccessIsSaidAsDone() {
        daemon.on(
                Operation.APPROVE,
                (received, answering) -> {
                    answering.raw(
                            200,
                            List.of(new HttpClient.Header("Content-Length", "500")),
                            "{".getBytes(UTF_8));
                    answering.nothing();
                });

        try (Gate gate = new Gate(daemon.socket(), Duration.ofSeconds(30), Duration.ofSeconds(1))) {
            assertThatThrownBy(() -> gate.approve("porelo", "core", "app", "main", COMMIT))
                    .as("an approval whose answer stalls")
                    .isInstanceOf(GateException.class)
                    .hasMessage("The push went, but: Approve did not answer within 1 s");
        }
    }

    @Test
    @DisplayName("An Approve answered with an error nobody can read never says that the push went")
    void anUnreadableErrorIsNoSuccess() {
        daemon.on(
                Operation.APPROVE,
                (received, answering) -> answering.raw(500, List.of(), "not JSON".getBytes(UTF_8)));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.approve("porelo", "core", "app", "main", COMMIT))
                    .as("an approval answered with an unreadable error")
                    .isInstanceOf(GateException.class)
                    .hasMessageStartingWith("Approve failed: ");
        }
    }

    @ParameterizedTest(name = "endUnkept \"{0}\"")
    @ValueSource(strings = {"", "  ", "\n"})
    @DisplayName(
            "An Approve or Reject whose endUnkept is blank fails loud, never a warning with no sentence")
    void refusesABlankEndUnkept(String blank) {
        daemon.on(
                Operation.APPROVE,
                (received, answering) ->
                        answering.document(
                                Map.of("forwarded", "app", "branch", "main", "endUnkept", blank)));
        daemon.on(
                Operation.REJECT,
                (received, answering) ->
                        answering.document(
                                Map.of("rejected", "app", "told", true, "endUnkept", blank)));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.approve("porelo", "core", "app", "main", COMMIT))
                    .as("an approve with a blank endUnkept, which says the push went")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("The push went, but")
                    .hasMessageContaining("blank 'endUnkept'");
            assertThatThrownBy(() -> gate.reject("porelo", "core", "app", COMMIT, "No"))
                    .as("a reject with a blank endUnkept, which says the push was dropped")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("Dropped app, but")
                    .hasMessageContaining("blank 'endUnkept'");
        }
    }

    @ParameterizedTest(name = "{0} \"{1}\"")
    @CsvSource(
            value = {"forwarded|' '", "branch|''"},
            delimiter = '|')
    @DisplayName(
            "An Approve whose forwarded or branch is blank fails loud and says the push went, never an empty notice")
    void refusesABlankForwardedOrBranch(String field, String blank) {
        final Map<String, Object> answer = new HashMap<>();
        answer.put("forwarded", "app");
        answer.put("branch", "main");
        answer.put(field, blank);
        daemon.on(Operation.APPROVE, (received, answering) -> answering.document(answer));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.approve("porelo", "core", "app", "main", COMMIT))
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("The push went, but")
                    .hasMessageContaining("blank '" + field + "'");
        }
    }

    @Test
    @DisplayName(
            "An Approve of work that went to its sources alone hands over what each got and the files no repository got")
    void approveHandsOverWhatTheSourcesGot() {
        daemon.on(
                Operation.APPROVE,
                (received, answering) ->
                        answering.document(
                                Map.of(
                                        "forwarded",
                                        "",
                                        "branch",
                                        "",
                                        "sources",
                                        List.of(
                                                source("api", "pushed", COMMIT),
                                                source("web", "unchanged", "")),
                                        "outsideSources",
                                        List.of("README.md"))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.approve("porelo", "core", "app", "porelo/app", COMMIT))
                    .isEqualTo(
                            new Approved(
                                    null,
                                    null,
                                    null,
                                    null,
                                    List.of(
                                            new Approved.Source(
                                                    "api",
                                                    "https://forge.example/api.git",
                                                    "porelo/app",
                                                    true,
                                                    ""),
                                            new Approved.Source(
                                                    "web",
                                                    "https://forge.example/web.git",
                                                    "porelo/app",
                                                    false,
                                                    "nothing <b>new</b>")),
                                    List.of("README.md")));
        }
    }

    @Test
    @DisplayName(
            "An Approve that names neither a branch nor what its sources got, or a source that did not get the work, fails loud and says the push went")
    void refusesAnApproveThatNamesNoPlace() {
        final List<Map<String, Object>> answers =
                List.of(
                        Map.of("forwarded", "", "branch", ""),
                        Map.of(
                                "forwarded",
                                "",
                                "branch",
                                "",
                                "sources",
                                List.of(source("api", "refused", ""))));
        for (final Map<String, Object> answer : answers) {
            daemon.on(Operation.APPROVE, (received, answering) -> answering.document(answer));

            try (Gate gate = new Gate(daemon.socket())) {
                assertThatThrownBy(() -> gate.approve("porelo", "core", "app", "main", COMMIT))
                        .as("an approve answered with " + answer)
                        .isInstanceOf(GateException.class)
                        .hasMessageContaining("The push went, but");
            }
        }
    }

    private static Map<String, Object> source(String directory, String state, String commit) {
        return Map.of(
                "directory",
                directory,
                "address",
                "https://forge.example/" + directory + ".git",
                "branch",
                "porelo/app",
                "state",
                state,
                "commit",
                commit,
                "at",
                commit.isEmpty() ? "" : "2026-10-07T16:00:00Z",
                "detail",
                state.equals("unchanged") ? "nothing <b>new</b>" : "");
    }

    @Test
    @DisplayName("An Approve whose pullRequest is blank fails loud and says the push went")
    void refusesABlankPullRequest() {
        daemon.on(
                Operation.APPROVE,
                (received, answering) ->
                        answering.document(
                                Map.of("forwarded", "app", "branch", "main", "pullRequest", " ")));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.approve("porelo", "core", "app", "main", COMMIT))
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("The push went, but")
                    .hasMessageContaining("blank 'pullRequest'");
        }
    }

    @Test
    @DisplayName(
            "Approve hands over the pull request the gate opened or reused on the host's forge")
    void approveHandsOverThePullRequest() {
        daemon.on(
                Operation.APPROVE,
                (received, answering) ->
                        answering.document(
                                Map.of(
                                        "forwarded",
                                        "app",
                                        "branch",
                                        "porelo/app",
                                        "pullRequest",
                                        "https://forge.example/porelo/core/pulls/7")));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.approve("porelo", "core", "app", "porelo/app", COMMIT))
                    .isEqualTo(
                            new Approved(
                                    "app",
                                    "porelo/app",
                                    null,
                                    "https://forge.example/porelo/core/pulls/7",
                                    List.of(),
                                    List.of()));
        }
    }

    @Test
    @DisplayName(
            "A push that moved after it was shown is refused as MovedSinceReview, naming both commits")
    void aPushThatMovedIsRefused() {
        daemon.on(
                Operation.APPROVE,
                (received, answering) -> {
                    answering.error(
                            "MovedSinceReview",
                            409,
                            Map.of(
                                    "name",
                                    "app",
                                    "reviewed",
                                    COMMIT,
                                    "now",
                                    "0123456789abcdef0123456789abcdef01234567"));
                });

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.approve("porelo", "core", "app", "main", COMMIT))
                    .as("approving a push that moved")
                    .isInstanceOfSatisfying(
                            MovedSinceReviewException.class,
                            moved ->
                                    assertThat(moved.now())
                                            .as("what it holds now")
                                            .isEqualTo("0123456789abcdef0123456789abcdef01234567"));
        }
    }

    @Test
    @DisplayName(
            "A branch that holds earlier work is refused as BranchExists, said in words with the next name")
    void aTakenBranchIsRefusedInWords() {
        daemon.on(
                Operation.APPROVE,
                (received, answering) -> {
                    answering.error(
                            "BranchExists", 409, Map.of("branch", "porelo/app", "at", "4d2e9a1"));
                });

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.approve("porelo", "core", "app", "porelo/app", COMMIT))
                    .as("approving onto a taken branch")
                    .isInstanceOfSatisfying(
                            BranchExistsException.class,
                            taken -> {
                                assertThat(taken.getMessage())
                                        .as("what the person reads")
                                        .isEqualTo(
                                                "porelo/app already holds 4d2e9a1, from earlier work. Nothing was forwarded.");
                                assertThat(taken.next())
                                        .as("the name offered instead")
                                        .isEqualTo("porelo/app-2");
                            });
        }
    }

    @Test
    @DisplayName(
            "A BranchExists without its fields is still said in the daemon's words, never as a missing field")
    void aTakenBranchWithoutItsFieldsIsSaidAsIs() {
        daemon.on(
                Operation.APPROVE,
                (received, answering) -> {
                    answering.error("BranchExists", 409, Map.of("branch", "porelo/app"));
                });

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.approve("porelo", "core", "app", "porelo/app", COMMIT))
                    .as("a refusal with a field missing")
                    .isExactlyInstanceOf(GateException.class)
                    .hasMessage("Approve was refused: BranchExists {branch=porelo/app}");
        }
    }

    @Test
    @DisplayName(
            "The name offered after a numbered branch is the next number, never the same one again")
    void theNameOfferedCountsOn() {
        assertThat(
                        new BranchExistsException(
                                        "porelo/app-2", "a", new IllegalStateException("refused"))
                                .next())
                .as("after -2")
                .isEqualTo("porelo/app-3");
        assertThat(
                        new BranchExistsException(
                                        "porelo/app-9", "a", new IllegalStateException("refused"))
                                .next())
                .as("after -9")
                .isEqualTo("porelo/app-10");
        assertThat(
                        new BranchExistsException("fix-", "a", new IllegalStateException("refused"))
                                .next())
                .as("a dash with no number")
                .isEqualTo("fix--2");
    }

    @Test
    @DisplayName("Reject passes the reason, and says whether the task was told")
    void rejectsWithAReason() {
        daemon.on(
                Operation.REJECT,
                (received, answering) -> {
                    asked.set(received.document());
                    answering.document(Map.of("rejected", "app", "told", false));
                });

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.reject("porelo", "core", "app", COMMIT, "Tests are missing"))
                    .as("whether the task was told, with its end kept")
                    .isEqualTo(new Rejected(false, null));
        }
        assertThat(asked.get())
                .as("what the daemon was asked")
                .containsEntry("reviewed", COMMIT)
                .containsEntry("reason", "Tests are missing");
    }

    @Test
    @DisplayName(
            "A reject of a push that moved after it was shown is refused as NewerPushWaits, naming both commits")
    void aRejectOfAMovedPushIsRefused() {
        daemon.on(
                Operation.REJECT,
                (received, answering) -> {
                    answering.error(
                            "NewerPushWaits",
                            409,
                            Map.of(
                                    "name",
                                    "app",
                                    "reviewed",
                                    COMMIT,
                                    "now",
                                    "0123456789abcdef0123456789abcdef01234567"));
                });

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.reject("porelo", "core", "app", COMMIT, "No"))
                    .as("rejecting a push that moved")
                    .isInstanceOfSatisfying(
                            NewerPushWaitsException.class,
                            moved -> {
                                assertThat(moved.reviewed()).as("what was shown").isEqualTo(COMMIT);
                                assertThat(moved.now())
                                        .as("what waits now")
                                        .isEqualTo("0123456789abcdef0123456789abcdef01234567");
                                assertThat(moved.getMessage())
                                        .as("what the person reads")
                                        .isEqualTo(
                                                "app moved from "
                                                        + COMMIT
                                                        + " to 0123456789abcdef0123456789abcdef01234567"
                                                        + " after it was shown; nothing was discarded");
                            });
        }
    }

    @Test
    @DisplayName(
            "A NewerPushWaits with nothing waiting any more says so, never a commit that is not there")
    void aRejectWhenNothingWaitsIsRefused() {
        daemon.on(
                Operation.REJECT,
                (received, answering) -> {
                    answering.error(
                            "NewerPushWaits", 409, Map.of("name", "app", "reviewed", COMMIT));
                });

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.reject("porelo", "core", "app", COMMIT, "No"))
                    .as("rejecting a push that no longer waits")
                    .isInstanceOfSatisfying(
                            NewerPushWaitsException.class,
                            moved -> {
                                assertThat(moved.now()).as("what waits now").isNull();
                                assertThat(moved.getMessage())
                                        .as("what the person reads")
                                        .isEqualTo(
                                                "app no longer waits as "
                                                        + COMMIT
                                                        + ", and nothing waits under that name now;"
                                                        + " nothing was discarded");
                            });
        }
    }

    @Test
    @DisplayName(
            "An Approve or Reject whose push's end could not be kept hands over the daemon's sentence")
    void handsOverAnEndNotKept() {
        daemon.on(
                Operation.APPROVE,
                (received, answering) ->
                        answering.document(
                                Map.of(
                                        "forwarded",
                                        "app",
                                        "branch",
                                        "main",
                                        "endUnkept",
                                        "Approved, but its task's end could not be kept.")));
        daemon.on(
                Operation.REJECT,
                (received, answering) ->
                        answering.document(
                                Map.of(
                                        "rejected",
                                        "app",
                                        "told",
                                        true,
                                        "endUnkept",
                                        "Rejected, but its task's end could not be kept.")));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.approve("porelo", "core", "app", "main", COMMIT))
                    .as("an approve whose end could not be kept")
                    .isEqualTo(
                            new Approved(
                                    "app",
                                    "main",
                                    "Approved, but its task's end could not be kept.",
                                    null,
                                    List.of(),
                                    List.of()));
            assertThat(gate.reject("porelo", "core", "app", COMMIT, "No"))
                    .as("a reject whose end could not be kept")
                    .isEqualTo(
                            new Rejected(true, "Rejected, but its task's end could not be kept."));
        }
    }

    @Test
    @DisplayName("An endUnkept that is no text is refused, never read as kept")
    void refusesAnEndUnkeptThatIsNoText() {
        daemon.on(
                Operation.APPROVE,
                (received, answering) ->
                        answering.document(
                                Map.of("forwarded", "app", "branch", "main", "endUnkept", true)));
        daemon.on(
                Operation.REJECT,
                (received, answering) ->
                        answering.document(
                                Map.of(
                                        "rejected",
                                        "app",
                                        "told",
                                        true,
                                        "endUnkept",
                                        List.of("x"))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.approve("porelo", "core", "app", "main", COMMIT))
                    .as("an approve answering endUnkept with a flag")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("endUnkept");
            assertThatThrownBy(() -> gate.reject("porelo", "core", "app", COMMIT, "No"))
                    .as("a reject answering endUnkept with a list")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("endUnkept");
        }
    }

    @Test
    @DisplayName("Any other refusal names the daemon's error")
    void anotherRefusalNamesTheError() {
        daemon.on(
                Operation.PENDING,
                (received, answering) -> {
                    answering.error("NoSuchProject", 409, Map.of("project", "gone"));
                });

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.pending("gone", "gone"))
                    .as("a refused call")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("Pending was refused: NoSuchProject");
        }
    }

    @Test
    @DisplayName("An answer without a field the plugin reads is refused, never read as empty")
    void anAnswerWithoutAFieldIsRefused() {
        daemon.on(
                Operation.PENDING,
                (received, answering) ->
                        answering.document(DaemonDocuments.pending(Map.of("mirror", "/m/c"))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.pending("porelo", "core"))
                    .as("an answer without 'pending'")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("place=pending, kind=MISSING");
        }
    }

    @Test
    @DisplayName("A socket nothing answers at is named")
    void aSocketNothingAnswersAtIsNamed() {
        final Path nowhere = dir.resolve("nowhere.sock");

        assertThatThrownBy(() -> new Gate(nowhere))
                .as("connecting to nothing")
                .isInstanceOf(GateException.class)
                .hasMessageStartingWith("Nothing answers at " + nowhere)
                .satisfies(
                        ex ->
                                assertThat(ex.getMessage().split("Nothing answers at", -1))
                                        .as("how often it says so, around it")
                                        .hasSize(2));
    }

    @Test
    @DisplayName(
            "A daemon that takes the call and never answers is left within the read's deadline, so it holds up no other machine and no closing project")
    void aDaemonThatNeverAnswersIsLeft() throws InterruptedException {
        final java.util.concurrent.CountDownLatch released =
                new java.util.concurrent.CountDownLatch(1);
        daemon.on(
                org.fuin.porelo.contracts.daemon.taskcontrol.Operation.PROJECTS,
                (received, answering) -> {
                    try {
                        released.await();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                });
        try (Gate gate = new Gate(daemon.socket(), java.time.Duration.ofSeconds(2))) {
            org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                    java.time.Duration.ofSeconds(20),
                    () ->
                            assertThatThrownBy(gate::projects)
                                    .as("a call that is never answered")
                                    .isInstanceOf(GateException.class)
                                    .hasMessageContaining("did not answer within 2 s"));
        } finally {
            released.countDown();
        }
    }

    @Test
    @DisplayName(
            "A repository without 'own', or with a count no int holds, is refused, never read as not the project's or as nothing waiting")
    void aRepositoryReadWrongIsRefused() {
        final AtomicReference<Map<String, Object>> answer =
                new AtomicReference<>(
                        Map.of(
                                "projects",
                                List.of(
                                        Map.of(
                                                "name",
                                                "porelo",
                                                "pending",
                                                1,
                                                "repositories",
                                                List.of(
                                                        Map.of(
                                                                "name",
                                                                "core",
                                                                "upstream",
                                                                "u",
                                                                "pending",
                                                                1))))));
        daemon.on(
                org.fuin.porelo.contracts.daemon.taskcontrol.Operation.PROJECTS,
                (received, answering) ->
                        answering.document(DaemonDocuments.projects(answer.get())));
        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(gate::projects)
                    .as("a repository without 'own'")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("repositories[0].own, kind=MISSING");
        }
        answer.set(
                Map.of(
                        "projects",
                        List.of(
                                Map.of(
                                        "name",
                                        "porelo",
                                        "pending",
                                        1,
                                        "repositories",
                                        List.of(
                                                Map.of(
                                                        "name",
                                                        "core",
                                                        "own",
                                                        true,
                                                        "upstream",
                                                        "u",
                                                        "pending",
                                                        4_294_967_296L))))));
        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(gate::projects)
                    .as("a count of 2^32, which an int would read as 0")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("'pending'");
        }
    }

    @Test
    @DisplayName(
            "The name offered for a taken branch counts on past what a long holds, so approving never crashes on it")
    void theNameOfferedCountsOnPastALong() {
        assertThat(
                        new BranchExistsException(
                                        "b-99999999999999999999",
                                        "a",
                                        new IllegalStateException("refused"))
                                .next())
                .as("the name offered after a long number")
                .isEqualTo("b-100000000000000000000");
    }

    @Test
    @DisplayName(
            "A waiting push carries the protection its task lacked, and counts as weaker where the daemon says nothing")
    void aPushCarriesItsTasksProtection() {
        final Map<String, Object> said = new java.util.HashMap<>(push("a", "2026-11-25T11:30:00Z"));
        said.putAll(
                Map.of(
                        "runtime",
                        "microsandbox",
                        "lacks",
                        List.of("credentials_outside"),
                        "weaker",
                        true));
        daemon.on(
                Operation.PENDING,
                (received, answering) ->
                        answering.document(
                                DaemonDocuments.pending(
                                        Map.of(
                                                "mirror",
                                                "/m",
                                                "mode",
                                                "gatekeeping",
                                                "seededFrom",
                                                "",
                                                "pending",
                                                List.of(
                                                        said,
                                                        push("b", "2026-11-25T11:20:00Z"))))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.pending("p", "r").pushes())
                    .extracting(PendingPush::protection)
                    .containsExactly(
                            new Protection("microsandbox", List.of("credentials_outside"), true),
                            Protection.UNKNOWN);
        }
    }

    private static Map<String, Object> push(String name, String at) {
        return Map.of(
                "name",
                name,
                "commit",
                COMMIT,
                "subject",
                "Fix it",
                "waiting",
                "4 minutes",
                "at",
                at,
                "fetch",
                "git fetch ssh://a@m/m/c refs/porelo/incoming/"
                        + name
                        + ":refs/remotes/porelo/"
                        + name);
    }

    @Test
    @DisplayName("The factors are read from the daemon's limits line, not from its numbers")
    void readsTheFactorsFromTheLimitsLine() {
        daemon.on(
                org.fuin.porelo.contracts.daemon.machine.Operation.LIMITS,
                (received, answering) ->
                        answering.document(
                                DaemonDocuments.limits(
                                        Map.of(
                                                "line",
                                                "services=2.0,machines=1.5,polling=3.0,retries=0.5",
                                                "services",
                                                9.0,
                                                "machines",
                                                9.0,
                                                "polling",
                                                9.0,
                                                "retries",
                                                9.0))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.limits())
                    .as("the factors the daemon answered")
                    .isEqualTo(
                            LimitFactors.parse(
                                    "services=2.0,machines=1.5,polling=3.0,retries=0.5"));
        }
    }

    @Test
    @DisplayName("After the factors are read, an answer is waited on by the services factor")
    void waitsOnLaterAnswersByTheServicesFactor() {
        daemon.on(
                org.fuin.porelo.contracts.daemon.machine.Operation.LIMITS,
                (received, answering) ->
                        answering.document(
                                DaemonDocuments.limits(
                                        Map.of(
                                                "line",
                                                "services=0.1,machines=1.0,polling=1.0,retries=1.0",
                                                "services",
                                                0.1,
                                                "machines",
                                                1.0,
                                                "polling",
                                                1.0,
                                                "retries",
                                                1.0))));
        daemon.on(
                org.fuin.porelo.contracts.daemon.taskcontrol.Operation.PROJECTS,
                (received, answering) -> answering.nothing());

        try (Gate gate = new Gate(daemon.socket())) {
            gate.limits();
            final long started = System.nanoTime();
            assertThatThrownBy(gate::projects)
                    .as("a daemon that does not answer")
                    .isInstanceOf(GateException.class)
                    .hasMessage("Projects did not answer within 3 s");
            assertThat(Duration.ofNanos(System.nanoTime() - started))
                    .as("how long it was waited on")
                    .isLessThan(Duration.ofSeconds(10));
        }
    }

    @Test
    @DisplayName(
            "A read and an approval wait past the client's own 30 s when the services factor allows it")
    void waitsPastThirtySecondsUnderALargerServicesFactor() throws Exception {
        final Duration late = Duration.ofSeconds(31);
        daemon.on(
                org.fuin.porelo.contracts.daemon.taskcontrol.Operation.PROJECTS,
                (received, answering) -> {
                    pause(late);
                    answering.document(DaemonDocuments.projects(Map.of("projects", List.of())));
                });
        daemon.on(
                Operation.APPROVE,
                (received, answering) -> {
                    pause(late);
                    answering.document(Map.of("forwarded", COMMIT, "branch", "main"));
                });

        try (Gate reading = new Gate(daemon.socket(), LimitFactors.parse("services=2.0"));
                Gate approving = new Gate(daemon.socket(), LimitFactors.parse("services=2.0"))) {
            final java.util.concurrent.CompletableFuture<Approved> approved =
                    java.util.concurrent.CompletableFuture.supplyAsync(
                            () -> approving.approve("porelo", "core", "app", "main", COMMIT));
            assertThat(reading.projects()).as("projects answered after 31 s").isEmpty();
            assertThat(approved.get())
                    .as("an approval answered after 31 s")
                    .isEqualTo(new Approved(COMMIT, "main", null, null, List.of(), List.of()));
        }
    }

    @Test
    @DisplayName(
            "A connection opened with a machine's last factors waits on its first answer by them")
    void waitsOnTheFirstAnswerByTheFactorsGiven() {
        daemon.on(
                org.fuin.porelo.contracts.daemon.taskcontrol.Operation.PROJECTS,
                (received, answering) -> answering.nothing());

        try (Gate gate = new Gate(daemon.socket(), LimitFactors.parse("services=0.1"))) {
            assertThatThrownBy(gate::projects)
                    .as("a daemon that does not answer")
                    .isInstanceOf(GateException.class)
                    .hasMessage("Projects did not answer within 3 s");
        }
    }

    @Test
    @DisplayName(
            "An approval or rejection the client's own deadline ends is said in the gate's words, as a read the gate's deadline ends")
    void theClientsDeadlineIsSaidInTheGatesWords() {
        daemon.on(Operation.APPROVE, (received, answering) -> answering.nothing());
        daemon.on(Operation.REJECT, (received, answering) -> answering.nothing());

        // An approval and a rejection wait only on the client's deadline, here 3 s.
        try (Gate gate = new Gate(daemon.socket(), Duration.ofSeconds(30), Duration.ofSeconds(3))) {
            assertThatThrownBy(() -> gate.approve("porelo", "core", "app", "main", COMMIT))
                    .as("an approval the daemon never answers")
                    .isInstanceOf(GateException.class)
                    .hasMessage("Approve did not answer within 3 s");
        }
        try (Gate gate = new Gate(daemon.socket(), Duration.ofSeconds(30), Duration.ofSeconds(3))) {
            assertThatThrownBy(() -> gate.reject("porelo", "core", "app", COMMIT, "why"))
                    .as("a rejection the daemon never answers")
                    .isInstanceOf(GateException.class)
                    .hasMessage("Reject did not answer within 3 s");
        }
    }

    @Test
    @DisplayName("A limits line that breaks the grammar is refused, never read as all four at 1.0")
    void refusesABrokenLimitsLine() {
        daemon.on(
                org.fuin.porelo.contracts.daemon.machine.Operation.LIMITS,
                (received, answering) ->
                        answering.document(
                                DaemonDocuments.limits(
                                        Map.of(
                                                "line",
                                                "services=0",
                                                "services",
                                                0.0,
                                                "machines",
                                                1.0,
                                                "polling",
                                                1.0,
                                                "retries",
                                                1.0))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(gate::limits)
                    .as("a factor of 0")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("limits line 'services=0' is refused");
        }
    }

    @Test
    @DisplayName("A daemon that answers no limits line is refused")
    void refusesAnAnswerWithoutTheLine() {
        daemon.on(
                org.fuin.porelo.contracts.daemon.machine.Operation.LIMITS,
                (received, answering) ->
                        answering.document(DaemonDocuments.limits(Map.of("services", 1.0))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(gate::limits)
                    .as("an answer without the line")
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("place=line, kind=MISSING");
        }
    }

    @Test
    @DisplayName(
            "A limits line that leaves a factor out is refused: porelod writes all four, and one left out would be read as 1.0")
    void refusesALimitsLineWithoutAllFour() {
        final AtomicReference<String> answer = new AtomicReference<>("");
        daemon.on(
                org.fuin.porelo.contracts.daemon.machine.Operation.LIMITS,
                (received, answering) ->
                        answering.document(DaemonDocuments.limits(Map.of("line", answer.get()))));
        for (final String line :
                List.of("", "services=2.0", "services=1.0,machines=1.0,polling=1.0")) {
            answer.set(line);
            try (Gate gate = new Gate(daemon.socket())) {
                assertThatThrownBy(gate::limits)
                        .as("the line '" + line + "'")
                        .isInstanceOf(GateException.class)
                        .hasMessageContaining("does not name all four");
            }
        }
    }

    private static Map<String, Object> file(String path) {
        return Map.of(
                "path",
                path,
                "status",
                "M",
                "added",
                1,
                "removed",
                0,
                "rank",
                "ORDINARY",
                "reason",
                "");
    }

    private static void pause(Duration time) {
        try {
            Thread.sleep(time);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private static Map<String, Object> pagedReview(int whole, int next) {
        return Map.of(
                "diff",
                "diff --git",
                "log",
                "abc x",
                "base",
                BASE,
                "files",
                List.of(file("a")),
                "paged",
                Map.of(
                        "files",
                        whole,
                        "commits",
                        0,
                        "logBytes",
                        5,
                        "diffBytes",
                        10,
                        "filesNext",
                        next,
                        "base",
                        BASE));
    }

    @Test
    @DisplayName(
            "A review whose files come in pages is read to its last file, each page asked for the commit listed")
    void readsEveryPageOfAReviewsFiles() {
        final List<Map<String, Object>> pages = new java.util.ArrayList<>();
        daemon.on(Operation.REVIEW, (received, answering) -> answering.document(pagedReview(3, 1)));
        daemon.on(
                Operation.REVIEW_PAGE,
                (received, answering) -> {
                    pages.add(received.document());
                    final int from = ((Number) received.document().get("from")).intValue();
                    answering.document(
                            from == 1
                                    ? Map.of("files", List.of(file("b")), "next", 2)
                                    : Map.of("files", List.of(file("c"))));
                });

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.review("porelo", "core", "app", COMMIT).files())
                    .extracting(Review.File::path)
                    .as("every file, in the review's order")
                    .containsExactly("a", "b", "c");
        }
        assertThat(pages)
                .as("the pages asked for")
                .hasSize(2)
                .allSatisfy(
                        page ->
                                assertThat(page)
                                        .as("a page's call")
                                        .containsEntry("commit", COMMIT)
                                        .containsEntry("against", BASE)
                                        .containsEntry("ignoreLineEndings", false)
                                        .containsEntry("part", "files")
                                        .containsEntry("name", "app"));
    }

    @Test
    @DisplayName("Pages that leave a file out are refused, never shown as the whole review")
    void refusesPagesThatLeaveAFileOut() {
        daemon.on(Operation.REVIEW, (received, answering) -> answering.document(pagedReview(3, 1)));
        daemon.on(
                Operation.REVIEW_PAGE,
                (received, answering) -> answering.document(Map.of("files", List.of(file("b")))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.review("porelo", "core", "app", COMMIT))
                    .as("two files of three")
                    .isInstanceOf(GateException.class)
                    .hasMessage("The daemon's review of app holds 2 files, but says it has 3");
        }
    }

    @Test
    @DisplayName("A page that brings no file is refused, so pages that never end are not asked for")
    void refusesAPageWithoutAFile() {
        final java.util.concurrent.atomic.AtomicInteger pages =
                new java.util.concurrent.atomic.AtomicInteger();
        daemon.on(Operation.REVIEW, (received, answering) -> answering.document(pagedReview(3, 1)));
        daemon.on(
                Operation.REVIEW_PAGE,
                (received, answering) ->
                        // After a hundred empty pages it ends, so a loop shows as a wrong answer.
                        answering.document(
                                pages.incrementAndGet() < 100
                                        ? Map.of("files", List.of(), "next", 1)
                                        : Map.of("files", List.of())));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.review("porelo", "core", "app", COMMIT))
                    .as("an empty page that asks for the same place again")
                    .isInstanceOf(GateException.class)
                    .hasMessage("The daemon's review of app sent a page of files without a file");
        }
        assertThat(pages).as("pages asked for").hasValue(1);
    }

    @Test
    @DisplayName(
            "A review that says it has more files than it sent, and no page for them, is refused")
    void refusesAReviewThatSaysItHasMoreFilesThanItSent() {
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
                                        BASE,
                                        "files",
                                        List.of(file("a")),
                                        "paged",
                                        Map.of(
                                                "files",
                                                2,
                                                "commits",
                                                0,
                                                "logBytes",
                                                0,
                                                "diffBytes",
                                                10,
                                                "diffNext",
                                                0,
                                                "base",
                                                BASE))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.review("porelo", "core", "app", COMMIT))
                    .as("one file of two, with no page for the other")
                    .isInstanceOf(GateException.class)
                    .hasMessage("The daemon's review of app holds 1 files, but says it has 2");
        }
    }

    @Test
    @DisplayName("A page that starts elsewhere than where the files read so far end is refused")
    void refusesAPageThatDoesNotFollowOn() {
        daemon.on(Operation.REVIEW, (received, answering) -> answering.document(pagedReview(3, 1)));
        daemon.on(
                Operation.REVIEW_PAGE,
                (received, answering) ->
                        answering.document(Map.of("files", List.of(file("b")), "next", 1)));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.review("porelo", "core", "app", COMMIT))
                    .as("a page asked for again")
                    .isInstanceOf(GateException.class)
                    .hasMessage("The daemon's review of app asks for files from 1 after 2 of 3");
        }
    }

    @Test
    @DisplayName(
            "A push that moved while its pages were read is refused as moved, naming the commit now")
    void refusesAReviewWhosePushMovedBetweenPages() {
        daemon.on(Operation.REVIEW, (received, answering) -> answering.document(pagedReview(2, 1)));
        daemon.on(
                Operation.REVIEW_PAGE,
                (received, answering) -> {
                    answering.error(
                            "MovedSinceReview",
                            409,
                            Map.of(
                                    "name",
                                    "app",
                                    "reviewed",
                                    COMMIT,
                                    "now",
                                    "0123456789abcdef0123456789abcdef01234567"));
                });

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.review("porelo", "core", "app", COMMIT))
                    .as("a push that moved between pages")
                    .isInstanceOfSatisfying(
                            MovedSinceReviewException.class,
                            moved ->
                                    assertThat(moved.now())
                                            .as("what it holds now")
                                            .isEqualTo("0123456789abcdef0123456789abcdef01234567"));
        }
    }

    @Test
    @DisplayName("A review that fits one message is read without asking for a page")
    void readsAWholeReviewWithoutAPage() {
        final java.util.concurrent.atomic.AtomicInteger pages =
                new java.util.concurrent.atomic.AtomicInteger();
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
                                        BASE,
                                        "files",
                                        List.of(file("a")))));
        daemon.on(
                Operation.REVIEW_PAGE,
                (received, answering) -> {
                    pages.incrementAndGet();
                    answering.document(Map.of("files", List.of()));
                });

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.review("porelo", "core", "app", COMMIT).files())
                    .as("its one file")
                    .hasSize(1);
        }
        assertThat(pages).as("pages asked for").hasValue(0);
    }

    @Test
    @DisplayName(
            "Each waiting push hands over where it goes, its kind by the daemon's word alone, with the pull request it belongs to")
    void handsOverWhereAPushGoes() {
        final Map<String, Object> pull =
                Map.of(
                        "kind",
                        "CHECKOUT",
                        "address",
                        "/w/app",
                        "branch",
                        "porelo/app",
                        "pullRequest",
                        Map.of("url", "https://f.example/7", "owner", "octo", "branch", "fix"));
        final Map<String, Object> bare =
                Map.of(
                        "kind",
                        "CHECKOUT",
                        "address",
                        "/w/app",
                        "branch",
                        "porelo/app",
                        "pullRequest",
                        Map.of("url", "https://f.example/8"));

        assertThat(targets(pull, bare))
                .as("work at a pull request, with its branch and without")
                .containsExactly(
                        new WorkTarget(
                                WorkTarget.Kind.CHECKOUT,
                                "/w/app",
                                "porelo/app",
                                new WorkTarget.PullRequest("https://f.example/7", "octo", "fix")),
                        new WorkTarget(
                                WorkTarget.Kind.CHECKOUT,
                                "/w/app",
                                "porelo/app",
                                new WorkTarget.PullRequest("https://f.example/8", null, null)));
        assertThat(
                        targets(
                                Map.of("kind", "FORGE", "address", "/srv/c.git", "branch", "f/x"),
                                Map.of("kind", "SOURCES", "address", "", "branch", ""),
                                Map.of("kind", "MOON", "address", "luna", "branch", "")))
                .as("a forge written as a path, the sources and a kind not known")
                .containsExactly(
                        new WorkTarget(WorkTarget.Kind.FORGE, "/srv/c.git", "f/x", null),
                        new WorkTarget(WorkTarget.Kind.SOURCES, "", "", null),
                        new WorkTarget(WorkTarget.Kind.UNKNOWN, "luna", "", null));
    }

    @Test
    @DisplayName("A push whose daemon names no target is handed over without one")
    void handsOverAPushWithoutATarget() {
        daemon.on(
                Operation.PENDING,
                (received, answering) ->
                        answering.document(
                                DaemonDocuments.pending(
                                        Map.of(
                                                "mirror",
                                                "/m/c",
                                                "pending",
                                                List.of(push("app", "2026-10-07T16:00:00Z"))))));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThat(gate.pending("porelo", "core").pushes().getFirst().target())
                    .as("where it goes")
                    .isNull();
        }
    }

    @Test
    @DisplayName(
            "A target that names no checkout, no forge or no pull request's address is refused, never said as a blank")
    void refusesATargetWithoutItsAddress() {
        for (final Map<String, Object> target :
                List.<Map<String, Object>>of(
                        Map.of("kind", "CHECKOUT", "address", " ", "branch", "b"),
                        Map.of("kind", "FORGE", "address", "", "branch", "b"),
                        Map.of(
                                "kind",
                                "CHECKOUT",
                                "address",
                                "/w",
                                "branch",
                                "b",
                                "pullRequest",
                                Map.of("url", "")))) {
            assertThatThrownBy(() -> targets(target))
                    .as("the target " + target)
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("blank");
        }
    }

    @SafeVarargs
    private List<WorkTarget> targets(Map<String, Object>... targets) {
        final List<Map<String, Object>> pushes = new java.util.ArrayList<>();
        for (int at = 0; at < targets.length; at++) {
            final Map<String, Object> push =
                    new java.util.HashMap<>(push("p" + at, "2026-10-07T16:00:0" + (9 - at) + "Z"));
            push.put("target", targets[at]);
            pushes.add(push);
        }
        daemon.on(
                Operation.PENDING,
                (received, answering) ->
                        answering.document(
                                DaemonDocuments.pending(
                                        Map.of("mirror", "/m/c", "pending", pushes))));
        try (Gate gate = new Gate(daemon.socket())) {
            return gate.pending("porelo", "core").pushes().stream()
                    .map(PendingPush::target)
                    .toList();
        }
    }

    @Test
    @DisplayName("An approval without a branch sends none, so the daemon takes the one it named")
    void sendsNoBranchWhereNoneIsNamed() {
        daemon.on(
                Operation.APPROVE,
                (received, answering) -> {
                    asked.set(received.document());
                    answering.document(Map.of("forwarded", "app", "branch", "porelo/app"));
                });

        try (Gate gate = new Gate(daemon.socket())) {
            gate.approve("porelo", "core", "app", null, COMMIT);
        }

        assertThat(asked.get())
                .as("what the daemon was asked")
                .isEqualTo(
                        Map.of(
                                "project",
                                "porelo",
                                "repository",
                                "core",
                                "name",
                                "app",
                                "commit",
                                COMMIT));
    }

    @Test
    @DisplayName(
            "A branch that is checked out is refused in words that name it and its checkout, and that nothing was written")
    void aCheckedOutBranchIsRefusedInWords() {
        daemon.on(
                Operation.APPROVE,
                (received, answering) ->
                        answering.error(
                                "BranchCheckedOut",
                                409,
                                Map.of("branch", "porelo/app", "checkout", "/w/app")));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.approve("porelo", "core", "app", null, COMMIT))
                    .as("approving onto a branch that is checked out")
                    .isInstanceOfSatisfying(
                            BranchCheckedOutException.class,
                            refused -> {
                                assertThat(refused.branch())
                                        .as("the branch refused")
                                        .isEqualTo("porelo/app");
                                assertThat(refused.getMessage())
                                        .as("what the person reads")
                                        .isEqualTo(
                                                "porelo/app is checked out in /w/app. Nothing was"
                                                        + " written. Name another branch, or check out"
                                                        + " another one there and approve again.");
                            });
        }
    }

    @Test
    @DisplayName(
            "A branch that moved at the forge is refused in words that name it and what it holds, and offers no other branch")
    void aMovedBranchIsRefusedInWords() {
        daemon.on(
                Operation.APPROVE,
                (received, answering) ->
                        answering.error(
                                "BranchMoved",
                                409,
                                Map.of("branch", "feature/x", "now", "4d2e9a1")));

        try (Gate gate = new Gate(daemon.socket())) {
            assertThatThrownBy(() -> gate.approve("porelo", "core", "app", "feature/x", COMMIT))
                    .as("approving onto a branch that moved")
                    .isExactlyInstanceOf(GateException.class)
                    .hasMessage(
                            "feature/x moved at the forge and holds 4d2e9a1 now. Nothing was"
                                    + " forwarded; the work has to be brought up to date with it"
                                    + " first.");
        }
    }

    @Test
    @Timeout(30)
    @DisplayName("A stream whose first answer never comes ends as a silent daemon does")
    void aStreamThatNeverAnswersEnds() {
        daemon.on(
                org.fuin.porelo.contracts.daemon.projects.Operation.WATCH_PROJECTS,
                (received, answering) -> answering.nothing());

        try (Gate gate = new Gate(daemon.socket(), Duration.ofMillis(300))) {
            assertThatThrownBy(() -> gate.watch(projects -> {}))
                    .as("following a daemon that says nothing")
                    .isInstanceOfSatisfying(
                            UnansweredException.class,
                            lost -> assertThat(lost.silent()).as("whether it was silent").isTrue())
                    .hasMessageContaining("did not answer within");
        }
    }

    @Test
    @Timeout(30)
    @DisplayName("A stream that answered once may be quiet for longer than an answer may take")
    void aQuietStreamGoesOn() {
        daemon.on(
                org.fuin.porelo.contracts.daemon.projects.Operation.WATCH_PROJECTS,
                (received, answering) -> {
                    answering.more(DaemonDocuments.projects(Map.of("projects", List.of())));
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    answering.last(DaemonDocuments.projects(Map.of("projects", List.of())));
                });
        final AtomicInteger answers = new AtomicInteger();

        try (Gate gate = new Gate(daemon.socket(), Duration.ofMillis(300))) {
            gate.watch(projects -> answers.incrementAndGet());
        }

        assertThat(answers).as("the answers that came").hasValue(2);
    }

    @Test
    @DisplayName("An approval waits by the larger of the services and the machines factor")
    void anApprovalWaitsByTheLargerFactor() {
        assertThat(GateTransport.forwarding(LimitFactors.parse("services=2.0,machines=3.0")))
                .as("with slow machines")
                .isEqualTo(Duration.ofMinutes(30));
        assertThat(GateTransport.forwarding(LimitFactors.parse("services=2.0,machines=0.5")))
                .as("with slow services")
                .isEqualTo(Duration.ofMinutes(20));
    }
}

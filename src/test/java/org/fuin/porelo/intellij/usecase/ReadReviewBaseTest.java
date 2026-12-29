package org.fuin.porelo.intellij.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.fuin.porelo.contracts.daemon.gate.Operation;
import org.fuin.porelo.contracts.http.standin.HttpStandIn;
import org.fuin.porelo.intellij.cache.CacheException;
import org.fuin.porelo.intellij.gate.FailureLog;
import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.gate.Waiting;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Compares a push with the commit the daemon read it against, whatever the mirror's {@code HEAD}
 * names. Harm: a review that shows other work than what is approved, or none at all.
 */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason =
                "its stand-in daemon, porelo-contracts-http-stand-in's HttpStandIn, makes its socket owner-only with POSIX permissions, which Windows has not")
class ReadReviewBaseTest {

    @TempDir Path dir;

    private Mirror mirror;

    private HttpStandIn daemon;

    /** The tip of the branch {@code dev}, one commit ahead of {@code trunk}, which HEAD names. */
    private String dev;

    @BeforeEach
    void buildABranchBesideTheDefaultOne() throws Exception {
        mirror = new Mirror(dir);
        git("checkout", "-q", "-b", "dev");
        mirror.write("dev-only.txt", "dev\n");
        dev = commit("notes.txt", "hello from dev\n");
        push("dev", "refs/heads/dev");
        daemon = HttpStandIn.at(dir.resolve("porelod.sock"));
    }

    @AfterEach
    void stopTheDaemon() {
        daemon.close();
    }

    @Test
    @DisplayName("A push made from another branch shows its own file, and nothing of that branch")
    void showsOnlyThePushsOwnFiles() throws Exception {
        final String pushed = pushFrom("dev", "task.txt", "task\n");

        final ReadReview.Read read = read(pushed, dev, "dev", "task.txt");

        assertThat(paths(read)).as("the files shown").containsExactly("task.txt");
        assertThat(read.changes().base()).as("the commit compared with").isEqualTo(dev);
        assertThat(read.changes().branch()).as("the branch named").isEqualTo("dev");
    }

    @Test
    @DisplayName("A push that sets a file back to what the default branch has opens and shows it")
    void showsAFileSetBack() throws Exception {
        final String pushed = pushFrom("dev", "notes.txt", "hello\n");

        final ReadReview.Read read = read(pushed, dev, "dev", "notes.txt");

        assertThat(paths(read)).as("the files shown").containsExactly("notes.txt");
        assertThat(new String(read.files().getFirst().base(), StandardCharsets.UTF_8))
                .as("the file before the push")
                .isEqualTo("hello from dev\n");
    }

    @Test
    @DisplayName("A start from another branch, which moves the mirror's HEAD, changes no review")
    void isTheSameWhereverHeadPoints() throws Exception {
        git("checkout", "-q", "trunk");
        final String trunk = commit("later.txt", "later\n");
        push("trunk", "refs/heads/trunk");
        final String pushed = pushFrom("trunk", "task.txt", "task\n");

        final ReadReview.Read before = read(pushed, trunk, "trunk", "task.txt");
        Mirror.git(mirror.mirror, "symbolic-ref", "HEAD", "refs/heads/dev");
        final ReadReview.Read after = read(pushed, trunk, "trunk", "task.txt");

        assertThat(paths(before)).as("the files before").containsExactly("task.txt");
        assertThat(after.changes()).as("what it changes after").isEqualTo(before.changes());
    }

    @Test
    @DisplayName(
            "A branch that moved on before the review was read shows none of its later work, and the threads the daemon binds to its tip are read")
    void readsTheThreadsOfABranchThatMovedOn() throws Exception {
        final String pushed = pushFrom("dev", "task.txt", "task\n");
        git("checkout", "-q", "dev");
        final String tip = commit("later.txt", "later\n");
        push("dev", "refs/heads/dev");
        final String page = page(pushed, tip);
        daemon.on(
                Operation.COMMENTS,
                (received, answering) -> answering.document(Map.of("sarif", page)));

        final ReadReview.Read read = read(pushed, tip, "dev", "task.txt");

        assertThat(paths(read)).as("the files shown").containsExactly("task.txt");
        assertThat(read.changes().base()).as("where the two last met").isEqualTo(dev);
        assertThat(read.unread()).as("why the threads were not read").isNull();
    }

    @Test
    @DisplayName(
            "A branch that moved on after the daemon answered still brings the commit it named")
    void findsTheCommitInABranchThatMovedOnSince() throws Exception {
        final String pushed = pushFrom("dev", "task.txt", "task\n");
        git("checkout", "-q", "dev");
        final String named = commit("later.txt", "later\n");
        commit("latest.txt", "latest\n");
        push("dev", "refs/heads/dev");

        assertThat(paths(read(pushed, named, "dev", "task.txt")))
                .as("the files shown")
                .containsExactly("task.txt");
    }

    @Test
    @DisplayName(
            "A commit no branch holds is fetched from the base the mirror keeps for the task, for a push and for the work a removed task left")
    void fetchesTheTasksOwnBase() throws Exception {
        git("checkout", "-q", "-b", "landed", "dev");
        final String pushed = pushFrom("landed", "task.txt", "task\n");
        // The push does not hold the commit itself, or fetching the push alone would bring it.
        git("checkout", "-q", "landed");
        final String landed = commit("landed.txt", "landed\n");
        push("landed", "refs/porelo/base/app");

        assertThat(paths(read(pushed, landed, "dev", "task.txt")))
                .as("the files of the push")
                .containsExactly("task.txt");
        assertThat(paths(read(pushed, landed, "gone", "task.txt")))
                .as("the files of the push whose branch is gone")
                .containsExactly("task.txt");

        Mirror.git(mirror.mirror, "update-ref", "refs/porelo/rescued/app", pushed);
        assertThat(
                        paths(
                                read(
                                        mirror.entry(
                                                "app-rescued", "refs/porelo/rescued/app", pushed),
                                        landed,
                                        "dev",
                                        "task.txt")))
                .as("the files of the rescued work")
                .containsExactly("task.txt");
    }

    @Test
    @DisplayName(
            "A commit neither the branch nor the task's own base leads to is refused by name, never replaced by another one")
    void refusesABaseThatCannotBeFetched() throws Exception {
        git("checkout", "-q", "-b", "lost", "dev");
        final String lost = commit("lost.txt", "lost\n");
        final String pushed = pushFrom("dev", "task.txt", "task\n");

        assertThatThrownBy(() -> read(pushed, lost, "dev", "task.txt"))
                .as("a base on no ref")
                .isInstanceOf(CacheException.class)
                .hasMessageContaining(lost);

        push("dev", "refs/porelo/base/app");
        assertThatThrownBy(() -> read(pushed, lost, "dev", "task.txt"))
                .as("a base the task's own ref does not lead to either")
                .isInstanceOf(CacheException.class)
                .hasMessageContaining(lost);
    }

    @Test
    @DisplayName("A base without a branch is found in the push's own history")
    void findsABaseWithoutABranch() throws Exception {
        final String pushed = pushFrom("dev", "task.txt", "task\n");

        final ReadReview.Read read = read(pushed, dev, null, "task.txt");

        assertThat(paths(read)).as("the files shown").containsExactly("task.txt");
        assertThat(read.changes().branch()).as("the branch named").isNull();
    }

    @Test
    @DisplayName("A push the daemon reads as a whole history shows every file it holds, as added")
    void showsTheWholeHistory() throws Exception {
        final String pushed = pushFrom("dev", "task.txt", "task\n");

        final ReadReview.Read read =
                read(pushed, "", null, "dev-only.txt", "notes.txt", "task.txt");

        assertThat(paths(read))
                .as("the files shown")
                .containsExactly("dev-only.txt", "notes.txt", "task.txt");
        assertThat(read.files())
                .as("each file")
                .allSatisfy(
                        file -> {
                            assertThat(file.change().status()).isEqualTo("A");
                            assertThat(file.base()).isNull();
                            assertThat(file.pushed()).isNotNull();
                        });
    }

    private ReadReview.Read read(
            String commit, String base, @Nullable String branch, String... files) {
        return read(mirror.entry(commit), base, branch, files);
    }

    /** Reads a push the daemon says it compared with {@code base}, finding {@code files}. */
    private ReadReview.Read read(
            Waiting.Entry entry, String base, @Nullable String branch, String... files) {
        final Map<String, Object> answer = new HashMap<>();
        answer.put("diff", "");
        answer.put("log", "");
        answer.put("base", base);
        if (branch != null) {
            answer.put("baseBranch", branch);
        }
        answer.put("files", Stream.of(files).map(ReadReviewBaseTest::ranked).toList());
        daemon.on(Operation.REVIEW, (received, answering) -> answering.document(answer));
        return new ReadReview(
                        machine -> new Gate(daemon.socket()), mirror.caches(), FailureLog.NONE)
                .read(entry);
    }

    private static Map<String, Object> ranked(String path) {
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

    private static List<String> paths(ReadReview.Read read) {
        return read.files().stream().map(file -> file.change().path()).toList();
    }

    private String page(String pushed, String base) throws IOException {
        try (var in = getClass().getResourceAsStream("mirror-page.sarif.json")) {
            return new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8)
                    .strip()
                    .replace("PUSHED", pushed)
                    .replace("STARTED", base);
        }
    }

    /** Commits one file on top of a branch, as a task does, and lets it wait as {@code app}. */
    private String pushFrom(String branch, String path, String text) throws IOException {
        git("checkout", "-q", "--detach", branch);
        final String pushed = commit(path, text);
        push("HEAD", "refs/porelo/incoming/app");
        return pushed;
    }

    private String commit(String path, String text) throws IOException {
        mirror.write(path, text);
        git("add", "-A");
        git("commit", "-q", "-m", "Change " + path);
        return git("rev-parse", "HEAD");
    }

    private void push(String from, String ref) throws IOException {
        git("push", "-q", "-f", mirror.mirror.toString(), from + ":" + ref);
    }

    private String git(String... arguments) throws IOException {
        return Mirror.git(mirror.work, arguments);
    }
}

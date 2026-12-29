package org.fuin.porelo.intellij.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Fetches from a bare mirror built as a gate's is - its source's branches under {@code refs/heads},
 * its HEAD naming the default branch, a waiting push under {@code refs/porelo/incoming} - with git
 * and nothing of this machine's configuration.
 */
class ReviewCacheTest {

    private static final Map<String, String> NO_CONFIG =
            Map.of(
                    "GIT_CONFIG_GLOBAL",
                    "/dev/null",
                    "GIT_CONFIG_NOSYSTEM",
                    "1",
                    "GIT_AUTHOR_NAME",
                    "a",
                    "GIT_AUTHOR_EMAIL",
                    "a@x",
                    "GIT_COMMITTER_NAME",
                    "a",
                    "GIT_COMMITTER_EMAIL",
                    "a@x");

    /** Where the push {@code app} waits in the mirror. */
    private static final String WAITING = "refs/porelo/incoming/app";

    /** An ssh that never answers: git runs it with the host and its command appended. */
    private static final String SILENT_SSH = "sleep 600; :";

    @TempDir Path dir;

    private Path work;

    private Path mirror;

    private String started;

    private String pushed;

    private String movedOn;

    private ReviewCache cache;

    @BeforeEach
    void buildAMirror() throws IOException {
        work = dir.resolve("work");
        mirror = dir.resolve("mirror.git");
        git(dir, "init", "-q", "-b", "trunk", work.toString());
        write("notes.txt", "hello\n");
        write("build.gradle", "plugins {}\n");
        git(work, "add", "-A");
        git(work, "commit", "-q", "-m", "Start");
        started = git(work, "rev-parse", "HEAD");
        git(dir, "clone", "-q", "--bare", work.toString(), mirror.toString());
        // The task's work, which starts at 'started'.
        git(work, "checkout", "-q", "-b", "task");
        write("notes.txt", "hello again\n");
        write("src/A.java", "class A {}\n");
        git(work, "add", "-A");
        git(work, "commit", "-q", "-m", "Task");
        pushed = git(work, "rev-parse", "HEAD");
        git(work, "push", "-q", mirror.toString(), "HEAD:refs/porelo/incoming/app");
        // The branch moves on after the task started; its change is not the task's.
        git(work, "checkout", "-q", "trunk");
        write("build.gradle", "plugins { java }\n");
        git(work, "commit", "-q", "-am", "Later");
        movedOn = git(work, "rev-parse", "HEAD");
        git(work, "push", "-q", mirror.toString(), "trunk:refs/heads/trunk");
        cache = new ReviewCache(dir.resolve("cache"), NO_CONFIG);
    }

    /** What the gate read the push against: the tip of the branch, which moved on. */
    private Base trunk() {
        return new Base(movedOn, "trunk");
    }

    @Test
    @DisplayName(
            "A push is read against where it and its branch last met, so the branch's later work is not shown as removed")
    void readsAPushAgainstWhereItStarted() {
        final Changes changes =
                cache.fetch(
                        cache.repository("m", "p", "r"),
                        mirror.toString(),
                        null,
                        "app",
                        WAITING,
                        pushed,
                        trunk());

        assertThat(changes.branch()).as("the branch named").isEqualTo("trunk");
        assertThat(changes.base())
                .as("where the push and the branch last met")
                .isEqualTo(started)
                .isNotEqualTo(movedOn);
        assertThat(changes.files())
                .as("what the push changes, and nothing the branch did later")
                .containsExactly(
                        new Changes.Change("M", "notes.txt", "100644", "100644"),
                        new Changes.Change("A", "src/A.java", "000000", "100644"));
    }

    @Test
    @DisplayName(
            "A file is read from the cache as each side has it, and a file one side lacks is absent")
    void readsBothSidesOfAFile() {
        final Path repository = cache.repository("m", "p", "r");
        final Changes changes =
                cache.fetch(repository, mirror.toString(), null, "app", WAITING, pushed, trunk());

        assertThat(text(cache.file(repository, changes.base(), "notes.txt")))
                .as("the base's notes")
                .isEqualTo("hello\n");
        assertThat(text(cache.file(repository, pushed, "notes.txt")))
                .as("the push's notes")
                .isEqualTo("hello again\n");
        assertThat(cache.file(repository, changes.base(), "src/A.java"))
                .as("a file the base lacks")
                .isNull();
    }

    @Test
    @DisplayName(
            "Each side says whether it holds a regular file, so a symbolic link or a removed file is never one a comment's lines are placed on")
    @DisabledOnOs(OS.WINDOWS)
    void eachSideSaysWhetherItHoldsARegularFile() throws IOException {
        git(work, "checkout", "-q", "task");
        Files.createSymbolicLink(work.resolve("link"), Path.of("notes.txt"));
        write("run.sh", "#!/bin/sh\n");
        Files.setPosixFilePermissions(
                work.resolve("run.sh"), PosixFilePermissions.fromString("rwxr-xr-x"));
        git(work, "rm", "-q", "build.gradle");
        git(work, "add", "-A");
        git(work, "commit", "-q", "-m", "Kinds");
        final String now = git(work, "rev-parse", "HEAD");
        git(work, "push", "-q", "-f", mirror.toString(), "HEAD:refs/porelo/incoming/app");

        final Map<String, Changes.Change> changes = new HashMap<>();
        for (final Changes.Change change :
                cache.fetch(
                                cache.repository("m", "p", "r"),
                                mirror.toString(),
                                null,
                                "app",
                                WAITING,
                                now,
                                trunk())
                        .files()) {
            changes.put(change.path(), change);
        }

        assertThat(changes.get("link").regular(true)).as("a symbolic link").isFalse();
        assertThat(changes.get("run.sh").regular(true)).as("an executable file").isTrue();
        assertThat(changes.get("build.gradle").regular(true)).as("a removed file").isFalse();
        assertThat(changes.get("build.gradle").regular(false))
                .as("the removed file at the base")
                .isTrue();
        assertThat(changes.get("src/A.java").regular(false))
                .as("an added file at the base")
                .isFalse();
    }

    @Test
    @DisplayName(
            "Work a removed task left is fetched from the ref it waits under, into the cache and into a person's repository")
    void fetchesRescuedWork() throws IOException {
        final String rescued = "refs/porelo/rescued/app";
        git(mirror, "update-ref", rescued, pushed);
        git(mirror, "update-ref", "-d", WAITING);
        final Path person = personsRepository();

        final Changes changes =
                cache.fetch(
                        cache.repository("m", "p", "r"),
                        mirror.toString(),
                        null,
                        "app-rescued",
                        rescued,
                        pushed,
                        trunk());
        cache.fetchInto(person, mirror.toString(), null, "app-rescued", rescued, pushed);

        assertThat(changes.files())
                .extracting(Changes.Change::path)
                .as("the files of the rescued work")
                .containsExactlyInAnyOrder("notes.txt", "src/A.java");
        assertThat(git(person, "rev-parse", "refs/remotes/porelo/app-rescued"))
                .as("the rescued work in the person's repository")
                .isEqualTo(pushed);
    }

    @Test
    @DisplayName("The cache is bare: nothing is checked out")
    void nothingIsCheckedOut() throws IOException {
        final Path repository = cache.repository("m", "p", "r");
        cache.fetch(repository, mirror.toString(), null, "app", WAITING, pushed, trunk());

        assertThat(
                        git(
                                dir,
                                "--git-dir",
                                repository.toString(),
                                "rev-parse",
                                "--is-bare-repository"))
                .as("whether the cache is bare")
                .isEqualTo("true");
        try (var entries = Files.list(repository)) {
            assertThat(entries.map(path -> path.getFileName().toString()).toList())
                    .as("what the cache holds")
                    .doesNotContain("notes.txt", "src", "build.gradle");
        }
    }

    @Test
    @DisplayName("A push that no longer holds the commit shown is refused, naming both")
    void refusesAPushThatMoved() throws IOException {
        git(work, "checkout", "-q", "task");
        write("notes.txt", "and again\n");
        git(work, "commit", "-q", "-am", "More");
        final String now = git(work, "rev-parse", "HEAD");
        git(work, "push", "-q", "-f", mirror.toString(), "HEAD:refs/porelo/incoming/app");

        assertThatThrownBy(
                        () ->
                                cache.fetch(
                                        cache.repository("m", "p", "r"),
                                        mirror.toString(),
                                        null,
                                        "app",
                                        WAITING,
                                        pushed,
                                        trunk()))
                .as("a push that moved")
                .isExactlyInstanceOf(CacheException.class)
                .hasMessageContaining("app now holds " + now + ", not " + pushed);
    }

    @Test
    @DisplayName("A mirror git gets nothing from is told apart from a push that moved")
    void anUnreachedMirrorIsToldApart() {
        assertThatThrownBy(
                        () ->
                                cache.fetch(
                                        cache.repository("m", "p", "r"),
                                        mirror.resolveSibling("nowhere.git").toString(),
                                        null,
                                        "app",
                                        WAITING,
                                        pushed,
                                        trunk()))
                .as("fetching from a mirror that is not there")
                .isInstanceOf(UnfetchedException.class);
    }

    @Test
    @DisplayName("A name or a commit git could misread is refused before git runs")
    void refusesWhatGitCouldMisread() {
        final Path repository = cache.repository("m", "p", "r");

        assertThatThrownBy(
                        () ->
                                cache.fetch(
                                        repository,
                                        mirror.toString(),
                                        null,
                                        "--upload-pack=touch x",
                                        WAITING,
                                        pushed,
                                        trunk()))
                .as("an option as a name")
                .isInstanceOf(CacheException.class)
                .hasMessageContaining("not a name");
        assertThatThrownBy(
                        () ->
                                cache.fetch(
                                        repository,
                                        mirror.toString(),
                                        null,
                                        "app",
                                        WAITING,
                                        "HEAD",
                                        trunk()))
                .as("a ref as a commit")
                .isInstanceOf(CacheException.class)
                .hasMessageContaining("not a full commit");
        for (final String ref :
                List.of("refs/heads/trunk", "--upload-pack=touch x", WAITING + ":refs/heads/x")) {
            assertThatThrownBy(
                            () ->
                                    cache.fetch(
                                            repository,
                                            mirror.toString(),
                                            null,
                                            "app",
                                            ref,
                                            pushed,
                                            trunk()))
                    .as("a ref no push waits under: " + ref)
                    .isInstanceOf(CacheException.class)
                    .hasMessageContaining("not a ref a push waits under");
        }
        for (final Base base :
                List.of(
                        new Base("HEAD", "trunk"),
                        new Base(movedOn, "trunk:refs/heads/x"),
                        new Base(movedOn, "*"))) {
            assertThatThrownBy(
                            () ->
                                    cache.fetch(
                                            repository,
                                            mirror.toString(),
                                            null,
                                            "app",
                                            WAITING,
                                            pushed,
                                            base))
                    .as("a base git could misread: " + base)
                    .isInstanceOf(CacheException.class)
                    .hasMessageContaining("is not a");
        }
        assertThat(repository).as("the cache, untouched").doesNotExist();
    }

    @Test
    @DisplayName("Each gate has a repository of its own, its names made safe as a path")
    void eachGateHasItsOwnRepository() {
        assertThat(cache.repository("walk 9", "../p", "r"))
                .as("the repository of a gate")
                .isEqualTo(dir.resolve("cache/walk-9/---p/r.git"));
    }

    @Test
    @DisplayName(
            "A push fetched into a person's repository is reachable as porelo/<push>, and HEAD, the index, the working tree and every other ref are as they were, uncommitted changes included")
    void aPushFetchedIntoAProjectTouchesNothingElse() throws IOException {
        final Path person = personsRepository();
        final String head = git(person, "rev-parse", "HEAD");
        final String status = git(person, "status", "--porcelain=v1", "--untracked-files=all");
        final String staged = git(person, "diff", "--cached");
        final String unstaged = git(person, "diff");
        final String refs = git(person, "for-each-ref", "--format=%(refname) %(objectname)");

        cache.fetchInto(person, mirror.toString(), null, "app", WAITING, pushed);

        assertThat(git(person, "rev-parse", "refs/remotes/porelo/app"))
                .as("the push's ref in the person's repository")
                .isEqualTo(pushed);
        assertThat(git(person, "rev-parse", "HEAD")).as("HEAD").isEqualTo(head);
        assertThat(git(person, "status", "--porcelain=v1", "--untracked-files=all"))
                .as("the working tree's state")
                .isEqualTo(status);
        assertThat(git(person, "diff", "--cached")).as("the index").isEqualTo(staged);
        assertThat(git(person, "diff")).as("the uncommitted changes").isEqualTo(unstaged);
        assertThat(git(person, "for-each-ref", "--format=%(refname) %(objectname)"))
                .as("every ref but the push's")
                .isEqualTo(refs + "\nrefs/remotes/porelo/app " + pushed);
    }

    @Test
    @DisplayName(
            "A push that no longer holds the commit shown is refused when fetched into a person's repository, and leaves no ref there")
    void aMovedPushLeavesNoRefInAProject() throws IOException {
        final Path person = personsRepository();
        git(work, "checkout", "-q", "task");
        write("notes.txt", "and again\n");
        git(work, "commit", "-q", "-am", "More");
        final String now = git(work, "rev-parse", "HEAD");
        git(work, "push", "-q", "-f", mirror.toString(), "HEAD:refs/porelo/incoming/app");

        assertThatThrownBy(
                        () ->
                                cache.fetchInto(
                                        person, mirror.toString(), null, "app", WAITING, pushed))
                .as("a push that moved")
                .isInstanceOf(CacheException.class)
                .hasMessageContaining("app now holds " + now + ", not " + pushed);
        assertThat(git(person, "for-each-ref", "refs/remotes/porelo/"))
                .as("refs under porelo/")
                .isEmpty();
    }

    @Test
    @DisplayName(
            "A decided push's ref is deleted from a person's repository, and nothing else under porelo/ is")
    void aDecidedPushsRefGoes() throws IOException {
        final Path person = personsRepository();
        git(person, "update-ref", "refs/remotes/porelo/app", pushed);
        git(person, "update-ref", "refs/remotes/porelo/other", pushed);

        cache.forget(person, "app");
        cache.forget(person, "app");

        assertThat(git(person, "for-each-ref", "--format=%(refname)", "refs/remotes/porelo/"))
                .as("refs under porelo/ after forgetting app twice")
                .isEqualTo("refs/remotes/porelo/other");
    }

    @Test
    @DisplayName(
            "A person's repository's remotes are read as git config prints them, and a repository with none has none")
    void readsTheRemotesOfAPersonsRepository() throws IOException {
        final Path person = personsRepository();
        git(person, "remote", "add", "far", "git@example.org:x.git");
        final Path bare = dir.resolve("lonely");
        git(dir, "init", "-q", bare.toString());

        assertThat(cache.remoteUrls(person))
                .as("the remotes of a clone with one added")
                .isEqualTo(
                        "remote.origin.url " + mirror + "\nremote.far.url git@example.org:x.git\n");
        assertThat(cache.remoteUrls(bare)).as("the remotes of a repository with none").isEmpty();
    }

    @Test
    @DisplayName(
            "A mirror that belongs to somebody else, as a WSL distribution's does to Windows' git, is read and fetched into a project by an upload-pack that trusts that mirror alone")
    void aMirrorOfAnotherOwnerIsTrustedByItsUploadPackAlone() throws IOException {
        final Path person = personsRepository();
        final Path trace = dir.resolve("trace.txt");
        final Map<String, String> environment = new HashMap<>(NO_CONFIG);
        // Git's own switch: every repository is somebody else's. The cache and the person's
        // repository are trusted as the person's own git configuration would, which a local
        // upload-pack is started without.
        environment.put("GIT_TEST_ASSUME_DIFFERENT_OWNER", "1");
        environment.put("GIT_CONFIG_COUNT", "1");
        environment.put("GIT_CONFIG_KEY_0", "safe.directory");
        environment.put("GIT_CONFIG_VALUE_0", "*");
        environment.put("GIT_TRACE", trace.toString());
        final ReviewCache strangers = new ReviewCache(dir.resolve("cache"), environment);

        final Changes changes =
                strangers.fetch(
                        strangers.repository("m", "p", "r"),
                        mirror.toString(),
                        null,
                        "app",
                        WAITING,
                        pushed,
                        trunk());
        strangers.fetchInto(person, mirror.toString(), null, "app", WAITING, pushed);

        assertThat(changes.branch()).as("the branch named").isEqualTo("trunk");
        assertThat(git(person, "rev-parse", "refs/remotes/porelo/app"))
                .as("the push's ref in the person's repository")
                .isEqualTo(pushed);
        final List<String> uploadPacks =
                Files.readAllLines(trace, StandardCharsets.UTF_8).stream()
                        .filter(line -> line.contains("run_command:"))
                        .filter(line -> line.contains("upload-pack"))
                        .toList();
        // Each form trusts the mirror's path, written as it is or after %(prefix)/, and nothing
        // else.
        final String path = mirror.toString();
        final String slashed = path.replace('\\', '/');
        final int forms =
                ReviewCache.trusting(path).get(1).split("safe\\.directory=", -1).length - 1;
        assertThat(uploadPacks)
                .as("the upload-packs of the ls-remote and the two fetches")
                .hasSizeGreaterThanOrEqualTo(3)
                .allSatisfy(
                        line -> {
                            final String[] parts = line.split("safe\\.directory=", -1);
                            assertThat(parts).as("the trusts in " + line).hasSize(forms + 1);
                            for (int at = 1; at < parts.length; at++) {
                                // The value ends at its closing quote, which the trace may escape.
                                assertThat(parts[at].substring(0, parts[at].indexOf('\'')))
                                        .as("a trust in " + line)
                                        .isIn(path, slashed, "%(prefix)/" + slashed);
                            }
                        });
    }

    @Test
    @DisplayName(
            "Only the mirror's own path is trusted, in each form git compares it in, and an ssh address, whose far side opens the mirror as its owner, is trusted not at all")
    void onlyTheMirrorsPathIsTrusted() {
        assertThat(ReviewCache.trusting("ssh://wsl-host/home/user/m.git")).isEmpty();
        assertThat(
                        ReviewCache.trusting(
                                "//wsl.localhost/Ubuntu/home/user/mirrors/default/example-project.git"))
                .containsExactly(
                        "--upload-pack",
                        "git -c 'safe.directory=//wsl.localhost/Ubuntu/home/user/mirrors/default/example-project.git'"
                                + " -c 'safe.directory=%(prefix)///wsl.localhost/Ubuntu/home/user/mirrors/default/example-project.git'"
                                + " upload-pack");
        assertThat(ReviewCache.trusting("C:\\Users\\user\\m.git"))
                .containsExactly(
                        "--upload-pack",
                        "git -c 'safe.directory=C:\\Users\\user\\m.git'"
                                + " -c 'safe.directory=C:/Users/user/m.git' upload-pack");
        assertThat(ReviewCache.trusting("/home/a b/$x`y\\z.git"))
                .as("a path whose characters a shell would read, kept inside the quotes")
                .containsExactly(
                        "--upload-pack",
                        "git -c 'safe.directory=/home/a b/$x`y\\z.git'"
                                + " -c 'safe.directory=/home/a b/$x`y/z.git'"
                                + " -c 'safe.directory=%(prefix)//home/a b/$x`y/z.git'"
                                + " upload-pack");
        for (final String address :
                List.of(
                        "user@wsl-host:/home/user/m.git",
                        "https://example.org/m.git",
                        "git://example.org/m.git",
                        "file:///home/user/m.git",
                        "origin",
                        "*")) {
            assertThat(ReviewCache.trusting(address))
                    .as("no trust for " + address + ", which is no path")
                    .isEmpty();
        }
        for (final String wide :
                List.of("/home/user/it's.git", "/home/user/*", "/home/user/m.git\n/x")) {
            assertThatThrownBy(() -> ReviewCache.trusting(wide))
                    .as("the path " + wide)
                    .isInstanceOf(CacheException.class)
                    .hasMessageContaining(wide);
        }
    }

    /** A clone of the mirror's source with work of the person's: staged, unstaged and new. */
    private Path personsRepository() throws IOException {
        final Path person = dir.resolve("person");
        git(dir, "clone", "-q", mirror.toString(), person.toString());
        Files.writeString(person.resolve("notes.txt"), "mine\n", StandardCharsets.UTF_8);
        Files.writeString(person.resolve("build.gradle"), "plugins { id 'x' }\n");
        git(person, "add", "build.gradle");
        Files.writeString(person.resolve("scratch.txt"), "not added\n");
        return person;
    }

    @AfterEach
    void endWhatAFailedTestLeft() {
        silentSsh().forEach(ProcessHandle::destroyForcibly);
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    @DisplayName(
            "A fetch from a machine that never answers ends within its limit, and leaves no git or ssh running, so a review cannot hang for good")
    void aFetchThatHangsEndsWithinItsLimit() throws InterruptedException {
        final ReviewCache slow =
                new ReviewCache(dir.resolve("slow"), silent(), Duration.ofSeconds(2));

        assertTimeoutPreemptively(
                Duration.ofSeconds(30),
                () ->
                        assertThatThrownBy(
                                        () ->
                                                slow.fetch(
                                                        slow.repository("m", "p", "r"),
                                                        "ssh://example.invalid/x",
                                                        null,
                                                        "app",
                                                        WAITING,
                                                        pushed,
                                                        trunk()))
                                .as("a fetch that never gets an answer")
                                .isInstanceOf(CacheException.class)
                                .hasMessageContaining("did not end within 2 s"));
        assertThat(ended()).as("the git and ssh it started, ended").isTrue();
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    @DisplayName(
            "An interrupted fetch ends at once and leaves no git or ssh running, so closing a project ends its review's work")
    void anInterruptedFetchLeavesNothingRunning() throws InterruptedException {
        final ReviewCache slow =
                new ReviewCache(dir.resolve("slow"), silent(), Duration.ofSeconds(120));
        final AtomicReference<Throwable> thrown = new AtomicReference<>();
        final Thread review =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try {
                                        slow.fetch(
                                                slow.repository("m", "p", "r"),
                                                "ssh://example.invalid/x",
                                                null,
                                                "app",
                                                WAITING,
                                                pushed,
                                                trunk());
                                    } catch (RuntimeException ex) {
                                        thrown.set(ex);
                                    }
                                });
        while (silentSsh().isEmpty() && review.isAlive()) {
            Thread.sleep(50);
        }

        review.interrupt();
        review.join(10_000);

        assertThat(review.isAlive()).as("whether the fetch still runs").isFalse();
        assertThat(thrown.get())
                .as("what the fetch threw")
                .isInstanceOf(CacheException.class)
                .hasMessageContaining("Interrupted");
        assertThat(ended()).as("the git and ssh it started, ended").isTrue();
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    @DisplayName(
            "A fetch into a person's repository that is interrupted leaves no ref of the push there, not even an earlier fetch's, and no git or ssh running, so Cancel leaves nothing behind")
    void anInterruptedFetchIntoAProjectLeavesNoRef() throws IOException, InterruptedException {
        final Path person = personsRepository();
        cache.fetchInto(person, mirror.toString(), null, "app", WAITING, pushed);
        final ReviewCache slow =
                new ReviewCache(dir.resolve("slow"), silent(), Duration.ofSeconds(120));
        final AtomicReference<Throwable> thrown = new AtomicReference<>();
        final Thread fetching =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try {
                                        slow.fetchInto(
                                                person,
                                                "ssh://example.invalid/x",
                                                null,
                                                "app",
                                                WAITING,
                                                pushed);
                                    } catch (RuntimeException ex) {
                                        thrown.set(ex);
                                    }
                                });
        final long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (silentSsh().isEmpty() && fetching.isAlive()) {
            assertThat(System.nanoTime())
                    .as("whether the fetch reached ssh in time")
                    .isLessThan(deadline);
            Thread.sleep(50);
        }

        fetching.interrupt();
        fetching.join(10_000);

        assertThat(fetching.isAlive()).as("whether the fetch still runs").isFalse();
        assertThat(thrown.get())
                .as("what the fetch threw")
                .isInstanceOf(CacheException.class)
                .hasMessageContaining("Interrupted");
        assertThat(git(person, "for-each-ref", "refs/remotes/porelo/"))
                .as("refs under porelo/")
                .isEmpty();
        assertThat(ended()).as("the git and ssh it started, ended").isTrue();
    }

    /**
     * An ssh that serves the mirror as a host would, running git's command here, but only when it
     * is given the host's own configuration; any other ssh stands for a machine that is not the
     * host.
     */
    private Path hostsSsh(Path config) throws IOException {
        final Path ssh = Files.createDirectories(dir.resolve("host")).resolve("ssh");
        Files.writeString(
                ssh,
                "#!/bin/sh\n"
                        + "seen=\n"
                        + "while [ $# -gt 1 ]; do\n"
                        + "  [ \"$1\" = -F ] && [ \"$2\" = '"
                        + config
                        + "' ] && seen=1\n"
                        + "  shift\n"
                        + "done\n"
                        + "[ -n \"$seen\" ] || exit 255\n"
                        + "exec sh -c \"$1\"\n");
        Files.setPosixFilePermissions(ssh, PosixFilePermissions.fromString("rwx------"));
        return ssh;
    }

    /** The person's own ssh, which leads somewhere else, and says when it is run. */
    private Path personsSsh(Path used) throws IOException {
        final Path ssh = Files.createDirectories(dir.resolve("persons-ssh")).resolve("ssh");
        Files.writeString(ssh, "#!/bin/sh\necho \"$@\" >> '" + used + "'\nexit 255\n");
        Files.setPosixFilePermissions(ssh, PosixFilePermissions.fromString("rwx------"));
        return ssh;
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    @DisplayName(
            "A host reached through its ssh configuration is fetched from through that alone, whichever way the person named an ssh of their own")
    void aHostIsReachedThroughItsSshConfigurationAlone() throws IOException {
        final Path config = dir.resolve("config/porelo/ssh/build1.conf");
        Files.createDirectories(config.getParent());
        Files.writeString(config, "Host build1\n");
        final Path used = dir.resolve("used");
        final Path persons = personsSsh(used);
        final Path global = dir.resolve("gitconfig");
        Files.writeString(global, "[core]\n\tsshCommand = '" + persons + "'\n");
        final String url = "ssh://build1" + mirror;
        final Path person = personsRepository();
        final Map<String, Map<String, String>> ways =
                Map.of(
                        "GIT_SSH_COMMAND", Map.of("GIT_SSH_COMMAND", "'" + persons + "'"),
                        "GIT_SSH", Map.of("GIT_SSH", persons.toString()),
                        "core.sshCommand", Map.of("GIT_CONFIG_GLOBAL", global.toString()));

        for (final var way : ways.entrySet()) {
            final Map<String, String> environment = new HashMap<>(NO_CONFIG);
            environment.putAll(way.getValue());
            final ReviewCache viaHost =
                    new ReviewCache(
                            dir.resolve("cache-" + way.getKey()),
                            environment,
                            hostsSsh(config).toString());

            final Changes changes =
                    viaHost.fetch(
                            viaHost.repository("m", "p", "r"),
                            url,
                            config,
                            "app",
                            WAITING,
                            pushed,
                            trunk());
            viaHost.fetchInto(person, url, config, "app", WAITING, pushed);

            assertThat(changes.commit())
                    .as("the push fetched from the host, the person's ssh set by " + way.getKey())
                    .isEqualTo(pushed);
            assertThat(git(person, "rev-parse", "refs/remotes/porelo/app"))
                    .as("the push fetched into the person's repository, by " + way.getKey())
                    .isEqualTo(pushed);
            assertThat(used).as("the person's own ssh, set by " + way.getKey()).doesNotExist();
            git(person, "update-ref", "-d", "refs/remotes/porelo/app");
        }
    }

    @Test
    @DisplayName(
            "A relative ssh configuration is refused before git runs, so it never names a file in the person's repository")
    void aRelativeSshConfigurationIsRefused() throws IOException {
        final Path person = personsRepository();
        final Path relative = Path.of("build1.conf");
        final String url = "ssh://build1" + mirror;

        assertThatThrownBy(
                        () ->
                                cache.fetch(
                                        cache.repository("m", "p", "r"),
                                        url,
                                        relative,
                                        "app",
                                        WAITING,
                                        pushed,
                                        trunk()))
                .as("a fetch with a relative ssh configuration")
                .isInstanceOf(CacheException.class)
                .hasMessageContaining("no absolute path");
        assertThatThrownBy(() -> cache.fetchInto(person, url, relative, "app", WAITING, pushed))
                .as("a fetch into the person's repository with a relative ssh configuration")
                .isInstanceOf(CacheException.class)
                .hasMessageContaining("no absolute path");
        assertThat(cache.repository("m", "p", "r"))
                .as("the cache's repository, which git would have made")
                .doesNotExist();
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    @DisplayName(
            "ssh is told never to ask, so a fetch whose host or key would need an answer fails instead of waiting at a terminal")
    void sshIsNeverLeftToAsk() throws IOException {
        final Path bin = Files.createDirectories(dir.resolve("bin"));
        final Path asked = dir.resolve("asked");
        final Path ssh = bin.resolve("ssh");
        Files.writeString(ssh, "#!/bin/sh\necho \"$@\" > '" + asked + "'\nexit 255\n");
        Files.setPosixFilePermissions(ssh, PosixFilePermissions.fromString("rwx------"));
        final Map<String, String> environment = new HashMap<>(NO_CONFIG);
        environment.put("PATH", bin + ":" + System.getenv("PATH"));
        final ReviewCache viaSsh = new ReviewCache(dir.resolve("ssh"), environment);

        assertThatThrownBy(
                        () ->
                                viaSsh.fetch(
                                        viaSsh.repository("m", "p", "r"),
                                        "ssh://example.invalid/x",
                                        null,
                                        "app",
                                        WAITING,
                                        pushed,
                                        trunk()))
                .as("a fetch over an ssh that refuses")
                .isInstanceOf(CacheException.class);
        assertThat(Files.readString(asked)).as("what ssh was given").contains("BatchMode=yes");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    @DisplayName(
            "The ssh the cache is given is the one git runs, from a path with a space and a quote, never one the path finds")
    void fetchesOverTheSshItIsGiven() throws IOException {
        final Path bin = Files.createDirectories(dir.resolve("bin"));
        final Path asked = dir.resolve("asked");
        final Path found = bin.resolve("ssh");
        Files.writeString(found, "#!/bin/sh\necho found > '" + asked + "'\nexit 255\n");
        Files.setPosixFilePermissions(found, PosixFilePermissions.fromString("rwx------"));
        final Path given = Files.createDirectories(dir.resolve("Open SSH's")).resolve("ssh.exe");
        Files.writeString(given, "#!/bin/sh\necho given \"$@\" > '" + asked + "'\nexit 255\n");
        Files.setPosixFilePermissions(given, PosixFilePermissions.fromString("rwx------"));
        final Map<String, String> environment = new HashMap<>(NO_CONFIG);
        environment.put("PATH", bin + ":" + System.getenv("PATH"));
        final ReviewCache viaSsh =
                new ReviewCache(dir.resolve("ssh"), environment, given.toString());

        assertThatThrownBy(
                        () ->
                                viaSsh.fetch(
                                        viaSsh.repository("m", "p", "r"),
                                        "ssh://example.invalid/x",
                                        null,
                                        "app",
                                        WAITING,
                                        pushed,
                                        trunk()))
                .as("a fetch over an ssh that refuses")
                .isInstanceOf(CacheException.class);
        assertThat(Files.readString(asked))
                .as("which ssh git ran, and what it was given")
                .startsWith("given ")
                .contains("BatchMode=yes");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    @DisplayName(
            "ssh is told never to ask when a remote of the person's is fetched by its name, which says nothing of ssh")
    void sshIsNeverLeftToAskForARemoteByName() throws IOException {
        final Path person = personsRepository();
        git(person, "remote", "add", "far", "git@example.invalid:x.git");
        final Path bin = Files.createDirectories(dir.resolve("bin"));
        final Path asked = dir.resolve("asked");
        final Path ssh = bin.resolve("ssh");
        Files.writeString(ssh, "#!/bin/sh\necho \"$@\" > '" + asked + "'\nexit 255\n");
        Files.setPosixFilePermissions(ssh, PosixFilePermissions.fromString("rwx------"));
        final Map<String, String> environment = new HashMap<>(NO_CONFIG);
        environment.put("PATH", bin + ":" + System.getenv("PATH"));
        final ReviewCache viaSsh = new ReviewCache(dir.resolve("ssh"), environment);

        assertThatThrownBy(() -> viaSsh.fetchRemote(person, "far"))
                .as("a remote fetched over an ssh that refuses")
                .isInstanceOf(CacheException.class)
                .hasMessageContaining("git fetch");
        assertThat(Files.readString(asked)).as("what ssh was given").contains("BatchMode=yes");
    }

    @Test
    @DisplayName(
            "A file of a cache git cannot read is refused, not read as absent, so a review never shows a changed file as added or deleted")
    void aFileOfABrokenCacheIsRefused() {
        assertThatThrownBy(() -> cache.file(dir.resolve("nope.git"), pushed, "notes.txt"))
                .as("a file read from a repository that is not there")
                .isInstanceOf(CacheException.class);
    }

    @Test
    @DisplayName(
            "Two reviews of one push opened at once both read it, as their fetches into one cache never run together")
    void twoReviewsAtOnceBothRead() throws InterruptedException {
        for (int round = 0; round < 8; round++) {
            final Path repository = cache.repository("m", "p", "r" + round);
            final CountDownLatch start = new CountDownLatch(1);
            final List<Throwable> failed = new java.util.concurrent.CopyOnWriteArrayList<>();
            final List<Thread> reviews = new ArrayList<>();
            for (int each = 0; each < 2; each++) {
                reviews.add(
                        Thread.ofPlatform()
                                .start(
                                        () -> {
                                            try {
                                                start.await();
                                                cache.fetch(
                                                        repository,
                                                        mirror.toString(),
                                                        null,
                                                        "app",
                                                        WAITING,
                                                        pushed,
                                                        trunk());
                                            } catch (InterruptedException | RuntimeException ex) {
                                                failed.add(ex);
                                            }
                                        }));
            }
            start.countDown();
            for (final Thread review : reviews) {
                review.join(60_000);
            }

            assertThat(failed).as("the reviews that failed in round " + round).isEmpty();
        }
    }

    private static Map<String, String> silent() {
        final Map<String, String> environment = new HashMap<>(NO_CONFIG);
        environment.put("GIT_SSH_COMMAND", SILENT_SSH);
        return environment;
    }

    private static List<ProcessHandle> silentSsh() {
        return ProcessHandle.current()
                .descendants()
                .filter(process -> process.info().commandLine().orElse("").contains("sleep 600"))
                .toList();
    }

    private static boolean ended() throws InterruptedException {
        for (int tries = 0; tries < 100 && !silentSsh().isEmpty(); tries++) {
            Thread.sleep(100);
        }
        return silentSsh().isEmpty();
    }

    private void write(String path, String text) throws IOException {
        final Path file = work.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    private static String text(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static String git(Path in, String... arguments) throws IOException {
        final List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(arguments));
        final ProcessBuilder builder =
                new ProcessBuilder(command).directory(in.toFile()).redirectErrorStream(true);
        builder.environment().putAll(NO_CONFIG);
        final Process git = builder.start();
        final String out =
                new String(git.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        try {
            if (git.waitFor() != 0) {
                throw new IllegalStateException("git " + command + " failed: " + out);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
        return out;
    }
}

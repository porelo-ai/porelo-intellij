package org.fuin.porelo.intellij.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.intellij.gate.FailureLog;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Fetches a waiting push into a repository of the person's, a clone of the push's upstream, and
 * cleans up after the decision.
 */
class IntoRepositoryTest {

    private static final String REF = "refs/remotes/porelo/app";

    @TempDir Path dir;

    private Mirror mirror;

    private Path upstream;

    private Path person;

    @BeforeEach
    void cloneTheUpstream() throws Exception {
        mirror = new Mirror(dir);
        upstream = dir.resolve("upstream.git");
        person = dir.resolve("person");
        Mirror.git(dir, "clone", "-q", "--bare", mirror.work.toString(), upstream.toString());
        Mirror.git(dir, "clone", "-q", upstream.toString(), person.toString());
    }

    @Test
    @DisabledOnOs(
            value = OS.WINDOWS,
            disabledReason =
                    "A gate's mirror is a path on Linux, never one of a Windows computer; what is fetched is covered by ReviewCacheTest")
    @DisplayName(
            "A push is fetched into the person's repository as porelo/<push>, at the commit shown, and nothing checked out changes")
    void fetchesThePushAsItsOwnRef() throws Exception {
        final String head = Mirror.git(person, "rev-parse", "HEAD");

        new IntoRepository(mirror.caches(), FailureLog.NONE).fetch(mirror.entry(), person);

        assertThat(Mirror.git(person, "rev-parse", REF))
                .as("the push's ref")
                .isEqualTo(mirror.pushed);
        assertThat(Mirror.git(person, "rev-parse", "HEAD"))
                .as("what is checked out")
                .isEqualTo(head);
        assertThat(Mirror.git(person, "status", "--porcelain")).as("the working tree").isEmpty();
    }

    @Test
    @DisabledOnOs(
            value = OS.WINDOWS,
            disabledReason =
                    "A gate's mirror is a path on Linux, never one of a Windows computer; what is fetched is covered by ReviewCacheTest")
    @DisplayName(
            "Work rescued from a removed task is fetched into the person's repository under the name it is listed by")
    void fetchesRescuedWork() throws Exception {
        new IntoRepository(mirror.caches(), FailureLog.NONE).fetch(mirror.rescued(), person);

        assertThat(Mirror.git(person, "rev-parse", "refs/remotes/porelo/app-rescued"))
                .as("the rescued work's ref")
                .isEqualTo(mirror.pushed);
    }

    @Test
    @DisplayName(
            "After an approval the upstream's remote is fetched and the push's ref deleted, so the forwarded commit is there")
    void anApprovalFetchesTheRemoteAndForgetsTheRef() throws Exception {
        final IntoRepository into = new IntoRepository(mirror.caches(), FailureLog.NONE);
        placeThePush();
        // The daemon forwards the commit shown onto the upstream's branch.
        Mirror.git(mirror.work, "push", "-q", upstream.toString(), "task:refs/heads/porelo/app");

        final List<IntoRepository.Failed> failed =
                into.decided(
                        mirror.entry(), List.of(new IntoRepository.Root(person, "origin")), true);

        assertThat(failed).as("the roots that failed").isEmpty();
        assertThat(Mirror.git(person, "rev-parse", "refs/remotes/origin/porelo/app"))
                .as("the forwarded branch, fetched")
                .isEqualTo(mirror.pushed);
        assertThatThrownBy(() -> Mirror.git(person, "rev-parse", "--verify", REF))
                .as("the push's ref, deleted")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("After a rejection the push's ref is deleted and the remote is not fetched")
    void aRejectionOnlyForgetsTheRef() throws Exception {
        final IntoRepository into = new IntoRepository(mirror.caches(), FailureLog.NONE);
        placeThePush();
        Mirror.git(mirror.work, "push", "-q", upstream.toString(), "task:refs/heads/porelo/app");

        final List<IntoRepository.Failed> failed =
                into.decided(
                        mirror.entry(), List.of(new IntoRepository.Root(person, "origin")), false);

        assertThat(failed).as("the roots that failed").isEmpty();
        assertThatThrownBy(() -> Mirror.git(person, "rev-parse", "--verify", REF))
                .as("the push's ref, deleted")
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(
                        () ->
                                Mirror.git(
                                        person,
                                        "rev-parse",
                                        "--verify",
                                        "refs/remotes/origin/porelo/app"))
                .as("the upstream's branch, not fetched")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName(
            "A root that cannot be updated is said with git's words, and the other roots are still updated")
    void aFailedRootDoesNotStopTheOthers() throws Exception {
        final IntoRepository into = new IntoRepository(mirror.caches(), FailureLog.NONE);
        placeThePush();
        final IntoRepository.Root broken = new IntoRepository.Root(person, "nowhere");
        final IntoRepository.Root working = new IntoRepository.Root(person, "origin");

        final List<IntoRepository.Failed> failed =
                into.decided(mirror.entry(), List.of(broken, working), true);

        assertThat(failed)
                .as("the root whose remote is not there")
                .singleElement()
                .satisfies(
                        one -> {
                            assertThat(one.root()).as("which").isSameAs(broken);
                            assertThat(one.words()).as("git's words").contains("nowhere");
                        });
        assertThatThrownBy(() -> Mirror.git(person, "rev-parse", "--verify", REF))
                .as("the push's ref, deleted by the root that worked")
                .isInstanceOf(IllegalStateException.class);
    }

    /** Places the push's ref as {@link IntoRepository#fetch} leaves it, with git itself. */
    private void placeThePush() throws IOException {
        Mirror.git(
                person,
                "fetch",
                "-q",
                mirror.mirror.toString(),
                "+refs/porelo/incoming/app:" + REF);
    }

    @Test
    @DisplayName(
            "After an approval into the checkout nothing is fetched, and the push's ref is deleted")
    void anApprovalIntoTheCheckoutFetchesNothing() throws Exception {
        final IntoRepository into = new IntoRepository(mirror.caches(), FailureLog.NONE);
        placeThePush();
        Mirror.git(mirror.work, "push", "-q", upstream.toString(), "task:refs/heads/porelo/app");

        final List<IntoRepository.Failed> failed =
                into.decided(mirror.entry(), List.of(new IntoRepository.Root(person, null)), true);

        assertThat(failed).as("the roots that failed").isEmpty();
        assertThat(Mirror.git(person, "for-each-ref", "refs/remotes/origin/porelo", REF))
                .as("a branch of the origin fetched, or the push's ref kept")
                .isEmpty();
    }
}

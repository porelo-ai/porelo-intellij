package org.fuin.porelo.intellij.live;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.intellij.cache.ReviewCache;
import org.fuin.porelo.intellij.gate.FailureLog;
import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.gate.NewerPushWaitsException;
import org.fuin.porelo.intellij.gate.Review;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.gate.WaitingReader;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.machine.Tunnel;
import org.fuin.porelo.intellij.usecase.Caches;
import org.fuin.porelo.intellij.usecase.ReadReview;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Lists, opens and rejects a real push that changes a binary file - run alone, as {@code ./gradlew
 * liveTest}, never in the build, and after the tests that only read, since it drops the push.
 *
 * <p>The machine has a task {@code PORELO_LIVE_BINARY_TASK} that pushed one commit, {@code
 * PORELO_LIVE_BINARY_COMMIT}, which changes the binary file {@code PORELO_LIVE_BINARY_FILE}. {@code
 * PORELO_LIVE_HOST}, {@code PORELO_LIVE_SOCKET} and {@code PORELO_LIVE_SSH_CONFIG} reach the
 * machine, as for {@link LiveGateTest}.
 */
@Tag("live")
class LiveRejectTest {

    @TempDir Path dir;

    private static String env(String name) {
        final String value = System.getenv(name);
        assertThat(value).as("the environment variable " + name).isNotBlank();
        return value;
    }

    @Test
    @DisplayName(
            "A real push with a binary file is listed and opened, stays when another commit is rejected, and is gone once its own is")
    void aPushWithABinaryFileIsOpenedAndRejected() {
        final Machine machine =
                Machine.overSsh(
                        "live",
                        env("PORELO_LIVE_HOST"),
                        env("PORELO_LIVE_SOCKET"),
                        Path.of(env("PORELO_LIVE_SSH_CONFIG")));
        final String task = env("PORELO_LIVE_BINARY_TASK");
        final String commit = env("PORELO_LIVE_BINARY_COMMIT");
        final String file = env("PORELO_LIVE_BINARY_FILE");

        try (Tunnel tunnel = Tunnel.raise(machine, dir, List.of("ssh"), LimitFactors.DEFAULT)) {
            final Waiting waiting = waiting(machine, tunnel);
            assertThat(waiting.silent()).as("machines that did not answer").isEmpty();
            final Waiting.Entry entry =
                    waiting.pushes().stream()
                            .filter(push -> push.push().name().equals(task))
                            .findFirst()
                            .orElseThrow(
                                    () ->
                                            new AssertionError(
                                                    "no push of " + task + " in " + waiting));
            assertThat(entry.push().commit()).as("the commit that waits").isEqualTo(commit);

            final ReviewCache cache = new ReviewCache(dir.resolve("cache"), Map.of());
            final ReadReview.Read read =
                    new ReadReview(
                                    any -> LiveGates.opened(tunnel.socket()),
                                    only(cache),
                                    FailureLog.NONE)
                            .read(entry);
            assertThat(read.review().files())
                    .filteredOn(one -> one.path().equals(file))
                    .extracting(Review.File::added)
                    .as("the lines the daemon counts in the binary file")
                    .containsExactly(-1);
            assertThat(read.files())
                    .extracting(side -> side.change().path())
                    .as("the files the review shows")
                    .contains(file);

            try (Gate gate = LiveGates.opened(tunnel.socket())) {
                assertThatThrownBy(
                                () ->
                                        gate.reject(
                                                entry.project(),
                                                entry.repository(),
                                                task,
                                                "0000000000000000000000000000000000000000",
                                                "Another commit"))
                        .as("rejecting a commit that was not shown")
                        .isInstanceOfSatisfying(
                                NewerPushWaitsException.class,
                                newer ->
                                        assertThat(newer.now())
                                                .as("what waits now")
                                                .isEqualTo(commit));
                assertThat(
                                gate.reject(
                                                entry.project(),
                                                entry.repository(),
                                                task,
                                                commit,
                                                "Not this logo")
                                        .told())
                        .as("whether the task was told")
                        .isTrue();
            }
            assertThat(waiting(machine, tunnel).pushes())
                    .extracting(push -> push.push().name())
                    .as("what waits once it was rejected")
                    .doesNotContain(task);
        }
    }

    private static Caches only(ReviewCache cache) {
        return new Caches() {
            @Override
            public ReviewCache of(Machine machine) {
                return cache;
            }

            @Override
            public ReviewCache local() {
                return cache;
            }
        };
    }

    private static Waiting waiting(Machine machine, Tunnel tunnel) {
        return WaitingReader.read(List.of(machine), any -> LiveGates.opened(tunnel.socket()));
    }
}

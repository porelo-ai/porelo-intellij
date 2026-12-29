package org.fuin.porelo.intellij.live;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.intellij.cache.ReviewCache;
import org.fuin.porelo.intellij.gate.FailureLog;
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
 * Reads pushes from several branches on a real daemon, which only reads them - run alone, as {@code
 * ./gradlew liveTest}, never in the build.
 *
 * <p>The machine is the one {@link LiveGateTest} names. {@code PORELO_LIVE_BASE_TASKS} names the
 * tasks that each have a push waiting, apart by commas: one from the default branch, one from
 * another branch, one that sets a file of that branch back, one started on landed work, or whatever
 * else is to be compared with a base of its own.
 */
@Tag("live")
class LiveBaseTest {

    @TempDir Path dir;

    private static String env(String name) {
        final String value = System.getenv(name);
        assertThat(value).as("the environment variable " + name).isNotBlank();
        return value;
    }

    @Test
    @DisplayName(
            "Each push shows exactly the files the daemon ranks, compared with the branch it names, and its threads are read")
    void readsEachPushAgainstTheDaemonsBase() {
        final Machine machine =
                Machine.overSsh(
                        "live",
                        env("PORELO_LIVE_HOST"),
                        env("PORELO_LIVE_SOCKET"),
                        Path.of(env("PORELO_LIVE_SSH_CONFIG")));
        try (Tunnel tunnel = Tunnel.raise(machine, dir, List.of("ssh"), LimitFactors.DEFAULT)) {
            final ReviewCache cache = new ReviewCache(dir.resolve("cache"), Map.of());
            final List<Waiting.Entry> waiting = waiting(machine, tunnel).pushes();
            assertThat(env("PORELO_LIVE_BASE_TASKS").split(","))
                    .as("the tasks named")
                    .allSatisfy(
                            task -> {
                                final Waiting.Entry entry =
                                        waiting.stream()
                                                .filter(one -> one.push().name().equals(task))
                                                .findFirst()
                                                .orElseThrow();
                                final ReadReview.Read read =
                                        new ReadReview(
                                                        any -> LiveGates.opened(tunnel.socket()),
                                                        only(cache),
                                                        FailureLog.NONE)
                                                .read(entry);
                                System.out.println(
                                        "    LIVE "
                                                + task
                                                + " against "
                                                + read.changes().branch()
                                                + " "
                                                + read.changes().base()
                                                + " of "
                                                + read.review().base()
                                                + ": "
                                                + read.files().stream()
                                                        .map(file -> file.change().path())
                                                        .toList()
                                                + ", threads placed "
                                                + read.threads().lines().keySet());
                                assertThat(read.files())
                                        .extracting(file -> file.change().path())
                                        .as("the files of " + task)
                                        .isNotEmpty()
                                        .containsExactlyElementsOf(
                                                read.review().files().stream()
                                                        .map(Review.File::path)
                                                        .toList());
                                assertThat(read.changes().branch())
                                        .as("the branch of " + task)
                                        .isEqualTo(read.review().baseBranch());
                                assertThat(read.unread())
                                        .as("why the threads of " + task + " were not read")
                                        .isNull();
                            });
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

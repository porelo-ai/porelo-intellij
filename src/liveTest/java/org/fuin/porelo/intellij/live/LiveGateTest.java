package org.fuin.porelo.intellij.live;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.gate.MovedSinceReviewException;
import org.fuin.porelo.intellij.gate.Review;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.gate.WaitingReader;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.machine.Tunnel;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs the plugin's client against a real daemon on a machine somebody keeps, through a real ssh
 * tunnel - run alone, as {@code ./gradlew liveTest}, never in the build.
 *
 * <p>The machine has a task {@code PORELO_LIVE_TASK} that pushed one commit, {@code
 * PORELO_LIVE_COMMIT}, changing at least one file the daemon ranks as far-reaching - a workflow, a
 * build file or IDE settings - and one that it does not. {@code PORELO_LIVE_HOST} is ssh's target,
 * {@code PORELO_LIVE_SOCKET} the daemon's socket there, and {@code PORELO_LIVE_SSH_CONFIG} the ssh
 * configuration that reaches it. {@code PORELO_LIVE_LIMITS}, when set, is the limits line the
 * daemon's {@code config.yml} gives. {@code PORELO_LIVE_FILES}, when set, is how many files the
 * push changes: a push of more files than one message holds proves that a review read in pages
 * comes out whole.
 */
@Tag("live")
class LiveGateTest {

    @TempDir Path runtime;

    private static String env(String name) {
        final String value = System.getenv(name);
        assertThat(value).as("the environment variable " + name).isNotBlank();
        return value;
    }

    @Test
    @DisplayName(
            "What a real task pushed is seen through the tunnel, ranked, and a stale commit is not approved")
    void readsARealGate() {
        final Machine machine =
                Machine.overSsh(
                        "live",
                        env("PORELO_LIVE_HOST"),
                        env("PORELO_LIVE_SOCKET"),
                        Path.of(env("PORELO_LIVE_SSH_CONFIG")));
        final String task = env("PORELO_LIVE_TASK");
        final String commit = env("PORELO_LIVE_COMMIT");

        try (Tunnel tunnel = Tunnel.raise(machine, runtime, List.of("ssh"), LimitFactors.DEFAULT)) {
            final Waiting waiting =
                    WaitingReader.read(List.of(machine), any -> LiveGates.opened(tunnel.socket()));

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
            assertThat(entry.farReaching()).as("far-reaching files").isPositive();
            assertThat(entry.push().protection().runtime())
                    .as("the runtime the daemon recorded when the push arrived")
                    .isNotNull();

            try (Gate gate = LiveGates.opened(tunnel.socket())) {
                final String limits = System.getenv("PORELO_LIVE_LIMITS");
                assertThat(gate.limits())
                        .as("the factors the daemon's config.yml sets, all 1.0 when it sets none")
                        .isEqualTo(
                                limits == null ? LimitFactors.DEFAULT : LimitFactors.parse(limits));
                final Review review =
                        gate.review(entry.project(), entry.repository(), task, commit);
                assertThat(review.files())
                        .as("what it changes")
                        .hasSizeGreaterThan(entry.farReaching());
                final String files = System.getenv("PORELO_LIVE_FILES");
                if (files != null) {
                    assertThat(review.files())
                            .as("every file of a review read in pages")
                            .hasSize(Integer.parseInt(files));
                }
                assertThat(review.files().getFirst().farReaching())
                        .as("whether a far-reaching file comes first")
                        .isTrue();

                assertThatThrownBy(
                                () ->
                                        gate.approve(
                                                entry.project(),
                                                entry.repository(),
                                                task,
                                                // main may be checked out where the work goes,
                                                // which is refused before the commit.
                                                "porelo/" + task + "-unshown",
                                                "0000000000000000000000000000000000000000"))
                        .as("approving a commit that was not shown")
                        .isInstanceOfSatisfying(
                                MovedSinceReviewException.class,
                                moved ->
                                        assertThat(moved.now())
                                                .as("what waits now")
                                                .isEqualTo(commit));
            }
        }
    }
}

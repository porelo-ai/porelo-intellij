package org.fuin.porelo.intellij.live;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.fuin.porelo.intellij.gate.FailureLog;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.gate.WaitingReader;
import org.fuin.porelo.intellij.gate.WorkTarget;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.machine.Tunnel;
import org.fuin.porelo.intellij.usecase.Decide;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Approves a real push of a task started in a checkout, so the work comes into that checkout - run
 * alone, as {@code ./gradlew liveTest}, never in the build.
 *
 * <p>The machine named as for {@link LiveGateTest} has a checkout {@code PORELO_LIVE_CHECKOUT},
 * whose {@code origin} is a bare repository on the same machine and whose checked-out branch is not
 * the task's, and a task {@code PORELO_LIVE_CHECKOUT_TASK} started there, with a branch named or
 * not, that pushed one commit. The test checks the task's branch out and back again and approves
 * the push, so it is set up anew for each run.
 */
@Tag("live")
class LiveCheckoutTest {

    @TempDir Path runtime;

    private static String env(String name) {
        final String value = System.getenv(name);
        assertThat(value).as("the environment variable " + name).isNotBlank();
        return value;
    }

    @Test
    @DisplayName(
            "Work of a task started in a checkout is refused while its branch is checked out, then comes into the checkout on the branch the daemon named, with nothing pushed and nothing checked out changed")
    void approvedWorkComesIntoTheCheckout() throws Exception {
        final Machine machine =
                Machine.overSsh(
                        "live",
                        env("PORELO_LIVE_HOST"),
                        env("PORELO_LIVE_SOCKET"),
                        Path.of(env("PORELO_LIVE_SSH_CONFIG")));
        final String task = env("PORELO_LIVE_CHECKOUT_TASK");
        final String checkout = env("PORELO_LIVE_CHECKOUT");

        try (Tunnel tunnel = Tunnel.raise(machine, runtime, List.of("ssh"), LimitFactors.DEFAULT)) {
            final Waiting.Entry entry =
                    WaitingReader.read(List.of(machine), any -> LiveGates.opened(tunnel.socket()))
                            .pushes()
                            .stream()
                            .filter(push -> push.push().name().equals(task))
                            .findFirst()
                            .orElseThrow(() -> new AssertionError("no push of " + task));
            final WorkTarget target = entry.push().target();
            assertThat(target).as("where the push goes").isNotNull();
            assertThat(target.kind()).as("its kind").isEqualTo(WorkTarget.Kind.CHECKOUT);
            assertThat(target.address()).as("its checkout").isEqualTo(checkout);
            assertThat(entry.checkout(path -> true))
                    .as("the checkout as one of this computer's, for a machine over ssh")
                    .isNull();
            final Decide decide =
                    new Decide(any -> LiveGates.opened(tunnel.socket()), FailureLog.NONE);
            final String before = git("symbolic-ref", "--short", "HEAD");
            final String head = git("rev-parse", "HEAD");
            final String origin = git("ls-remote", "origin");

            git("switch", "-q", "-c", target.branch());
            final Decide.Approval refused = decide.approve(entry, "");
            assertThat(refused)
                    .as("an approval while the branch is checked out")
                    .isInstanceOfSatisfying(
                            Decide.BranchTaken.class,
                            taken -> {
                                assertThat(taken.words())
                                        .as("the refusal, in words")
                                        .startsWith(
                                                target.branch()
                                                        + " is checked out in "
                                                        + checkout
                                                        + ".");
                                assertThat(taken.next())
                                        .as("the branch offered again")
                                        .isEqualTo(target.branch());
                            });
            assertThat(git("rev-parse", target.branch())).as("the branch, kept").isEqualTo(head);
            git("switch", "-q", before);
            git("branch", "-q", "-D", target.branch());

            assertThat(decide.approve(entry, ""))
                    .as("the approval that names no branch, onto the branch the daemon named")
                    .isEqualTo(new Decide.Forwarded(task, target.branch(), null, null));

            assertThat(git("rev-parse", "refs/heads/" + target.branch()))
                    .as("the branch in the checkout")
                    .isEqualTo(entry.push().commit());
            assertThat(git("symbolic-ref", "--short", "HEAD"))
                    .as("the branch checked out")
                    .isEqualTo(before);
            assertThat(git("rev-parse", "HEAD")).as("its commit").isEqualTo(head);
            assertThat(git("status", "--porcelain")).as("the checkout's files").isEmpty();
            assertThat(git("ls-remote", "origin")).as("the origin's refs").isEqualTo(origin);
        }
    }

    /** Runs git in the checkout on the machine, whose shell reads each word as text alone. */
    private static String git(String... words) throws IOException, InterruptedException {
        final Process git =
                new ProcessBuilder(
                                "ssh",
                                "-F",
                                env("PORELO_LIVE_SSH_CONFIG"),
                                env("PORELO_LIVE_HOST"),
                                Stream.concat(
                                                Stream.of("git", "-C", env("PORELO_LIVE_CHECKOUT")),
                                                Stream.of(words))
                                        .map(word -> "'" + word.replace("'", "'\\''") + "'")
                                        .collect(Collectors.joining(" ")))
                        .redirectErrorStream(true)
                        .start();
        final String said =
                new String(git.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        assertThat(git.waitFor()).as("git " + List.of(words) + ": " + said).isZero();
        return said;
    }
}

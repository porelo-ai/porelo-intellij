package org.fuin.porelo.intellij.live;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.intellij.gate.FailureLog;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.gate.WaitingReader;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.machine.Tunnel;
import org.fuin.porelo.intellij.usecase.Decide;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Approves a push through the use case onto branches that already hold other work, against a real
 * daemon on a machine somebody keeps, through a real ssh tunnel - run alone, as {@code ./gradlew
 * liveTest}, never in the build. It forwards the push.
 *
 * <p>The machine has a task {@code PORELO_LIVE_TASK} whose push {@code PORELO_LIVE_COMMIT} waits,
 * and its upstream holds {@code porelo/<task>} with work the push did not grow from, possibly
 * {@code -2} and on too; {@code PORELO_LIVE_FREE_BRANCH} names the first free one, which the push
 * ends on. {@code PORELO_LIVE_HOST}, {@code PORELO_LIVE_SOCKET} and {@code PORELO_LIVE_SSH_CONFIG}
 * reach the machine, as for {@link LiveGateTest}.
 */
@Tag("live")
class LiveTakenBranchTest {

    @TempDir Path runtime;

    private static String env(String name) {
        final String value = System.getenv(name);
        assertThat(value).as("the environment variable " + name).isNotBlank();
        return value;
    }

    @Test
    @DisplayName(
            "A taken branch is refused in words with the next name, and the push goes onto the first free one")
    void aTakenBranchIsSaidAndTheNextNameTaken() {
        final Machine machine =
                Machine.overSsh(
                        "live",
                        env("PORELO_LIVE_HOST"),
                        env("PORELO_LIVE_SOCKET"),
                        Path.of(env("PORELO_LIVE_SSH_CONFIG")));
        final String task = env("PORELO_LIVE_TASK");
        final String commit = env("PORELO_LIVE_COMMIT");
        final String free = env("PORELO_LIVE_FREE_BRANCH");

        try (Tunnel tunnel = Tunnel.raise(machine, runtime, List.of("ssh"), LimitFactors.DEFAULT)) {
            final Waiting.Entry entry =
                    WaitingReader.read(List.of(machine), any -> LiveGates.opened(tunnel.socket()))
                            .pushes()
                            .stream()
                            .filter(push -> push.push().name().equals(task))
                            .findFirst()
                            .orElseThrow(() -> new AssertionError("no push of " + task));
            assertThat(entry.push().commit()).as("the commit that waits").isEqualTo(commit);
            final Decide decide =
                    new Decide(any -> LiveGates.opened(tunnel.socket()), FailureLog.NONE);
            final List<String> refused = new ArrayList<>();
            String branch = "porelo/" + task;
            Decide.Approval forwarded = null;
            for (int tries = 0; tries < 5 && forwarded == null; tries++) {
                final Decide.Approval approval = decide.approve(entry, branch);
                if (approval instanceof Decide.BranchTaken taken) {
                    refused.add(taken.words());
                    branch = taken.next();
                } else {
                    forwarded = approval;
                }
            }

            assertThat(refused)
                    .as("the refusals, in words")
                    .isNotEmpty()
                    .allSatisfy(
                            said ->
                                    assertThat(said)
                                            .matches(
                                                    "porelo/"
                                                            + task
                                                            + "(-[0-9]+)? already holds [0-9a-f]+, from earlier work\\. Nothing was"
                                                            + " forwarded\\."));
            assertThat(forwarded)
                    .as("what was forwarded, and where, with its end kept")
                    .isEqualTo(new Decide.Forwarded(task, free, null, null));
        }
    }
}

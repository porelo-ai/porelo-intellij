package org.fuin.porelo.intellij.live;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.intellij.gate.Approved;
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
 * Approves a push whose work goes to its task's sources alone, against a real daemon on a machine
 * somebody keeps, through a real ssh tunnel - run alone, as {@code ./gradlew liveTest}, never in
 * the build. It releases the push, so the task is set up anew for each run.
 *
 * <p>The machine has a task {@code PORELO_LIVE_SOURCES_TASK} first started from two addresses into
 * the directories {@code api} and {@code web}, whose waiting push changes {@code api} and {@code
 * OUTSIDE.md} and nothing in {@code web}. {@code PORELO_LIVE_HOST}, {@code PORELO_LIVE_SOCKET} and
 * {@code PORELO_LIVE_SSH_CONFIG} reach the machine, as for {@link LiveGateTest}.
 */
@Tag("live")
class LiveSourcesTest {

    @TempDir Path runtime;

    private static String env(String name) {
        final String value = System.getenv(name);
        assertThat(value).as("the environment variable " + name).isNotBlank();
        return value;
    }

    @Test
    @DisplayName(
            "A push released to its sources names each of them and the file left out, and waits no more")
    void aPushIsReleasedToItsSources() {
        final Machine machine =
                Machine.overSsh(
                        "live",
                        env("PORELO_LIVE_HOST"),
                        env("PORELO_LIVE_SOCKET"),
                        Path.of(env("PORELO_LIVE_SSH_CONFIG")));
        final String task = env("PORELO_LIVE_SOURCES_TASK");

        try (Tunnel tunnel = Tunnel.raise(machine, runtime, List.of("ssh"), LimitFactors.DEFAULT)) {
            final Waiting.Entry entry =
                    WaitingReader.read(List.of(machine), any -> LiveGates.opened(tunnel.socket()))
                            .pushes()
                            .stream()
                            .filter(push -> push.push().name().equals(task))
                            .findFirst()
                            .orElseThrow(() -> new AssertionError("no push of " + task));

            final Decide.Approval approval =
                    new Decide(any -> LiveGates.opened(tunnel.socket()), FailureLog.NONE)
                            .approve(entry, "porelo/" + task);

            assertThat(approval).isInstanceOf(Decide.Released.class);
            final Decide.Released released = (Decide.Released) approval;
            assertThat(released.sources())
                    .extracting(Approved.Source::directory, Approved.Source::pushed)
                    .as("what each source got")
                    .containsExactlyInAnyOrder(tuple("api", true), tuple("web", false));
            assertThat(released.outside())
                    .as("the files no repository got")
                    .containsExactly("OUTSIDE.md");
            assertThat(released.endUnkept()).as("why the push's end was not kept").isNull();
            assertThat(
                            WaitingReader.read(
                                            List.of(machine),
                                            any -> LiveGates.opened(tunnel.socket()))
                                    .now(entry))
                    .as("the push once it was released")
                    .isEqualTo(new Waiting.Now.Gone());
        }
    }
}

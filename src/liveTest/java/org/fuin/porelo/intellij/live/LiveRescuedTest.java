package org.fuin.porelo.intellij.live;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.intellij.cache.ReviewCache;
import org.fuin.porelo.intellij.gate.FailureLog;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.gate.WaitingReader;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.machine.Tunnel;
import org.fuin.porelo.intellij.usecase.Caches;
import org.fuin.porelo.intellij.usecase.Decide;
import org.fuin.porelo.intellij.usecase.IntoRepository;
import org.fuin.porelo.intellij.usecase.ReadReview;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;

/**
 * Opens, fetches and decides work rescued from removed tasks on a real daemon - run alone, as
 * {@code ./gradlew liveTest}, never in the build.
 *
 * <p>The machine is the one {@code LiveGateTest} names. {@code PORELO_LIVE_RESCUED_TASK} and {@code
 * PORELO_LIVE_RESCUED_REJECT_TASK} are two tasks started in a checkout that each committed one file
 * without pushing it and were removed with {@code porelo task remove --rescue}. The first one's
 * work is approved into the checkout and the second one's rejected, so both are set up anew for
 * each run; the order only keeps the first one waiting until it was read.
 */
@Tag("live")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class LiveRescuedTest {

    @TempDir Path dir;

    private Machine machine;

    private Tunnel tunnel;

    private static String env(String name) {
        final String value = System.getenv(name);
        assertThat(value).as("the environment variable " + name).isNotBlank();
        return value;
    }

    @BeforeEach
    void raise() {
        machine =
                Machine.overSsh(
                        "live",
                        env("PORELO_LIVE_HOST"),
                        env("PORELO_LIVE_SOCKET"),
                        Path.of(env("PORELO_LIVE_SSH_CONFIG")));
        tunnel = Tunnel.raise(machine, dir, List.of("ssh"), LimitFactors.DEFAULT);
    }

    @AfterEach
    void end() {
        tunnel.close();
    }

    @Test
    @Order(1)
    @DisplayName("Rescued work opens in the review with the file its task left")
    void opens() {
        final ReadReview.Read read =
                new ReadReview(any -> LiveGates.opened(tunnel.socket()), caches(), FailureLog.NONE)
                        .read(rescued("PORELO_LIVE_RESCUED_TASK"));

        assertThat(read.files())
                .extracting(side -> side.change().path())
                .as("the files the review shows")
                .containsExactlyElementsOf(
                        read.review().files().stream().map(file -> file.path()).toList())
                .hasSize(1);
        assertThat(read.unread()).as("why its threads could not be read").isNull();
    }

    @Test
    @Order(2)
    @DisplayName("Rescued work is fetched into a repository of the person's")
    void isFetchedIntoAProject() throws Exception {
        final Waiting.Entry entry = rescued("PORELO_LIVE_RESCUED_TASK");
        final Path person = dir.resolve("person");
        git(dir, "init", "-q", person.toString());

        new IntoRepository(caches(), FailureLog.NONE).fetch(entry, person);

        assertThat(git(person, "rev-parse", "refs/remotes/porelo/" + entry.push().name()))
                .as("the push's ref")
                .isEqualTo(entry.push().commit());
    }

    @Test
    @Order(3)
    @DisplayName("Rescued work is approved and waits no longer")
    void isApproved() {
        final Waiting.Entry entry = rescued("PORELO_LIVE_RESCUED_TASK");

        assertThat(decide().approve(entry, ""))
                .as("what the approval came to")
                .isInstanceOf(Decide.Forwarded.class);

        assertThat(names()).as("what waits").doesNotContain(entry.push().name());
    }

    @Test
    @Order(4)
    @DisplayName("Rescued work is rejected and waits no longer")
    void isRejected() {
        final Waiting.Entry entry = rescued("PORELO_LIVE_RESCUED_REJECT_TASK");

        assertThat(decide().reject(entry, "Not needed"))
                .as("what the rejection came to")
                .isInstanceOf(Decide.Dropped.class);

        assertThat(names()).as("what waits").doesNotContain(entry.push().name());
    }

    private Decide decide() {
        return new Decide(any -> LiveGates.opened(tunnel.socket()), FailureLog.NONE);
    }

    private Waiting waiting() {
        return WaitingReader.read(List.of(machine), any -> LiveGates.opened(tunnel.socket()));
    }

    private List<String> names() {
        final Waiting waiting = waiting();
        assertThat(waiting.silent()).as("machines that did not answer").isEmpty();
        return waiting.pushes().stream().map(push -> push.push().name()).toList();
    }

    private Waiting.Entry rescued(String variable) {
        final String name = env(variable) + "-rescued";
        final Waiting waiting = waiting();
        return waiting.pushes().stream()
                .filter(push -> push.push().name().equals(name))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no push " + name + " in " + waiting));
    }

    private Caches caches() {
        final ReviewCache cache = new ReviewCache(dir.resolve("cache"), Map.of());
        return new Caches() {
            @Override
            public ReviewCache of(Machine asked) {
                return cache;
            }

            @Override
            public ReviewCache local() {
                return cache;
            }
        };
    }

    private static String git(Path in, String... arguments)
            throws IOException, InterruptedException {
        final java.util.ArrayList<String> command = new java.util.ArrayList<>(List.of("git"));
        command.addAll(List.of(arguments));
        final ProcessBuilder builder =
                new ProcessBuilder(command).directory(in.toFile()).redirectErrorStream(true);
        builder.environment().put("GIT_CONFIG_GLOBAL", "/dev/null");
        final Process git = builder.start();
        final String out = new String(git.getInputStream().readAllBytes()).strip();
        assertThat(git.waitFor()).as(command + " said " + out).isZero();
        return out;
    }
}

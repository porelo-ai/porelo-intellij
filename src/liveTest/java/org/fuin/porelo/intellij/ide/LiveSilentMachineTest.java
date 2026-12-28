package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.machine.Machines;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Watches two real machines while the daemon of one is stopped and started - run alone, as {@code
 * ./gradlew liveTest}, never in the build.
 *
 * <p>The first is the machine {@code LiveGateTest} names. {@code PORELO_LIVE_SECOND_HOST} and
 * {@code PORELO_LIVE_SECOND_SOCKET} name the second, a host of the same {@code
 * PORELO_LIVE_SSH_CONFIG}, whose daemon runs as the user service {@code porelod} and is this test's
 * to stop.
 */
@Tag("live")
class LiveSilentMachineTest {

    @TempDir Path dir;

    private PoreloWatch watch;

    private static String env(String name) {
        final String value = System.getenv(name);
        assertThat(value).as("the environment variable " + name).isNotBlank();
        return value;
    }

    @AfterEach
    void startAgain() throws Exception {
        if (watch != null) {
            watch.dispose();
        }
        daemon("start");
    }

    @Test
    @DisplayName(
            "An ordinary restart pauses no machine; a daemon that stays away is paused while the other machine is still read, and its machine comes back by itself")
    void aStoppedDaemonIsPausedAndComesBack() throws Exception {
        final Machines machines = listed();
        watch = new PoreloWatch(() -> machines);
        watch.start();
        final long began = System.nanoTime();
        until(() -> answers("one") && answers("two"), Duration.ofSeconds(60), "both read");
        say("both read after", began);

        final long restarted = System.nanoTime();
        daemon("restart");
        say("the restart command took", restarted);
        while (System.nanoTime() - restarted < Duration.ofSeconds(40).toNanos()) {
            assertThat(state("two")).as("after an ordinary restart").isNotEqualTo("PAUSED");
            Thread.sleep(100);
        }
        until(() -> answers("two"), Duration.ofSeconds(60), "the restarted machine");

        final long stopped = System.nanoTime();
        daemon("stop");
        // The reads of a person who looks: more often than the minute's.
        while (!state("two").equals("PAUSED")) {
            assertThat(System.nanoTime() - stopped)
                    .as("nanoseconds until it is paused")
                    .isLessThan(Duration.ofMinutes(6).toNanos());
            watch.readNow();
            Thread.sleep(2000);
        }
        say("paused after", stopped);
        assertThat(answers("one")).as("whether the other machine is read").isTrue();
        final var read = watch.last().at();
        watch.readNow();
        until(
                () -> !watch.last().at().equals(read) && answers("one"),
                Duration.ofSeconds(20),
                "the other machine read again meanwhile");

        final long started = System.nanoTime();
        daemon("start");
        until(() -> answers("two"), Duration.ofMinutes(4), "the machine back by itself");
        say("back by itself after", started);
    }

    private static void say(String what, long since) {
        System.out.println(
                "LIVE "
                        + what
                        + " "
                        + Duration.ofNanos(System.nanoTime() - since).toMillis()
                        + " ms");
    }

    private boolean answers(String machine) {
        return watch.last().waiting().asked().contains(machine) && state(machine).isEmpty();
    }

    private String state(String machine) {
        return watch.last().waiting().silent().stream()
                .filter(one -> one.machine().equals(machine))
                .map(Waiting.Silent::state)
                .map(Enum::name)
                .findFirst()
                .orElse("");
    }

    private Machines listed() throws IOException {
        final Path folder = dir.resolve("config/porelo-connections");
        Files.createDirectories(folder.resolve("ssh"));
        final String first = env("PORELO_LIVE_HOST");
        final String second = env("PORELO_LIVE_SECOND_HOST");
        final String ssh = Files.readString(Path.of(env("PORELO_LIVE_SSH_CONFIG")));
        Files.writeString(folder.resolve("ssh").resolve(first + ".conf"), ssh);
        Files.writeString(folder.resolve("ssh").resolve(second + ".conf"), ssh);
        Files.writeString(
                folder.resolve("connections.json"),
                """
                {"version": 1, "connections": [
                  {"name": "one", "kind": "host", "host": "%s", "remoteSocket": "%s"},
                  {"name": "two", "kind": "host", "host": "%s", "remoteSocket": "%s"}
                ]}
                """
                        .formatted(
                                first,
                                env("PORELO_LIVE_SOCKET"),
                                second,
                                env("PORELO_LIVE_SECOND_SOCKET")));
        return new Machines(
                Map.of(
                        "XDG_CONFIG_HOME",
                        dir.resolve("config").toString(),
                        "XDG_RUNTIME_DIR",
                        dir.resolve("run").toString()),
                dir.resolve("home"));
    }

    private static void daemon(String verb) throws IOException, InterruptedException {
        final Process ssh =
                new ProcessBuilder(
                                List.of(
                                        "ssh",
                                        "-F",
                                        env("PORELO_LIVE_SSH_CONFIG"),
                                        env("PORELO_LIVE_SECOND_HOST"),
                                        "systemctl --user " + verb + " porelod"))
                        .redirectErrorStream(true)
                        .start();
        final String said = new String(ssh.getInputStream().readAllBytes());
        assertThat(ssh.waitFor()).as(verb + " of the daemon, which said: " + said).isZero();
    }

    private static void until(BooleanSupplier done, Duration limit, String what)
            throws InterruptedException {
        final long end = System.nanoTime() + limit.toNanos();
        while (!done.getAsBoolean()) {
            assertThat(System.nanoTime()).as("waiting for " + what).isLessThan(end);
            Thread.sleep(20);
        }
    }
}

package org.fuin.porelo.intellij.cache;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Ends git the way git can clean up after itself: it removes its lock files when asked to stop, but
 * not when killed outright, and a lock left behind refuses every later write of its ref.
 */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason = "Windows ends a process one way only, so there is no asking first")
class GitProcessTest {

    @TempDir Path dir;

    @Test
    @DisplayName("An interrupted git is asked to stop first, so it can remove its lock files")
    void anInterruptedGitIsAskedToStop() throws Exception {
        final Path stopped = dir.resolve("stopped");

        final Thread running =
                runUntilInterrupted("trap 'echo marker > \"" + stopped + "\"; exit 0' TERM");

        assertThat(running.isAlive()).as("whether the run still goes on").isFalse();
        assertThat(stopped).as("what the stand-in did when asked to stop").exists();
    }

    @Test
    @DisplayName("A git that does not stop when asked is ended all the same, within seconds")
    void aGitThatDoesNotStopIsEnded() throws Exception {
        final long before = System.nanoTime();

        final Thread running = runUntilInterrupted("trap '' TERM");

        assertThat(running.isAlive()).as("whether the run still goes on").isFalse();
        assertThat(Duration.ofNanos(System.nanoTime() - before))
                .as("how long ending it took")
                .isLessThan(Duration.ofSeconds(10));
        final long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (standIn().map(ProcessHandle::isAlive).orElse(false)
                && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertThat(standIn().map(ProcessHandle::isAlive))
                .as("whether the stand-in that ignored the ask still runs")
                .isNotEqualTo(Optional.of(true));
    }

    // A stand-in a failed test left running is ended by its own id, never by its name.
    @AfterEach
    void endTheStandIn() throws IOException {
        standIn().ifPresent(ProcessHandle::destroyForcibly);
    }

    private Optional<ProcessHandle> standIn() throws IOException {
        final Path pid = dir.resolve("pid");
        return Files.exists(pid)
                ? ProcessHandle.of(Long.parseLong(Files.readString(pid).strip()))
                : Optional.empty();
    }

    /**
     * Runs a stand-in for git that sets the trap given, writes its process id, says it is up and
     * then waits, interrupts the run once it is up, and returns the run's thread after it ended or
     * 15 s passed. The stand-in's {@code sleep} is asked to stop too, so a trap runs at once.
     */
    private Thread runUntilInterrupted(String trap) throws Exception {
        final Path up = dir.resolve("up");
        final ProcessBuilder standIn =
                new ProcessBuilder(
                        "sh",
                        "-c",
                        trap
                                + "; echo $$ > \""
                                + dir.resolve("pid")
                                + "\"; echo marker > \""
                                + up
                                + "\"; while :; do sleep 1; done");
        final AtomicReference<Throwable> thrown = new AtomicReference<>();
        final Thread running =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try {
                                        new GitProcess(Duration.ofSeconds(120))
                                                .run(standIn, null, "stand-in");
                                    } catch (RuntimeException ex) {
                                        thrown.set(ex);
                                    }
                                });
        final long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!Files.exists(up)) {
            assertThat(System.nanoTime()).as("whether the stand-in came up").isLessThan(deadline);
            Thread.sleep(50);
        }

        running.interrupt();
        running.join(15_000);

        assertThat(thrown.get())
                .as("what the run threw")
                .isInstanceOf(CacheException.class)
                .hasMessageContaining("Interrupted");
        return running;
    }
}

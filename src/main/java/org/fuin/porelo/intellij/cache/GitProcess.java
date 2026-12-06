package org.fuin.porelo.intellij.cache;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;

/** Holds the time limit and process handling for git commands, including their input and output. */
final class GitProcess {

    private static final Duration ASKED = Duration.ofSeconds(2);

    private final Duration timeout;

    GitProcess(Duration timeout) {
        this.timeout = timeout;
    }

    Result run(ProcessBuilder builder, byte @Nullable [] input, String... arguments) {
        final Process git;
        try {
            git = builder.start();
        } catch (IOException ex) {
            throw new CacheException("Cannot run git: " + ex.getMessage(), ex);
        }
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final ByteArrayOutputStream error = new ByteArrayOutputStream();
        final AtomicReference<@Nullable IOException> unread = new AtomicReference<>();
        // Every stream on a thread of its own, so the wait below is what bounds git, not a read.
        final Thread output =
                Thread.ofVirtual().start(() -> copy(git.getInputStream(), out, unread));
        final Thread errors =
                Thread.ofVirtual()
                        .start(() -> copy(git.getErrorStream(), error, new AtomicReference<>()));
        Thread.ofVirtual().start(() -> give(git, input));
        try {
            if (!git.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                end(git);
                throw new CacheException(
                        "git "
                                + String.join(" ", arguments)
                                + " did not end within "
                                + timeout.toSeconds()
                                + " s");
            }
            output.join(timeout.toMillis());
            errors.join(timeout.toMillis());
        } catch (InterruptedException ex) {
            end(git);
            Thread.currentThread().interrupt();
            throw new CacheException("Interrupted while git ran", ex);
        }
        final IOException lost = unread.get();
        if (lost != null) {
            throw new CacheException("Cannot read what git said: " + lost.getMessage(), lost);
        }
        return new Result(
                git.exitValue(), out.toByteArray(), error.toString(StandardCharsets.UTF_8));
    }

    static CacheException failed(String[] arguments, Result result) {
        return new CacheException(
                "git "
                        + String.join(" ", arguments)
                        + " ended with "
                        + result.exit()
                        + ": "
                        + result.error().strip());
    }

    /**
     * Ends git and what it started, such as ssh, which would otherwise outlive it. Each is asked to
     * stop first, so git removes the lock files it holds; a kill would leave them and refuse every
     * later write of those refs. What has not stopped after {@link #ASKED} is killed.
     */
    private static void end(Process git) {
        final List<ProcessHandle> started = git.descendants().toList();
        started.forEach(ProcessHandle::destroy);
        git.destroy();
        try {
            git.waitFor(ASKED.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        started.forEach(ProcessHandle::destroyForcibly);
        git.descendants().forEach(ProcessHandle::destroyForcibly);
        git.destroyForcibly();
    }

    private static void give(Process git, byte @Nullable [] input) {
        // Closed when given, or at once: there is nothing else to give, and no /dev/null on
        // Windows. A git that ended first says why in its exit, so a write it refused is no news.
        try (var to = git.getOutputStream()) {
            if (input != null) {
                to.write(input);
            }
        } catch (IOException ex) {
            // See above.
        }
    }

    private static void copy(
            InputStream from,
            ByteArrayOutputStream to,
            AtomicReference<@Nullable IOException> lost) {
        try (from) {
            from.transferTo(to);
        } catch (IOException ex) {
            lost.set(ex);
        }
    }

    record Result(int exit, byte[] bytes, String error) {

        String text() {
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }
}

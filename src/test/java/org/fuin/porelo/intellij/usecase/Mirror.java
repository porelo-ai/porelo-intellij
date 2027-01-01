package org.fuin.porelo.intellij.usecase;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.intellij.cache.ReviewCache;
import org.fuin.porelo.intellij.gate.PendingPush;
import org.fuin.porelo.intellij.gate.Protection;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.machine.Machine;

/**
 * A gate's bare mirror on this computer, built as a gate's is: its source's branch {@code trunk}
 * under {@code refs/heads}, and the waiting push {@code app} under {@code refs/porelo/incoming},
 * which changes {@code notes.txt} and adds {@code src/A.java}. git runs with nothing of this
 * machine's configuration.
 */
final class Mirror {

    static final Map<String, String> NO_CONFIG =
            Map.of(
                    "GIT_CONFIG_GLOBAL",
                    "/dev/null",
                    "GIT_CONFIG_NOSYSTEM",
                    "1",
                    "GIT_AUTHOR_NAME",
                    "a",
                    "GIT_AUTHOR_EMAIL",
                    "a@x",
                    "GIT_COMMITTER_NAME",
                    "a",
                    "GIT_COMMITTER_EMAIL",
                    "a@x");

    final Path dir;

    final Path work;

    final Path mirror;

    final String started;

    final String pushed;

    Mirror(Path dir) throws IOException {
        this.dir = dir;
        work = dir.resolve("work");
        mirror = dir.resolve("mirror.git");
        git(dir, "init", "-q", "-b", "trunk", work.toString());
        write("notes.txt", "hello\n");
        git(work, "add", "notes.txt");
        git(work, "commit", "-q", "-m", "Start");
        started = git(work, "rev-parse", "HEAD");
        git(dir, "clone", "-q", "--bare", work.toString(), mirror.toString());
        git(work, "checkout", "-q", "-b", "task");
        write("notes.txt", "hello again\n");
        write("src/A.java", "class A {}\n");
        git(work, "add", "notes.txt", "src/A.java");
        git(work, "commit", "-q", "-m", "Task");
        pushed = git(work, "rev-parse", "HEAD");
        git(work, "push", "-q", mirror.toString(), "HEAD:refs/porelo/incoming/app");
        git(work, "checkout", "-q", "trunk");
    }

    /** The plugin's cache under {@code cache}, for every machine and the person's repositories. */
    Caches caches() {
        final ReviewCache cache = new ReviewCache(dir.resolve("cache"), NO_CONFIG);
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

    /** The push {@code app} at {@link #pushed}, waiting on a machine of this computer. */
    Waiting.Entry entry() {
        return entry(pushed);
    }

    /** The push {@code app} at another commit, which the mirror holds for it. */
    Waiting.Entry entry(String commit) {
        return entry("app", "refs/porelo/incoming/app", commit);
    }

    /**
     * The same work as a removed task leaves it: under {@code refs/porelo/rescued/app} alone, and
     * listed as {@code app-rescued}.
     */
    Waiting.Entry rescued() throws IOException {
        git(mirror, "update-ref", "refs/porelo/rescued/app", pushed);
        git(mirror, "update-ref", "-d", "refs/porelo/incoming/app");
        return entry("app-rescued", "refs/porelo/rescued/app", pushed);
    }

    Waiting.Entry entry(String name, String ref, String commit) {
        return new Waiting.Entry(
                new Machine("m", dir.resolve("d.sock")),
                "p",
                "r",
                mirror.toString(),
                new PendingPush(
                        name,
                        commit,
                        "s",
                        "w",
                        "at",
                        "git fetch ssh://a@m" + mirror + " " + ref + ":refs/remotes/porelo/" + name,
                        null,
                        new Protection("standard", List.of(), false)),
                0);
    }

    void write(String path, String text) throws IOException {
        final Path file = work.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    static String git(Path in, String... arguments) throws IOException {
        final List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(arguments));
        final ProcessBuilder builder =
                new ProcessBuilder(command).directory(in.toFile()).redirectErrorStream(true);
        builder.environment().putAll(NO_CONFIG);
        final Process git = builder.start();
        final String out =
                new String(git.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        try {
            if (git.waitFor() != 0) {
                throw new IllegalStateException("git " + command + " failed: " + out);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
        return out;
    }
}

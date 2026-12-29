package org.fuin.porelo.intellij.usecase;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.intellij.gate.FailureLog;
import org.fuin.porelo.intellij.gate.Waiting;
import org.jspecify.annotations.Nullable;

/**
 * A waiting push in a repository of the person's: fetched there as {@code
 * refs/remotes/porelo/<push>} when the person chooses it, and that ref deleted and the remote that
 * names the forge it went to fetched once the push is decided.
 *
 * <p>What is written into a repository of the person's is that ref and, after an approval, what the
 * person's own fetch of that remote writes; never a branch, the index or the working tree.
 */
public final class IntoRepository {

    private final Caches caches;

    private final FailureLog failures;

    /**
     * Fetches with the caches given.
     *
     * @param caches The plugin's cache.
     * @param failures Notes a root that could not be updated.
     */
    public IntoRepository(Caches caches, FailureLog failures) {
        this.caches = caches;
        this.failures = failures;
    }

    /**
     * A git root of the person's that holds a push's repository.
     *
     * @param root The root.
     * @param remote The remote there that names the forge the push goes to; {@code null} for the
     *     checkout the push goes into, which gets the commit itself.
     */
    public record Root(Path root, @Nullable String remote) {}

    /**
     * A root that could not be updated after a decision.
     *
     * @param root The root, as it was given.
     * @param words Why, in git's words.
     */
    public record Failed(Root root, String words) {}

    /**
     * Fetches a waiting push into a repository of the person's as {@code
     * refs/remotes/porelo/<push>}, from where {@link Waiting.Entry#source} says, and nothing else.
     *
     * @param entry The push.
     * @param root The git root of the person's repository.
     * @throws RuntimeException If git or the gate's address fails, in their words.
     */
    public void fetch(Waiting.Entry entry, Path root) {
        final String url = entry.source(mirror -> Files.isDirectory(Path.of(mirror)));
        caches.of(entry.machine())
                .fetchInto(
                        root,
                        url,
                        entry.machine().sshConfig(),
                        entry.push().name(),
                        entry.ref(),
                        entry.push().commit());
    }

    /**
     * Once a push is decided, deletes its ref in each root and, after an approval, first fetches
     * the remote that names the forge, so the forwarded commit is there without a fetch of the
     * person's; the checkout the push went into has it already, and nothing is fetched. A root that
     * fails does not stop the others, and the decision stands.
     *
     * @param entry The push.
     * @param roots The roots that hold its repository.
     * @param approved Whether it was approved.
     * @return Each root whose update failed, with git's words; none when all went.
     */
    public List<Failed> decided(Waiting.Entry entry, List<Root> roots, boolean approved) {
        final List<Failed> failed = new ArrayList<>();
        for (final Root root : roots) {
            try {
                final @Nullable String remote = root.remote();
                if (approved && remote != null) {
                    caches.local().fetchRemote(root.root(), remote);
                }
                caches.local().forget(root.root(), entry.push().name());
            } catch (RuntimeException ex) {
                failed.add(
                        new Failed(
                                root,
                                failures.failed(
                                        "Updating "
                                                + root.root()
                                                + " after "
                                                + entry.push().name()
                                                + " was decided",
                                        ex)));
            }
        }
        return failed;
    }
}

package org.fuin.porelo.intellij.gate;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What an approve did: the push went onto its branch, or to its task's sources alone, and whether
 * its end could be kept for the task that pushed it.
 *
 * @param forwarded The push that went, as the daemon names it; {@code null} when it went to its
 *     sources alone.
 * @param branch The branch it went onto; {@code null} when it went to its sources alone.
 * @param endUnkept The daemon's sentence saying the push went but its end could not be kept for its
 *     task; {@code null} when it was kept or there was none to keep.
 * @param pullRequest The address of the pull request the gate opened or reused on the host's own
 *     forge; {@code null} where it opened none.
 * @param sources What each source of the push's task got when it went to them alone; else empty.
 * @param outside The changed files that lie in no source's directory, which no repository got then.
 */
public record Approved(
        @Nullable String forwarded,
        @Nullable String branch,
        @Nullable String endUnkept,
        @Nullable String pullRequest,
        List<Source> sources,
        List<String> outside) {

    /**
     * Copies the lists.
     *
     * @param forwarded The push that went, or {@code null}.
     * @param branch The branch it went onto, or {@code null}.
     * @param endUnkept Why the push's end was not kept, or {@code null}.
     * @param pullRequest The pull request's address, or {@code null}.
     * @param sources What each source got.
     * @param outside The files no repository got.
     */
    public Approved {
        sources = List.copyOf(sources);
        outside = List.copyOf(outside);
    }

    /**
     * What one source got.
     *
     * @param directory Its directory in the checkout.
     * @param address Its repository's address.
     * @param branch The branch there.
     * @param pushed Whether the branch holds the work; {@code false} when the push changed nothing
     *     in the directory, so no branch was made.
     * @param detail What the daemon adds for a person, or empty.
     */
    public record Source(
            String directory, String address, String branch, boolean pushed, String detail) {}
}

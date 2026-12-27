package org.fuin.porelo.intellij.gate;

import org.jspecify.annotations.Nullable;

/**
 * Where a waiting push goes once it is approved, as its daemon says it. The kind alone decides what
 * a person is told, never the form of the address.
 *
 * @param kind What it goes to.
 * @param address The checkout's top folder on the daemon's machine, or the forge's address; {@code
 *     ""} for work that goes to its sources, each of which has its own.
 * @param branch The branch the daemon takes when an approval names none, or {@code ""} where it
 *     would refuse to choose.
 * @param pullRequest The pull request the work belongs to; {@code null} when it belongs to none.
 */
public record WorkTarget(
        Kind kind, String address, String branch, @Nullable PullRequest pullRequest) {

    /** What approved work goes to. */
    public enum Kind {
        /** A checkout on the daemon's machine, from which the person pushes. */
        CHECKOUT,
        /** The central forge. */
        FORGE,
        /** The repositories a task was first started from. */
        SOURCES,
        /** A kind this plugin does not know, shown by its address. */
        UNKNOWN
    }

    /**
     * The pull request the work belongs to.
     *
     * @param url Its address.
     * @param owner Who owns the repository its branch is in; {@code null} where the forge does not
     *     say.
     * @param branch Its branch; {@code null} where the forge does not say.
     */
    public record PullRequest(String url, @Nullable String owner, @Nullable String branch) {}
}

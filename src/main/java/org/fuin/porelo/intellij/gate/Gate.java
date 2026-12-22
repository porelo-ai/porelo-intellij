package org.fuin.porelo.intellij.gate;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * One connection to a machine's daemon, for its gate.
 *
 * <p>Speaks {@code org.fuin.porelo.Tasks1} with {@code porelo-wire-varlink}, Porelo's own client.
 * Every answer is checked for the fields this plugin reads, and one that lacks them is refused
 * rather than read as empty.
 */
public final class Gate implements AutoCloseable {

    /** The daemon's interface. */
    public static final String INTERFACE = "org.fuin.porelo.Tasks1";

    private final GateTransport transport;

    private final GateReplies replies;

    /**
     * Connects to a daemon's socket.
     *
     * @param socket The daemon's socket, or the plugin's end of a tunnel to it.
     * @throws GateException If nothing answers there.
     */
    public Gate(Path socket) {
        this(socket, LimitFactors.DEFAULT);
    }

    /**
     * Connects to a daemon's socket, waiting on its answers by the factors last read from its
     * machine until {@link #limits()} reads its own.
     *
     * @param socket The daemon's socket, or the plugin's end of a tunnel to it.
     * @param factors The factors last read from the machine, or all four at 1.0.
     * @throws GateException If nothing answers there.
     */
    public Gate(Path socket, LimitFactors factors) {
        this(new GateTransport(socket, factors));
    }

    Gate(Path socket, Duration answer) {
        this(new GateTransport(socket, answer));
    }

    // Each wait given, so a test reaches an approval's deadline without waiting minutes.
    Gate(Path socket, Duration answer, Duration forward) {
        this(new GateTransport(socket, answer, forward));
    }

    private Gate(GateTransport transport) {
        this.transport = transport;
        this.replies = new GateReplies(transport);
    }

    /**
     * Reads the factors every time limit follows, as the daemon read them at its start, and waits
     * on this connection's later answers by its {@code services} factor.
     *
     * @return The factors.
     * @throws GateException If the daemon does not answer them, or answers no limits line naming
     *     all four.
     */
    public LimitFactors limits() {
        return replies.limits();
    }

    /**
     * Returns every project the machine knows, with its repositories and what waits in them.
     *
     * @return The projects.
     */
    public List<Project> projects() {
        return replies.projects();
    }

    /**
     * Follows the daemon's stream of projects, handing over every answer as {@link #projects()}
     * reads one: the whole list again each time it changed. Returns when the daemon ends the
     * stream; it has no time limit of its own, and {@link #close()} from another thread ends it.
     *
     * @param each Gets every answer, on this thread.
     * @throws GateException If the daemon refuses the call, or the stream is cut off.
     */
    public void watch(java.util.function.Consumer<List<Project>> each) {
        replies.watch(each);
    }

    /**
     * Returns what waits at one repository's gate, newest first, and where its mirror is.
     *
     * @param project The project's name.
     * @param repository The repository's name.
     * @return The gate's mirror and the pushes that wait.
     */
    public Pending pending(String project, String repository) {
        return replies.pending(project, repository);
    }

    /**
     * What waits at one repository's gate.
     *
     * @param mirror The path of the gate's bare mirror on the machine, which a review fetches from.
     * @param pushes The pushes that wait, newest first.
     */
    public record Pending(String mirror, List<PendingPush> pushes) {

        /**
         * Copies the list.
         *
         * @param mirror The mirror's path.
         * @param pushes The pushes.
         */
        public Pending {
            pushes = List.copyOf(pushes);
        }
    }

    /**
     * Returns what a pending push changes, ranked, with every file however many pages the daemon
     * sends them in.
     *
     * @param project The project's name.
     * @param repository The repository's name.
     * @param name The push's name.
     * @param commit The commit the push was listed with; every page is read for it.
     * @return What it changes.
     * @throws MovedSinceReviewException If the push moved while its pages were read.
     * @throws GateException If the pages do not add up to the files the daemon says there are.
     */
    public Review review(String project, String repository, String name, String commit) {
        return replies.review(project, repository, name, commit);
    }

    /**
     * Stores one comment on a pending push, here only: it never goes to the forge.
     *
     * <p>Bounded like a read: without the forge the daemon only stores, and a retry with the same
     * id answers the comment already stored, never a second one.
     *
     * @param project The project's name.
     * @param repository The repository's name.
     * @param name The push's name.
     * @param sarif One SARIF document holding exactly one result, as a person's client sends it.
     * @param replyTo The guid of the result it answers; {@code null} for a new thread.
     * @param id The caller's id for this comment, {@code [A-Za-z0-9._-]{1,64}}, the same on every
     *     retry of it.
     * @return The result as the daemon stored it.
     * @throws IllegalArgumentException If the id is outside that grammar; nothing was sent.
     * @throws MovedSinceReviewException If the push moved after it was shown; nothing was stored.
     * @throws ReviewRefusedException If the daemon refused the comment; nothing was stored.
     */
    public Stored comment(
            String project,
            String repository,
            String name,
            String sarif,
            @Nullable String replyTo,
            String id) {
        return replies.comment(project, repository, name, sarif, replyTo, id);
    }

    /**
     * A comment as the daemon stored it.
     *
     * @param guid The daemon's id of the stored result.
     * @param thread The thread it is in.
     * @param sarif The stored result as one SARIF document, as the daemon stamped it.
     */
    public record Stored(String guid, String thread, String sarif) {}

    /**
     * Reads every page of a pending push's comment threads: the owner account's and its tasks',
     * whatever review runs the push has.
     *
     * <p>No count of pages bounds it, since a large project's review may yield any number; a daemon
     * that hands new cursors forever is ended only by interrupting the reading thread.
     *
     * @param project The project's name.
     * @param repository The repository's name.
     * @param name The push's name.
     * @return Each page's SARIF document, in the daemon's order; only the last speaks for the
     *     threads' completeness.
     * @throws GateException If the daemon answers a cursor it answered before, or the reading
     *     thread is interrupted.
     */
    public List<String> comments(String project, String repository, String name) {
        return replies.comments(project, repository, name);
    }

    /**
     * Resolves or reopens a thread of a pending push. It only shows the thread resolved: it clears
     * no finding and approves nothing.
     *
     * @param project The project's name.
     * @param repository The repository's name.
     * @param name The push's name.
     * @param thread The thread's id.
     * @param reopen {@code true} reopens a resolved thread.
     * @return Whether the thread is resolved now.
     * @throws IllegalArgumentException If the thread is blank; nothing is sent.
     * @throws ReviewRefusedException If the daemon refused; nothing changed.
     */
    public boolean resolveThread(
            String project, String repository, String name, String thread, boolean reopen) {
        return replies.resolveThread(project, repository, name, thread, reopen);
    }

    /**
     * Forwards a pending push onto a branch, exactly the commit that was shown.
     *
     * @param project The project's name.
     * @param repository The repository's name.
     * @param name The push's name.
     * @param branch The branch it goes onto; never guessed.
     * @param commit The full commit id the person reviewed.
     * @return What was forwarded, as the daemon says it, and whether the push's end was kept.
     * @throws MovedSinceReviewException If the push moved after it was shown; nothing was
     *     forwarded.
     * @throws BranchExistsException If the branch holds a commit the work did not grow from;
     *     nothing was forwarded.
     */
    public Approved approve(
            String project, String repository, String name, String branch, String commit) {
        return replies.approve(project, repository, name, branch, commit);
    }

    /**
     * Drops a pending push and tells the task that pushed it why, exactly the commit that was
     * shown.
     *
     * @param project The project's name.
     * @param repository The repository's name.
     * @param name The push's name.
     * @param reviewed The full commit id the person reviewed.
     * @param reason The person's words, which reach the task.
     * @return Whether the task was told, and whether the push's end was kept.
     * @throws NewerPushWaitsException If the push under the name is no longer the commit that was
     *     shown; nothing was discarded or told.
     */
    public Rejected reject(
            String project, String repository, String name, String reviewed, String reason) {
        return replies.reject(project, repository, name, reviewed, reason);
    }

    /**
     * Follows the daemon's stream of tasks, handing over how many items each task holds for the
     * owner account's decision: every task's count again each time the list changed. Returns when
     * the daemon ends the stream; {@link #close()} from another thread ends it.
     *
     * @param each Gets every answer, each task's name with its count, on this thread; the count is
     *     {@code null} where the daemon cannot read the task's holds, which is unknown, never none.
     * @throws GateException If the daemon refuses the call, or the stream is cut off.
     */
    public void watchHeld(java.util.function.Consumer<Map<String, @Nullable Integer>> each) {
        replies.watchHeld(each);
    }

    /**
     * Reads every item held for the owner account's decision that is not decided yet, however many
     * pages the daemon sends them in.
     *
     * @param task The task whose items are read; {@code null} for every task on the machine.
     * @return The items, in the daemon's order, and the tasks whose holds the daemon cannot read.
     * @throws GateException If the daemon answers a cursor it answered before, or an item lacks a
     *     field this plugin shows.
     */
    public HeldList heldItems(@Nullable String task) {
        return replies.heldItems(task);
    }

    /**
     * Decides one held item, as it was shown: the digest read with it goes with the decision, so an
     * item that changed since is not decided.
     *
     * @param item The item as it was shown.
     * @param decision What is decided; it must be one the item offers.
     * @throws IllegalArgumentException If the item does not offer the decision, as an item of an
     *     operation this plugin does not know offers none; nothing was sent.
     * @throws ItemRefusedException If the daemon refused it; nothing was decided.
     */
    public void decideItem(HeldItem item, HeldItem.Decision decision) {
        replies.decideItem(item, decision);
    }

    @Override
    public void close() {
        transport.close();
    }
}

package org.fuin.porelo.intellij.usecase;

import java.util.List;
import java.util.function.Consumer;
import org.fuin.porelo.intellij.gate.Approved;
import org.fuin.porelo.intellij.gate.BranchCheckedOutException;
import org.fuin.porelo.intellij.gate.BranchExistsException;
import org.fuin.porelo.intellij.gate.FailureLog;
import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.gate.Gates;
import org.fuin.porelo.intellij.gate.MovedSinceReviewException;
import org.fuin.porelo.intellij.gate.NewerPushWaitsException;
import org.fuin.porelo.intellij.gate.PendingPush;
import org.fuin.porelo.intellij.gate.Rejected;
import org.fuin.porelo.intellij.gate.UnansweredException;
import org.fuin.porelo.intellij.gate.Waiting;
import org.jspecify.annotations.Nullable;

/**
 * Approves or rejects a waiting push at its machine's gate. Exactly the commit that was shown is
 * forwarded or dropped, and an existing branch is never forced.
 */
public final class Decide {

    private final Gates gates;

    private final Consumer<Gate> close;

    private final FailureLog failures;

    /**
     * Decides at the gates given.
     *
     * @param gates Opens a machine's gate.
     * @param failures Notes a refusal that comes to a result of its own; any other is thrown.
     */
    public Decide(Gates gates, FailureLog failures) {
        this(gates, failures, Gate::close);
    }

    // The close given, so a test shows a decision stands when closing its connection fails.
    Decide(Gates gates, FailureLog failures, Consumer<Gate> close) {
        this.gates = gates;
        this.failures = failures;
        this.close = close;
    }

    /** What an approval came to. */
    public sealed interface Approval {}

    /** What a rejection came to. */
    public sealed interface Rejection {}

    /** What either may come to when this call decided nothing, or nobody knows whether it did. */
    private sealed interface Undecided extends Approval, Rejection {}

    /**
     * The push was dropped.
     *
     * @param rejected Whether its task was told, and whether its end was kept.
     */
    public record Dropped(Rejected rejected) implements Rejection {}

    /**
     * The push went onto its branch.
     *
     * @param push The push, as the daemon names it.
     * @param branch The branch it went onto.
     * @param endUnkept The daemon's sentence that the push's end could not be kept; {@code null}
     *     when it was.
     * @param pullRequest The address of the pull request the gate opened or reused on the host's
     *     own forge; {@code null} where it opened none.
     */
    public record Forwarded(
            String push, String branch, @Nullable String endUnkept, @Nullable String pullRequest)
            implements Approval {}

    /**
     * The push went to its task's sources alone, as its checkout is one Porelo made.
     *
     * @param name The push's name.
     * @param sources What each source got.
     * @param outside The changed files that lie in no source's directory, which no repository got.
     * @param endUnkept The daemon's sentence that the push's end could not be kept; {@code null}
     *     when it was.
     */
    public record Released(
            String name,
            List<Approved.Source> sources,
            List<String> outside,
            @Nullable String endUnkept)
            implements Approval {

        /**
         * Copies the lists.
         *
         * @param name The push's name.
         * @param sources What each source got.
         * @param outside The files no repository got.
         * @param endUnkept Why the push's end was not kept, or {@code null}.
         */
        public Released {
            sources = List.copyOf(sources);
            outside = List.copyOf(outside);
        }
    }

    /**
     * Nothing went: the branch already holds earlier work or is checked out, and the person chooses
     * again.
     *
     * @param words What the person reads, in Porelo's words.
     * @param next The name offered then: a free one, or the refused one where checking out another
     *     branch frees it.
     */
    public record BranchTaken(String words, String next) implements Approval {}

    /**
     * Nothing was decided: the push moved since it was shown, and what it holds now has to be read
     * before it can be decided on.
     *
     * @param words What the person reads, naming the commit it holds now.
     */
    public record Moved(String words) implements Undecided {}

    /**
     * The answer was lost after the call had gone, so whether it was decided is not known from it.
     * The call is not sent again; what waits was read instead.
     *
     * @param words What the person reads: what was lost, what the daemon says waits, and no more.
     * @param waitsNoMore Whether the push waits no more, by whomever it was decided.
     */
    public record Lost(String words, boolean waitsNoMore) implements Undecided {}

    /**
     * Approves exactly the commit that was shown.
     *
     * @param entry The push.
     * @param branch The branch, as the person named it; blank for the one the daemon named with the
     *     push.
     * @return What came of it.
     * @throws org.fuin.porelo.intellij.gate.GateException If the daemon cannot be reached or
     *     refuses otherwise.
     */
    public Approval approve(Waiting.Entry entry, String branch) {
        final Gate gate = gates.open(entry.machine());
        try {
            final Approved approved =
                    gate.approve(
                            entry.project(),
                            entry.repository(),
                            entry.push().name(),
                            branch.isBlank() ? null : branch.strip(),
                            entry.push().commit());
            final @Nullable String forwarded = approved.forwarded();
            final @Nullable String onto = approved.branch();
            return forwarded == null || onto == null
                    ? new Released(
                            entry.push().name(),
                            approved.sources(),
                            approved.outside(),
                            approved.endUnkept())
                    : new Forwarded(forwarded, onto, approved.endUnkept(), approved.pullRequest());
        } catch (MovedSinceReviewException ex) {
            return new Moved(failures.failed(approving(entry), ex));
        } catch (BranchExistsException ex) {
            failures.failed(approving(entry), ex);
            return new BranchTaken(String.valueOf(ex.getMessage()), ex.next());
        } catch (BranchCheckedOutException ex) {
            failures.failed(approving(entry), ex);
            return new BranchTaken(String.valueOf(ex.getMessage()), ex.branch());
        } catch (UnansweredException ex) {
            if (!ex.sent()) {
                throw ex;
            }
            // The daemon serves the sources one after another before it says anything.
            return lost(
                    entry,
                    "Approve",
                    failures.failed(approving(entry), ex),
                    " The daemon may still be approving it, and some of its sources may have"
                            + " their part already.");
        } finally {
            closeQuietly(gate);
        }
    }

    /**
     * Drops exactly the commit that was shown, with the reason, which reaches the task.
     *
     * @param entry The push.
     * @param reason Why, as the person wrote it.
     * @return What came of it.
     * @throws org.fuin.porelo.intellij.gate.GateException If the daemon cannot be reached or
     *     refuses otherwise.
     */
    public Rejection reject(Waiting.Entry entry, String reason) {
        final Gate gate = gates.open(entry.machine());
        try {
            return new Dropped(
                    gate.reject(
                            entry.project(),
                            entry.repository(),
                            entry.push().name(),
                            entry.push().commit(),
                            reason.strip()));
        } catch (NewerPushWaitsException ex) {
            return new Moved(failures.failed(rejecting(entry), ex));
        } catch (UnansweredException ex) {
            if (!ex.sent()) {
                throw ex;
            }
            return lost(
                    entry,
                    "Reject",
                    failures.failed(rejecting(entry), ex),
                    " The daemon may still be rejecting it.");
        } finally {
            closeQuietly(gate);
        }
    }

    private static String approving(Waiting.Entry entry) {
        return "Approving " + entry.push().name() + " on " + entry.machine().name();
    }

    private static String rejecting(Waiting.Entry entry) {
        return "Rejecting " + entry.push().name() + " on " + entry.machine().name();
    }

    /**
     * Reads what waits after an answer was lost.
     *
     * @param entry The push.
     * @param call What was asked, as its button names it.
     * @param words How the answer was lost.
     * @param underWay What may still be under way while the push waits.
     * @return What was found, claiming no more.
     */
    private Undecided lost(Waiting.Entry entry, String call, String words, String underWay) {
        final String name = entry.push().name();
        final String lost = "The answer to " + call + " was lost: " + words + ". ";
        final String what = "Reading whether " + name + " still waits on " + entry.machine().name();
        final Gate.Pending pending;
        try {
            pending =
                    gates.read(
                            entry.machine(),
                            what,
                            gate -> gate.pending(entry.project(), entry.repository()));
        } catch (RuntimeException ex) {
            return new Lost(
                    lost
                            + "Whether "
                            + name
                            + " was decided is not known, as what waits cannot be read: "
                            + failures.failed(what, ex),
                    false);
        }
        for (final PendingPush push : pending.pushes()) {
            if (!push.name().equals(name)) {
                continue;
            }
            if (push.commit().equals(entry.push().commit())) {
                return new Lost(
                        lost + name + " still waits, so it is not decided yet." + underWay, false);
            }
            return new Moved(
                    lost
                            + name
                            + " waits at "
                            + push.commit()
                            + " now, not at "
                            + entry.push().commit()
                            + ", which was shown");
        }
        return new Lost(
                lost
                        + name
                        + " waits no more, so it was decided; whether by this "
                        + call
                        + " is not known.",
                true);
    }

    // What was decided stands, even if closing the connection then fails.
    private void closeQuietly(Gate gate) {
        try {
            close.accept(gate);
        } catch (RuntimeException ex) {
            // See above.
        }
    }
}

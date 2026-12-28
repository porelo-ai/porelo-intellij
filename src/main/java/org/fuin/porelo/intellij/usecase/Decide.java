package org.fuin.porelo.intellij.usecase;

import java.util.List;
import java.util.function.Consumer;
import org.fuin.porelo.intellij.gate.Approved;
import org.fuin.porelo.intellij.gate.BranchCheckedOutException;
import org.fuin.porelo.intellij.gate.BranchExistsException;
import org.fuin.porelo.intellij.gate.FailureLog;
import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.gate.MovedSinceReviewException;
import org.fuin.porelo.intellij.gate.NewerPushWaitsException;
import org.fuin.porelo.intellij.gate.Rejected;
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
    public record Moved(String words) implements Approval, Rejection {}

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
            return new Moved(
                    failures.failed(
                            "Rejecting " + entry.push().name() + " on " + entry.machine().name(),
                            ex));
        } finally {
            closeQuietly(gate);
        }
    }

    private static String approving(Waiting.Entry entry) {
        return "Approving " + entry.push().name() + " on " + entry.machine().name();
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

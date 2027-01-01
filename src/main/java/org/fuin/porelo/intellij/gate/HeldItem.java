package org.fuin.porelo.intellij.gate;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * One item a task's run holds for the owner account's decision: a comment or reply on its way to a
 * forge, or one that came from the forge and was withheld from the task.
 *
 * @param id The item's id within its task.
 * @param task The task that holds it.
 * @param place The name of the place it belongs to.
 * @param direction Whether it goes out to the forge or came in from it.
 * @param destination Where it goes or came from, as the daemon names it.
 * @param operation What it does there: {@code comment} opens a thread at a file's lines, {@code
 *     reply} answers a thread, {@code resolve} marks a thread resolved; any other word is an
 *     operation this plugin does not know, listed but never decided.
 * @param anchor A comment's file, side and lines; {@code null} for any other operation.
 * @param thread The thread a reply answers or a resolve marks; {@code null} for a comment.
 * @param suggestion A comment's proposed replacement of its lines, exact; {@code null} when it has
 *     none.
 * @param commit The full commit id it was held for.
 * @param text Its exact text, shown as plain text only; empty for a resolve, which says nothing.
 * @param digest The daemon's digest of everything a release sends, which a decision names.
 * @param from An incoming item's forge account; {@code null} for an outgoing one.
 * @param at When it was held, in UTC to the second.
 * @param run The number of the run that holds it.
 * @param mark What the daemon marks about how the item reached the hold, such as {@code unsigned}
 *     when no certified key of the task signed it; {@code null} when it came signed.
 * @param edited Whether a person changed its text, so it is not the task's own wording.
 * @param undelivered How its release ended when it did not arrive; {@code null} for an item that
 *     waits for its first decision.
 * @param protection Which protection its task lacked when it was held; {@code null} where nothing
 *     is said of it, as for an item that came from the forge.
 */
public record HeldItem(
        String id,
        String task,
        String place,
        Direction direction,
        String destination,
        String operation,
        @Nullable Anchor anchor,
        @Nullable String thread,
        @Nullable String suggestion,
        String commit,
        String text,
        String digest,
        @Nullable String from,
        String at,
        int run,
        @Nullable String mark,
        boolean edited,
        @Nullable Undelivered undelivered,
        @Nullable Protection protection) {

    /** The operations this plugin shows whole, and so lets a person decide. */
    public static final Set<String> KNOWN = Set.of("comment", "reply", "resolve");

    /**
     * Returns the decisions a person is offered for it: its direction's, or none when its operation
     * is one this plugin does not know, or a resolve that came in, which only a task's run sends;
     * neither can be shown as it would go. One that may stand at its place already is only taken
     * off the list, never sent a second time.
     *
     * @return Its decisions, the one that lets it through first; empty for an item it cannot show.
     */
    public List<Decision> decisions() {
        final boolean shown =
                KNOWN.contains(operation)
                        && !(operation.equals("resolve") && direction == Direction.INCOMING);
        if (!shown) {
            return List.of();
        }
        return mayStand() ? List.of(direction.decisions().getLast()) : direction.decisions();
    }

    /**
     * Returns whether it may stand at its place though no answer said so: its release ended in any
     * way but the one known to have written nothing.
     *
     * @return Whether it may.
     */
    public boolean mayStand() {
        return undelivered != null && !undelivered.outcome().equals(Undelivered.REFUSED);
    }

    /**
     * Returns the commit a comment's lines are of: another than the one it was held for when its
     * thread is outdated, where the same lines are other code.
     *
     * @return Its full id.
     */
    public String linesCommit() {
        return anchor == null || anchor.originalCommit() == null ? commit : anchor.originalCommit();
    }

    /**
     * Returns whether a person may change its text: only of a comment or a reply that goes out and
     * does not stand at its place already.
     *
     * @return Whether they may.
     */
    public boolean editable() {
        return direction == Direction.OUTGOING
                && !mayStand()
                && (operation.equals("comment") || operation.equals("reply"));
    }

    /**
     * Where a comment stands.
     *
     * @param path The file, relative to the repository.
     * @param side {@code old} for the base's file, {@code new} for the reviewed commit's.
     * @param startLine The first line, counted from 1.
     * @param endLine The last line, inclusive.
     * @param originalCommit The full id of the commit the lines are of, for a comment of a thread
     *     the forge calls outdated; {@code null} when they are of the commit it was held for.
     */
    public record Anchor(
            String path, String side, int startLine, int endLine, @Nullable String originalCommit) {

        /**
         * Creates the place of a comment whose lines are of the commit it was held for.
         *
         * @param path The file, relative to the repository.
         * @param side {@code old} or {@code new}.
         * @param startLine The first line, counted from 1.
         * @param endLine The last line, inclusive.
         */
        public Anchor(String path, String side, int startLine, int endLine) {
            this(path, side, startLine, endLine, null);
        }
    }

    /**
     * How the release of an item ended that did not arrive.
     *
     * @param outcome {@value #REFUSED} when nothing was written, {@value #UNKNOWN} when it was sent
     *     and no answer came; any other word is one this plugin does not know.
     * @param reason Why, as the daemon names it; {@code null} when it names none.
     */
    public record Undelivered(String outcome, @Nullable String reason) {

        /** Nothing was written, so it may be released again. */
        public static final String REFUSED = "refused";

        /** It was sent and no answer came, so it may stand at its place. */
        public static final String UNKNOWN = "unknown";
    }

    /** Which way an item was going when it was held. */
    public enum Direction {
        /** On its way from the task to the forge: released or refused. */
        OUTGOING(Decision.RELEASE, Decision.REFUSE),
        /** From the forge to the task, withheld: passed or dismissed. */
        INCOMING(Decision.PASS, Decision.DISMISS);

        private final List<Decision> decisions;

        Direction(Decision... decisions) {
            this.decisions = List.of(decisions);
        }

        /**
         * Returns the decisions an item of this direction takes.
         *
         * @return Its two decisions, the one that lets it through first.
         */
        public List<Decision> decisions() {
            return decisions;
        }

        /**
         * Returns the daemon's name of it.
         *
         * @return {@code outgoing} or {@code incoming}.
         */
        public String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** What the owner account decides about one item. */
    public enum Decision {
        /** An outgoing item goes to the forge. */
        RELEASE("Release"),
        /** An outgoing item never goes out; the task sees that in its next run. */
        REFUSE("Refuse"),
        /** An incoming item reaches the task. */
        PASS("Pass"),
        /** An incoming item never reaches the task. */
        DISMISS("Dismiss");

        private final String label;

        Decision(String label) {
            this.label = label;
        }

        /**
         * Returns how a person is shown it.
         *
         * @return Its label.
         */
        public String label() {
            return label;
        }

        /**
         * Returns the daemon's name of it.
         *
         * @return Such as {@code release}.
         */
        public String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }
}

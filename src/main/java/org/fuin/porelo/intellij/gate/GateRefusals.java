package org.fuin.porelo.intellij.gate;

import java.util.Set;
import org.fuin.porelo.contracts.daemon.gate.AlreadyDecided;
import org.fuin.porelo.contracts.daemon.gate.AnchorOutsideBlob;
import org.fuin.porelo.contracts.daemon.gate.BranchCheckedOut;
import org.fuin.porelo.contracts.daemon.gate.BranchExists;
import org.fuin.porelo.contracts.daemon.gate.BranchMoved;
import org.fuin.porelo.contracts.daemon.gate.CursorRefused;
import org.fuin.porelo.contracts.daemon.gate.DigestChanged;
import org.fuin.porelo.contracts.daemon.gate.FixOutsideAnchor;
import org.fuin.porelo.contracts.daemon.gate.IdReused;
import org.fuin.porelo.contracts.daemon.gate.Lapsed;
import org.fuin.porelo.contracts.daemon.gate.MovedSinceReview;
import org.fuin.porelo.contracts.daemon.gate.NewerPushWaits;
import org.fuin.porelo.contracts.daemon.gate.NoSuchItem;
import org.fuin.porelo.contracts.daemon.gate.NoSuchPush;
import org.fuin.porelo.contracts.daemon.gate.NoSuchThread;
import org.fuin.porelo.contracts.daemon.gate.OldSideFix;
import org.fuin.porelo.contracts.daemon.gate.Operation;
import org.fuin.porelo.contracts.daemon.gate.TextRefused;
import org.fuin.porelo.contracts.daemon.gate.TooLarge;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.ContractOperation;
import org.jspecify.annotations.Nullable;

/** Maps daemon refusals to plugin exceptions and formats their messages. */
final class GateRefusals {

    /** The calls whose refusals are a {@link ReviewRefusedException}. */
    private static final Set<ContractOperation> THREAD_CALLS =
            Set.of(Operation.COMMENTS, Operation.RESOLVE_THREAD);

    private GateRefusals() {}

    static GateException refusal(ContractOperation operation, ContractException ex) {
        final boolean threads = THREAD_CALLS.contains(operation);
        if (ex instanceof MovedSinceReview moved) {
            return threads
                    ? new MovedSinceReviewException(
                            moved.name(), moved.reviewed(), moved.now(), "nothing was stored", ex)
                    : new MovedSinceReviewException(
                            moved.name(), moved.reviewed(), moved.now(), ex);
        }
        if (ex instanceof NewerPushWaits newer) {
            return new NewerPushWaitsException(newer.name(), newer.reviewed(), newer.now(), ex);
        }
        if (ex instanceof BranchExists taken) {
            return new BranchExistsException(taken.branch(), taken.at(), ex);
        }
        if (ex instanceof BranchCheckedOut busy) {
            return new BranchCheckedOutException(busy.branch(), busy.checkout(), ex);
        }
        if (ex instanceof BranchMoved moved) {
            // No other name is offered: the work would then miss its branch.
            return new GateException(
                    shown(moved.branch())
                            + " moved at the forge and holds "
                            + shown(moved.now())
                            + " now. Nothing was forwarded; the work has to be brought up to date"
                            + " with it first.",
                    ex);
        }
        if (threads) {
            final @Nullable String words = threadRefusal(ex);
            if (words != null) {
                return new ReviewRefusedException(
                        ex.error(), words + "; nothing was stored or changed", ex);
            }
        }
        if (operation == Operation.EDIT_ITEM && ex instanceof DigestChanged changed) {
            // The typed text stays in view, so the item is not shown as it stands before Cancel.
            return item(
                    ex,
                    changed.id(),
                    " changed since it was shown; nothing was changed now. Cancel shows it as it"
                            + " stands");
        }
        if (operation == Operation.DECIDE_ITEM || operation == Operation.EDIT_ITEM) {
            final @Nullable ItemRefusedException refused =
                    itemRefusal(ex, operation == Operation.EDIT_ITEM ? "changed" : "decided");
            if (refused != null) {
                return refused;
            }
        }
        if (operation == Operation.HELD_ITEM_FILE) {
            final @Nullable ItemRefusedException refused = fileRefusal(ex);
            if (refused != null) {
                return refused;
            }
        }
        // An error the plugin has no words for, or one that came without its fields. A held item's
        // text can be among those of its calls, so they are named by the error alone.
        final boolean holdsText =
                operation == Operation.DECIDE_ITEM
                        || operation == Operation.EDIT_ITEM
                        || operation == Operation.HELD_ITEMS
                        || operation == Operation.HELD_ITEM_FILE;
        return new GateException(
                operation.call()
                        + " was refused: "
                        + shown(ex.error())
                        + (holdsText || ex.parameters().isEmpty()
                                ? ""
                                : " " + shown(ex.parameters())),
                ex);
    }

    // Every one says nothing was decided or changed, so a person knows the item still stands as it
    // was. A refused text is named by its rule, never repeated.
    private static @Nullable ItemRefusedException itemRefusal(ContractException ex, String done) {
        return switch (ex) {
            case NoSuchItem gone -> item(ex, gone.id(), " is not held; nothing was " + done);
            case DigestChanged changed ->
                    item(
                            ex,
                            changed.id(),
                            " changed since it was shown; nothing was "
                                    + done
                                    + ", and it is shown again as it stands");
            case AlreadyDecided decided ->
                    item(ex, decided.id(), " was already decided; nothing was " + done + " now");
            case Lapsed lapsed ->
                    item(
                            ex,
                            lapsed.id(),
                            " lapsed with the run that held it; nothing was "
                                    + done
                                    + ", and it never went further");
            case TextRefused refused ->
                    new ItemRefusedException(
                            ex.error(),
                            "",
                            "The text breaks the daemon's rule "
                                    + shown(refused.rule())
                                    + "; nothing was "
                                    + done,
                            ex);
            case TooLarge large ->
                    new ItemRefusedException(
                            ex.error(),
                            "",
                            "The text is over the daemon's limit of "
                                    + shown(large.limit())
                                    + "; nothing was "
                                    + done,
                            ex);
            default -> null;
        };
    }

    // Only the code is missing then: each ends a sentence that says so, and decides nothing.
    private static @Nullable ItemRefusedException fileRefusal(ContractException ex) {
        return switch (ex) {
            case NoSuchItem gone -> item(ex, gone.id(), " is not held any more.");
            case AlreadyDecided decided -> item(ex, decided.id(), " was already decided.");
            case Lapsed lapsed -> item(ex, lapsed.id(), " lapsed with the run that held it.");
            default -> null;
        };
    }

    private static ItemRefusedException item(ContractException ex, String id, String words) {
        return new ItemRefusedException(ex.error(), id, "Item " + shown(id) + words, ex);
    }

    private static @Nullable String threadRefusal(ContractException ex) {
        return switch (ex) {
            case NoSuchPush gone -> "The push does not wait any more";
            case TooLarge large -> "It is over the daemon's limit of " + shown(large.limit());
            case AnchorOutsideBlob outside ->
                    "The lines are not in the file on that side of the diff";
            case FixOutsideAnchor outside ->
                    "The suggestion does not replace exactly the commented lines";
            case OldSideFix old -> "A suggestion is made only on the new side of the diff";
            case NoSuchThread gone -> "The thread is not on this push";
            case CursorRefused refused ->
                    "The daemon refused the page cursor; read the comments again";
            case IdReused reused -> "The comment's id was used for another comment";
            default -> null;
        };
    }

    // An answer can carry a whole diff; a message shows its start.
    static String shown(Object answer) {
        final String text = String.valueOf(answer);
        return text.length() <= 300 ? text : text.substring(0, 300) + "...";
    }
}

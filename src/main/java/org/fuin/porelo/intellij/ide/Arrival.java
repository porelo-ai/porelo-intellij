package org.fuin.porelo.intellij.ide;

import org.fuin.porelo.intellij.gate.HeldItem;
import org.jspecify.annotations.Nullable;

/**
 * The words for a released item that did not arrive, and for what a decision came to: an item that
 * may stand at the forge is never said to be refused or not written.
 */
final class Arrival {

    /**
     * The daemon's reason for a comment on more lines than the forge takes; an edit cannot help.
     */
    private static final String TOO_MANY_LINES = "NotInProfile: runs[0].results[0].region";

    private Arrival() {}

    /**
     * Returns what an item's row shows about its release.
     *
     * @param item The item.
     * @return The words, or {@code null} for an item that waits for its first decision.
     */
    static @Nullable String mark(HeldItem item) {
        if (item.undelivered() == null) {
            return null;
        }
        return item.mayStand() ? "may have been delivered" : "not delivered";
    }

    /**
     * Says above an item's text how its release ended and what the person can do now.
     *
     * @param item The item.
     * @return One line, or {@code null} for an item that waits for its first decision.
     */
    static @Nullable String fact(HeldItem item) {
        final HeldItem.Undelivered undelivered = item.undelivered();
        if (undelivered == null) {
            return null;
        }
        final String why = why(undelivered.reason());
        if (item.mayStand()) {
            final String how =
                    undelivered.outcome().equals(HeldItem.Undelivered.UNKNOWN)
                            ? "it was sent, but no answer came"
                            : "its release ended as "
                                    + undelivered.outcome()
                                    + ", unknown to this plugin";
            return "Delivery unknown: "
                    + how
                    + why
                    + ", so it may stand at the forge. Look there first."
                    + (item.decisions().isEmpty()
                            ? ""
                            : " Refuse only takes it off this list; it removes nothing at the"
                                    + " forge.");
        }
        return "Not delivered: it was released, but did not go out"
                + why
                + ". Nothing was written at the forge."
                + (item.decisions().isEmpty()
                        ? ""
                        : TOO_MANY_LINES.equals(undelivered.reason())
                                ? " Refuse it; the agent can write it again on fewer lines."
                                : item.editable()
                                        ? " You can release it again, edit it or refuse it."
                                        : " You can release it again or refuse it.");
    }

    /**
     * Says what a decision came to.
     *
     * @param item The item as it was shown.
     * @param decision What was decided.
     * @return One sentence.
     */
    static String decided(HeldItem item, HeldItem.Decision decision) {
        return switch (decision) {
            case RELEASE ->
                    "Released item " + item.id() + "; it comes back here if it does not arrive";
            case REFUSE ->
                    item.mayStand()
                            ? "Took item " + item.id() + " off the list; it may stand at the forge"
                            : "Refused item " + item.id();
            case PASS -> "Passed item " + item.id();
            case DISMISS -> "Dismissed item " + item.id();
        };
    }

    // A word may be followed by a detail; a reason that is a sentence of its own stays as it is.
    private static String why(@Nullable String reason) {
        if (reason == null) {
            return "";
        }
        if (reason.equals(TOO_MANY_LINES)) {
            return " (it spans more lines than the forge takes)";
        }
        final int colon = reason.indexOf(": ");
        final String word = colon < 0 ? reason : reason.substring(0, colon);
        final String detail = colon < 0 ? "" : reason.substring(colon);
        final String said = words(word) + detail;
        return " (" + (said.endsWith(".") ? said.substring(0, said.length() - 1) : said) + ")";
    }

    private static String words(String reason) {
        return switch (reason) {
            case "NotInProfile" -> "it holds something Porelo cannot write to a forge";
            case "NoSuchPullRequest" -> "the forge does not show this pull request to the account";
            case "NoSuchThread" -> "the thread does not exist there";
            case "CredentialRefused" -> "the forge refused the token";
            case "Unreachable" -> "the forge could not be reached";
            case "MovedSinceReview" -> "it was written for another commit than the current one";
            case "NoSuchPush" -> "the push does not wait any more";
            case "PlaceUnreachable" -> "its place can no longer be reached";
            case "ResolveUnsupported" -> "the forge cannot resolve threads";
            case "MissingForgeToken" -> "no token for the forge was available";
            case "ForgeAdapterMissing" -> "the forge's adapter is not installed";
            case "TextRefused" -> "its text breaks one of the daemon's rules";
            case "TooLarge" -> "it is over a size limit";
            case "AnchorOutsideBlob" -> "its lines are not in the file on that side of the diff";
            case "NotARegularFile" -> "its path is no regular file on that side of the diff";
            case "FixOutsideAnchor" -> "its replacement reaches past the commented lines";
            case "OldSideFix" -> "it proposes a replacement on the old side of the diff";
            case "IdReused" -> "its id was used for another comment";
            default -> reason;
        };
    }
}

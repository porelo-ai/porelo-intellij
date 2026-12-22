package org.fuin.porelo.intellij.gate;

import static org.fuin.porelo.intellij.gate.Gate.INTERFACE;

import java.util.Map;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.jspecify.annotations.Nullable;

/** Maps daemon refusals to plugin exceptions and formats their messages. */
final class GateRefusals {

    /** The calls whose refusals are a {@link ReviewRefusedException}. */
    private static final java.util.Set<String> COMMENT_CALLS =
            java.util.Set.of("Comment", "Comments", "ResolveThread");

    /** The daemon's refusals of those calls, each said in words. */
    private static final java.util.Set<String> COMMENT_REFUSALS =
            java.util.Set.of(
                    "NoSuchPush",
                    "ProfileViolation",
                    "ForbiddenField",
                    "TooLarge",
                    "UnsafeText",
                    "AnchorOutsideBlob",
                    "FixOutsideAnchor",
                    "OldSideFix",
                    "NoSuchResult",
                    "NoSuchThread",
                    "CursorRefused",
                    "IdReused");

    private GateRefusals() {}

    static GateException refusal(String method, VarlinkException ex) {
        final String error = ex.getErrorName();
        if (error == null) {
            return new GateException(method + " failed: " + causeOf(ex), ex);
        }
        final @Nullable Map<String, Object> parameters = ex.getParameters();
        final Map<String, Object> answer = parameters == null ? Map.of() : parameters;
        if (error.equals(INTERFACE + ".MovedSinceReview")
                && answer.get("name") instanceof String name
                && answer.get("reviewed") instanceof String reviewed
                && answer.get("now") instanceof String now) {
            return COMMENT_CALLS.contains(method)
                    ? new MovedSinceReviewException(name, reviewed, now, "nothing was stored")
                    : new MovedSinceReviewException(name, reviewed, now);
        }
        if (error.equals(INTERFACE + ".NewerPushWaits")
                && answer.get("name") instanceof String name
                && answer.get("reviewed") instanceof String reviewed) {
            final Object now = answer.get("now");
            if (now == null || now instanceof String) {
                return new NewerPushWaitsException(name, reviewed, (String) now);
            }
        }
        if (COMMENT_CALLS.contains(method) && error.startsWith(INTERFACE + ".")) {
            final @Nullable ReviewRefusedException refused =
                    commentRefusal(method, error.substring(INTERFACE.length() + 1), answer);
            if (refused != null) {
                return refused;
            }
        }
        if (method.equals("DecideItem")
                && error.startsWith(INTERFACE + ".")
                && answer.get("id") instanceof String id) {
            final @Nullable String words =
                    itemRefusal(error.substring(INTERFACE.length() + 1), shown(id));
            if (words != null) {
                return new ItemRefusedException(error.substring(INTERFACE.length() + 1), id, words);
            }
        }
        // Without its fields it cannot be said in words; then the daemon's own words below stand.
        if (error.equals(INTERFACE + ".BranchExists")
                && answer.get("branch") instanceof String branch
                && answer.get("at") instanceof String at) {
            return new BranchExistsException(branch, at);
        }
        return new GateException(
                method
                        + " was refused: "
                        + error.substring(error.lastIndexOf('.') + 1)
                        + (answer.isEmpty() ? "" : " " + shown(answer)),
                ex);
    }

    // Every one says nothing was decided, so a person knows the item still stands as it was.
    private static @Nullable String itemRefusal(String reason, String id) {
        return switch (reason) {
            case "NoSuchItem" -> "Item " + id + " is not held; nothing was decided";
            case "DigestChanged" ->
                    "Item "
                            + id
                            + " changed since it was shown; nothing was decided, and it is shown"
                            + " again as it stands";
            case "AlreadyDecided" -> "Item " + id + " was already decided; nothing was decided now";
            case "Lapsed" ->
                    "Item "
                            + id
                            + " lapsed with the run that held it; nothing was decided, and it"
                            + " never went further";
            default -> null;
        };
    }

    // Each refusal in words where its fields are there; without them, the daemon's own words.
    private static @Nullable ReviewRefusedException commentRefusal(
            String method, String reason, Map<String, Object> answer) {
        if (!COMMENT_REFUSALS.contains(reason)) {
            return null;
        }
        final @Nullable String words =
                switch (reason) {
                    case "NoSuchPush" -> words(answer, "No push named %s waits", "name");
                    case "ProfileViolation" ->
                            words(
                                    answer,
                                    "The comment is outside Porelo's review profile at %s (%s): %s",
                                    "path",
                                    "rule",
                                    "detail");
                    case "ForbiddenField" ->
                            words(
                                    answer,
                                    "The comment names %s, which only the daemon sets: %s",
                                    "path",
                                    "detail");
                    case "TooLarge" ->
                            words(
                                    answer,
                                    "The comment is over the limit of %s at %s: %s",
                                    "limit",
                                    "path",
                                    "detail");
                    case "UnsafeText" ->
                            words(
                                    answer,
                                    "The comment holds a character that is not allowed at %s: %s",
                                    "path",
                                    "detail");
                    case "AnchorOutsideBlob" ->
                            words(
                                    answer,
                                    "Lines %s to %s are not in %s on that side of the diff",
                                    "startLine",
                                    "endLine",
                                    "path");
                    case "FixOutsideAnchor" ->
                            words(
                                    answer,
                                    "The suggestion does not replace exactly the commented lines of %s: %s",
                                    "path",
                                    "detail");
                    case "OldSideFix" ->
                            words(
                                    answer,
                                    "A suggestion is made only on the new side, not in %s's old one: %s",
                                    "path",
                                    "detail");
                    case "NoSuchResult" ->
                            words(answer, "The comment answered, %s, is not on this push", "guid");
                    case "NoSuchThread" ->
                            words(answer, "The thread %s is not on this push", "thread");
                    case "CursorRefused" ->
                            words(
                                    answer,
                                    "The daemon refused the page cursor %s; read the comments again",
                                    "cursor");
                    case "IdReused" ->
                            words(answer, "The comment id %s was used for another comment", "id");
                    default -> null;
                };
        return new ReviewRefusedException(
                reason,
                words != null
                        ? words + "; nothing was stored or changed"
                        : method
                                + " was refused: "
                                + reason
                                + (answer.isEmpty() ? "" : " " + shown(answer)));
    }

    // A field may be text or a whole number; any other, or a missing one, gives no words.
    private static @Nullable String words(
            Map<String, Object> answer, String format, String... fields) {
        final Object[] values = new Object[fields.length];
        for (int i = 0; i < fields.length; i++) {
            final Object value = answer.get(fields[i]);
            if (value instanceof String text) {
                values[i] = shown(text);
            } else if (value instanceof Number number
                    && number.doubleValue() == Math.rint(number.doubleValue())) {
                values[i] = number.longValue();
            } else {
                return null;
            }
        }
        return String.format(java.util.Locale.ROOT, format, values);
    }

    // An answer can carry a whole diff; a message shows its start.
    static String shown(Object answer) {
        final String text = String.valueOf(answer);
        return text.length() <= 300 ? text : text.substring(0, 300) + "...";
    }

    static String causeOf(Throwable ex) {
        final @Nullable Throwable cause = ex.getCause();
        return cause == null || cause.getMessage() == null
                ? String.valueOf(ex.getMessage())
                : ex.getMessage() + " (" + cause.getMessage() + ")";
    }
}

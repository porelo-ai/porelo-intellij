package org.fuin.porelo.intellij.gate;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Puts a failure into words: what failed and every cause below it, each said once. */
public final class Causes {

    /** An address that carries a password, as git may repeat one. */
    private static final Pattern PASSWORD = Pattern.compile("(://)[^/@\\s]*:[^/@\\s]*@");

    private Causes() {}

    /**
     * Returns a failure's own words with those of every cause that adds something, down to the one
     * the other side gave.
     *
     * @param failure What failed.
     * @return Its message, then in parentheses what its causes add, each cut at 300 characters and
     *     said once; a password in an address is left out.
     */
    public static String words(Throwable failure) {
        final StringBuilder words = new StringBuilder(own(failure));
        String between = " (";
        final Set<Throwable> met = Collections.newSetFromMap(new IdentityHashMap<>());
        met.add(failure);
        for (@Nullable Throwable cause = failure.getCause();
                cause != null && met.add(cause);
                cause = cause.getCause()) {
            final @Nullable String message = cause.getMessage();
            if (message == null || message.isBlank()) {
                continue;
            }
            final String shown = GateRefusals.shown(message);
            if (words.indexOf(message) >= 0 || words.indexOf(shown) >= 0) {
                continue;
            }
            words.append(between).append(shown);
            between = "; ";
        }
        if (between.equals("; ")) {
            words.append(')');
        }
        return PASSWORD.matcher(words).replaceAll("$1***@");
    }

    private static String own(Throwable failure) {
        final @Nullable String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
    }
}

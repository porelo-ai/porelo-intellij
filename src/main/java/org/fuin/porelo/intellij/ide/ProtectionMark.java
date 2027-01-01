package org.fuin.porelo.intellij.ide;

import com.intellij.ui.JBColor;
import com.intellij.ui.SimpleTextAttributes;
import org.fuin.porelo.intellij.gate.Protection;
import org.jspecify.annotations.Nullable;

/**
 * How a task that counts as weaker is marked: a sign in the color of something that waits for the
 * person, never in that of a failure, with its words beside it or in its tooltip.
 */
final class ProtectionMark {

    /** The sign and its short words, for a row that has no room for more. */
    static final String IN_A_ROW = "⚠ " + Protection.MARK;

    /** How the short mark is drawn in a row. */
    static final SimpleTextAttributes ATTRIBUTES =
            new SimpleTextAttributes(
                    SimpleTextAttributes.STYLE_PLAIN, new JBColor(0x8F5200, 0xE0A458));

    // One color read on a light and on a dark ground, since markup keeps it when the theme changes.
    private static final String SIGN = "<font color=\"#b26b00\">⚠</font> ";

    private ProtectionMark() {}

    /**
     * Returns the sign and the full words as IntelliJ's markup on a line of its own.
     *
     * @param protection Which protection the task lacked.
     * @return The markup, or an empty text for a task that does not count as weaker.
     */
    static String line(Protection protection) {
        final String words = protection.words();
        return words == null ? "" : "<br>" + SIGN + Notices.escaped(words);
    }

    /**
     * Returns the sign and the full words as plain text.
     *
     * @param protection Which protection the task lacked; {@code null} where nothing is said.
     * @return The text, or {@code null} for a task that does not count as weaker.
     */
    static @Nullable String text(@Nullable Protection protection) {
        final String words = protection == null ? null : protection.words();
        return words == null ? null : "⚠ " + words;
    }
}

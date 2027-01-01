package org.fuin.porelo.intellij.ide;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.fuin.porelo.intellij.gate.Protection;
import org.fuin.porelo.intellij.gate.Waiting;
import org.jspecify.annotations.Nullable;

/**
 * The words of the notice that a push waits for review. IntelliJ shows a notice as markup, and what
 * it says comes from the agent under review and its daemon, so every name is text.
 */
final class Notices {

    private static final int TOOLTIP_COLUMNS = 80;

    private Notices() {}

    /**
     * Returns the notice's title.
     *
     * @param entry The push.
     * @return The title.
     */
    static String title(Waiting.Entry entry) {
        return "Waits for review: " + escaped(entry.push().subject());
    }

    /**
     * Returns the notice's text.
     *
     * @param entry The push.
     * @return The text.
     */
    static String content(Waiting.Entry entry) {
        return escaped(entry.push().name())
                + " in "
                + escaped(entry.project())
                + " / "
                + escaped(entry.repository())
                + " on "
                + escaped(entry.machine().name())
                + (entry.farReaching() > 0
                        ? " - " + entry.farReaching() + " far-reaching file(s)"
                        : "")
                + lacking(entry.push().protection());
    }

    /**
     * Returns the text of the notice that a task holds items for the person's decision.
     *
     * @param task The task's name, as its daemon gives it.
     * @param machine The machine's name.
     * @param protection Which protection the task lacks, or {@code null} where nothing is said.
     * @return The text, every outside part of it as text.
     */
    static String heldContent(String task, String machine, @Nullable Protection protection) {
        return "Task "
                + escaped(task)
                + " on "
                + escaped(machine)
                + (protection == null ? "" : lacking(protection));
    }

    // On a line of its own; empty for a task that does not count as weaker.
    private static String lacking(Protection protection) {
        final String words = protection.words();
        return words == null ? "" : "<br>" + escaped(words);
    }

    /**
     * Returns a row's tooltip, each line of it as text and broken between words, since IntelliJ
     * draws a tooltip as wide as its longest line.
     *
     * @param lines The lines.
     * @return It, or {@code null} for no line, which shows none.
     */
    static @Nullable String tooltip(List<String> lines) {
        return lines.isEmpty()
                ? null
                : lines.stream()
                        .flatMap(line -> broken(line).stream())
                        .map(Notices::escaped)
                        .collect(Collectors.joining("<br>", "<html>", "</html>"));
    }

    private static List<String> broken(String line) {
        final List<String> lines = new ArrayList<>();
        final StringBuilder now = new StringBuilder();
        for (final String word : line.split(" ")) {
            if (!now.isEmpty() && now.length() + 1 + word.length() > TOOLTIP_COLUMNS) {
                lines.add(now.toString());
                now.setLength(0);
            }
            now.append(now.isEmpty() ? "" : " ").append(word);
        }
        lines.add(now.toString());
        return lines;
    }

    /**
     * Returns the notice that a push could not be read.
     *
     * @param push The push's name.
     * @param words Why, in the daemon's or git's words.
     * @return The text, every outside part of it as text.
     */
    static String cannotRead(String push, @Nullable String words) {
        return "Cannot read " + escaped(push) + ": " + escaped(String.valueOf(words));
    }

    /**
     * Returns the notice that a push could not be fetched into a project.
     *
     * @param push The push's name.
     * @param project The project's name.
     * @param words Why, in git's words, which carry the remote's output.
     * @return The text, every outside part of it as text.
     */
    static String cannotFetch(String push, String project, @Nullable String words) {
        return "Cannot fetch "
                + escaped(push)
                + " into "
                + escaped(project)
                + ": "
                + escaped(String.valueOf(words));
    }

    /**
     * Returns text that IntelliJ's markup shows as it is: the one escape for every piece of markup
     * the plugin builds, notices, dialogs and labels alike.
     *
     * @param text The text.
     * @return It, with every character markup reads escaped.
     */
    static String escaped(String text) {
        return text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}

package org.fuin.porelo.intellij.gate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * Which runtime a task ran under and which protection it lacked, as its daemon recorded it. The
 * daemon alone decides whether the task counts as weaker; what it leaves out is said as not known,
 * never as kept.
 *
 * @param runtime The daemon's word for the runtime; {@code null} where it named none.
 * @param lacks The daemon's word for each protection the task lacked; empty where it named none.
 * @param weaker Whether the task ran with less protection than Porelo's own.
 */
public record Protection(@Nullable String runtime, List<String> lacks, boolean weaker) {

    /** What is known of a task whose daemon says nothing: it counts as the weakest. */
    public static final Protection UNKNOWN = new Protection(null, List.of(), true);

    /** The short mark of a task that counts as weaker, where a line has no room for more. */
    public static final String MARK = "weaker protection";

    /** The most characters of a word this plugin does not know that are shown. */
    private static final int MOST_OF_A_WORD = 64;

    /**
     * One sentence for each protection the contract names, the same as in Porelo's window: what is
     * not kept, never that something has happened.
     */
    static final Map<String, String> SENTENCES = sentences();

    /**
     * Copies the list.
     *
     * @param runtime The runtime's word.
     * @param lacks The missing protections' words.
     * @param weaker Whether the task counts as weaker.
     */
    public Protection {
        lacks = List.copyOf(lacks);
    }

    /**
     * Returns what a daemon said, where anything it left out counts against the task.
     *
     * @param runtime The runtime's word, or {@code null}.
     * @param lacks The missing protections' words, or {@code null}.
     * @param weaker Whether the task counts as weaker; {@code null} counts as weaker.
     * @return It.
     */
    public static Protection of(
            @Nullable String runtime, @Nullable List<String> lacks, @Nullable Boolean weaker) {
        return new Protection(
                runtime, lacks == null ? List.of() : lacks, !Boolean.FALSE.equals(weaker));
    }

    /**
     * Returns everything there is to say of the missing protection, as plain text on one line.
     *
     * @return The words, or {@code null} for a task that does not count as weaker.
     */
    public @Nullable String words() {
        if (!weaker) {
            return null;
        }
        if (runtime == null) {
            return "Its runtime is not known, so no protection is certain.";
        }
        final String under =
                runtime.equals("gvisor")
                        ? "gVisor"
                        : word(runtime, "a runtime the machine did not name");
        final String missing =
                lacks.isEmpty()
                        ? "it did not say what is missing, so no protection is certain."
                        : lacks.stream().map(Protection::sentence).collect(Collectors.joining(" "));
        return "Weaker protection under " + under + ": " + missing;
    }

    private static String sentence(String lacked) {
        final String known = SENTENCES.get(lacked);
        return known != null ? known : word(lacked, "a protection the machine did not name");
    }

    /**
     * Returns a word from outside on one line of a bounded length, every character that would forge
     * a line or hide what it says written out.
     */
    private static String word(String given, String unnamed) {
        if (given.isBlank()) {
            return unnamed;
        }
        final StringBuilder shown = new StringBuilder();
        int length = 0;
        for (int at = 0; at < given.length(); ) {
            final int character = given.codePointAt(at);
            at += Character.charCount(character);
            final String drawn =
                    character == '\n'
                            ? "\\n"
                            : unsafe(character)
                                    ? String.format("\\u{%04x}", character)
                                    : Character.toString(character);
            length += drawn.codePointCount(0, drawn.length());
            // Never inside a written-out character, whose half would read as the machine's text.
            if (length > MOST_OF_A_WORD) {
                return shown + " … cut";
            }
            shown.append(drawn);
        }
        return shown.toString();
    }

    private static boolean unsafe(int character) {
        return switch (Character.getType(character)) {
            case Character.CONTROL,
                    Character.FORMAT,
                    Character.SURROGATE,
                    Character.LINE_SEPARATOR,
                    Character.PARAGRAPH_SEPARATOR ->
                    true;
            // Drawn as nothing though of another type: joiners, fillers and variation selectors.
            default ->
                    character == 0x034f
                            || character == 0x115f
                            || character == 0x1160
                            || character == 0x17b4
                            || character == 0x17b5
                            || character >= 0x180b && character <= 0x180f
                            || character >= 0x2060 && character <= 0x206f
                            || character == 0x3164
                            || character == 0xffa0
                            || character >= 0xfff0 && character <= 0xfffb
                            || character >= 0xe0000 && character <= 0xe0fff;
        };
    }

    private static Map<String, String> sentences() {
        final Map<String, String> said = new LinkedHashMap<>();
        said.put(
                "keeps_work_over_stop",
                "The files a task wrote may be lost when its container stops.");
        said.put(
                "no_new_privileges",
                "A program in a task may gain privileges it did not start with.");
        said.put(
                "capabilities_dropped",
                "A task's container may hold system capabilities beyond the few Porelo allows.");
        said.put(
                "private_network",
                "A task has no network of its own, where its firewall is loaded.");
        said.put("reaping_init", "Processes left behind inside a task are not cleared away.");
        said.put("memory_limit", "A task has no memory limit.");
        said.put("processor_limit", "A task has no processor limit.");
        said.put("process_limit", "A task has no limit on its number of processes.");
        said.put(
                "egress_enforced",
                "The programs or hooks that block a task's network are missing.");
        said.put("credentials_outside", "A real credential may be inside a task's container.");
        said.put("gate", "A task's work cannot be held at the git gate for a person.");
        said.put("security_label", "The machine's SELinux or AppArmor does not confine this task.");
        return java.util.Collections.unmodifiableMap(said);
    }
}

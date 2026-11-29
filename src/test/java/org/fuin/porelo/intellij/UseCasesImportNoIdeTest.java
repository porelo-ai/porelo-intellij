package org.fuin.porelo.intellij;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The use cases run without an IDE, so they are tested without one: none of their files names a
 * type of IntelliJ, imported or written out in full, but the plain data of {@code
 * com.intellij.diff.util}, which the plain test task loads.
 */
class UseCasesImportNoIdeTest {

    private static final Path USECASE =
            Path.of("src", "main", "java", "org", "fuin", "porelo", "intellij", "usecase");

    /** A name of IntelliJ's, anywhere in a line, but in {@code com.intellij.diff.util}. */
    private static final Pattern IDE = Pattern.compile("com\\.intellij\\.(?!diff\\.util\\.)");

    @Test
    @DisplayName("No file of the use cases names a type of IntelliJ but plain diff data")
    void noUseCaseNamesAnIdeType() throws IOException {
        final List<Path> files;
        try (Stream<Path> walked = Files.walk(USECASE)) {
            files = walked.filter(path -> path.toString().endsWith(".java")).sorted().toList();
        }
        final List<String> named = new ArrayList<>();
        for (final Path file : files) {
            final List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (int at = 0; at < lines.size(); at++) {
                if (IDE.matcher(lines.get(at)).find()) {
                    named.add(file + ":" + (at + 1) + ": " + lines.get(at).strip());
                }
            }
        }

        // A guard that reads no file passes forever: assert that it reads the use cases.
        assertThat(files)
                .as("the files read")
                .contains(USECASE.resolve("Decide.java"), USECASE.resolve("ReadReview.java"));
        assertThat(named).as("the lines that name a type of IntelliJ").isEmpty();
    }
}

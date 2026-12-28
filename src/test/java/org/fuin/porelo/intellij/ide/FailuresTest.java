package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;

import com.intellij.openapi.diagnostic.DefaultLogger;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.intellij.gate.GateException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** A failure only the person is told is gone with its notice; idea.log keeps it. */
class FailuresTest {

    @Test
    @DisplayName("One line holds what was tried and every cause, and the person gets the words")
    void writesOneLineAndGivesTheWords() {
        final List<String> lines = new ArrayList<>();
        final DefaultLogger log =
                new DefaultLogger("test") {
                    @Override
                    public void warn(String message, Throwable failure) {
                        assertThat(failure).as("a stack trace").isNull();
                        lines.add(message);
                    }
                };

        final String words =
                Failures.logged(
                        log,
                        "Reading what waits on lab",
                        new GateException(
                                "Projects failed",
                                new IllegalStateException(
                                        "ssh ended\nwith 255", new IOException("reset"))));

        assertThat(lines)
                .as("the lines written")
                .containsExactly(
                        "Reading what waits on lab failed: Projects failed (ssh ended | with 255;"
                                + " reset)");
        assertThat(words)
                .as("the person's words")
                .isEqualTo("Projects failed (ssh ended\nwith 255; reset)");
    }
}

package org.fuin.porelo.intellij.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** A failure whose cause is lost leaves the person without the other side's own answer. */
class CausesTest {

    @Test
    @DisplayName("A failure three deep says its innermost reason, and says it once")
    void saysTheInnermostReasonOnce() {
        final IOException reset = new IOException("Connection reset by peer");
        final IllegalStateException middle = new IllegalStateException("the call broke off", reset);
        final GateException outer = new GateException("Projects failed", middle);

        assertThat(Causes.words(outer))
                .as("the words of the whole chain")
                .isEqualTo("Projects failed (the call broke off; Connection reset by peer)");
        assertThat(Causes.words(new GateException(Causes.words(outer), outer)))
                .as("a wrapper that says its cause already")
                .isEqualTo("Projects failed (the call broke off; Connection reset by peer)");
    }

    @Test
    @DisplayName("Causes that name each other end instead of being read forever")
    void endsWhereCausesNameEachOther() {
        final IllegalStateException one = new IllegalStateException("one");
        final IllegalStateException other = new IllegalStateException("other", one);
        one.initCause(other);

        assertThat(Causes.words(one)).as("the words").isEqualTo("one (other)");
    }

    @Test
    @DisplayName("A password in an address git repeats is left out")
    void leavesAPasswordOut() {
        assertThat(
                        Causes.words(
                                new IllegalStateException(
                                        "unable to access 'https://me:s3cret@forge.example/r'")))
                .as("the words a log keeps")
                .isEqualTo("unable to access 'https://***@forge.example/r'");
    }
}

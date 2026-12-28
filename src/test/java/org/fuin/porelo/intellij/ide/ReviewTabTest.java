package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.intellij.gate.GateException;
import org.fuin.porelo.intellij.gate.MovedSinceReviewException;
import org.fuin.porelo.intellij.usecase.ReadReview;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Reading a review for its tab, and what a push that moved meanwhile asks for. */
class ReviewTabTest {

    @Test
    @DisplayName(
            "A push that moved while its review was read asks for what waits to be read again, and says it moved")
    void aMovedPushAsksForANewRead() {
        final AtomicInteger asked = new AtomicInteger();
        final ReadReview.MovedWhileRead moved =
                new ReadReview.MovedWhileRead(
                        "app",
                        new MovedSinceReviewException(
                                "app",
                                "0123456789abcdef0123456789abcdef01234567",
                                "9119cf0a6a99d1e2b3c4d5e6f708192a3b4c5d6e",
                                new IllegalStateException("refused")));

        assertThatThrownBy(
                        () ->
                                ReviewTab.readAgainIfMoved(
                                        () -> {
                                            throw moved;
                                        },
                                        asked::incrementAndGet))
                .as("what the read throws")
                .isSameAs(moved);
        assertThat(asked).as("reads of what waits asked for").hasValue(1);
    }

    @Test
    @DisplayName("A read that fails otherwise asks for no new read of what waits")
    void anotherFailureAsksForNoNewRead() {
        final AtomicInteger asked = new AtomicInteger();

        assertThatThrownBy(
                        () ->
                                ReviewTab.readAgainIfMoved(
                                        () -> {
                                            throw new GateException("unreachable");
                                        },
                                        asked::incrementAndGet))
                .isInstanceOf(GateException.class)
                .isNotInstanceOf(ReadReview.MovedWhileRead.class);
        assertThat(asked).as("reads of what waits asked for").hasValue(0);
    }
}

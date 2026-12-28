package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.stream.Stream;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** A stream opened again too often floods a daemon that is down; one too late misses a push. */
class ReopeningTest {

    @Test
    @DisplayName("Each wait is twice the last up to a minute, and an answer starts it over")
    void waitsLongerUntilAnAnswer() {
        final Reopening reopening = new Reopening();

        assertThat(
                        Stream.generate(() -> reopening.next(LimitFactors.DEFAULT))
                                .limit(5)
                                .map(Duration::toSeconds))
                .as("the waits while nothing is delivered")
                .containsExactly(10L, 20L, 40L, 60L, 60L);
        reopening.delivered();
        assertThat(reopening.next(LimitFactors.parse("retries=3.0")))
                .as("the wait after an answer, on a machine whose retries wait three times as long")
                .isEqualTo(Duration.ofSeconds(30));
    }
}

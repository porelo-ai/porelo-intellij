package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Ends work in the background when the person presses Cancel on its progress. */
class CancellableTest {

    @Test
    @DisplayName(
            "Cancel interrupts the work and ends the task once the work has ended, within seconds")
    void cancelInterruptsTheWork() throws InterruptedException {
        final EmptyProgressIndicator indicator = indicator();
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch interrupted = new CountDownLatch(1);
        Thread.ofVirtual()
                .start(
                        () -> {
                            try {
                                started.await();
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                                return;
                            }
                            indicator.cancel();
                        });

        final long before = System.nanoTime();
        assertThatThrownBy(
                        () ->
                                Cancellable.run(
                                        indicator,
                                        () -> {
                                            started.countDown();
                                            try {
                                                Thread.sleep(Duration.ofMinutes(10));
                                            } catch (InterruptedException ex) {
                                                interrupted.countDown();
                                            }
                                            return "never";
                                        }))
                .isInstanceOf(ProcessCanceledException.class);

        assertThat(Duration.ofNanos(System.nanoTime() - before))
                .as("how long the cancelled task took to end")
                .isLessThan(Duration.ofSeconds(5));
        assertThat(interrupted.getCount())
                .as("whether the work was interrupted and had ended when the task ended")
                .isZero();
    }

    @Test
    @DisplayName("Work that ends gives its result")
    void workThatEndsGivesItsResult() {
        assertThat(Cancellable.run(indicator(), () -> "read")).isEqualTo("read");
    }

    @Test
    @DisplayName("Work that fails throws its own failure, which says why")
    void workThatFailsThrowsItsFailure() {
        assertThatThrownBy(
                        () ->
                                Cancellable.run(
                                        indicator(),
                                        () -> {
                                            throw new IllegalStateException("git ended with 128");
                                        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("git ended with 128");
    }

    // Without a running IDE there is no application to ask for its modality, so the test names it.
    private static EmptyProgressIndicator indicator() {
        return new EmptyProgressIndicator(ModalityState.nonModal());
    }
}

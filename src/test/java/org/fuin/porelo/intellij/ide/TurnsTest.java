package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Two reads of one machine at once could show its older answer last. */
@Timeout(30)
class TurnsTest {

    @Test
    @DisplayName(
            "One machine's work runs in turn, asked for several times meanwhile it runs once more, and another machine waits for none of it")
    void runsOneMachinesWorkInTurn() throws Exception {
        final Turns turns = new Turns("test ");
        final List<String> ran = new CopyOnWriteArrayList<>();
        final CountDownLatch goOn = new CountDownLatch(1);
        final CountDownLatch other = new CountDownLatch(1);
        final CountDownLatch last = new CountDownLatch(1);

        turns.ask(
                "silent",
                () -> {
                    ran.add("first");
                    await(goOn);
                    ran.add("first ended");
                });
        turns.ask("silent", () -> ran.add("second"));
        turns.ask(
                "silent",
                () -> {
                    ran.add("third");
                    last.countDown();
                });
        turns.ask("answering", other::countDown);
        assertThat(other.await(10, TimeUnit.SECONDS))
                .as("whether another machine's work ran meanwhile")
                .isTrue();
        goOn.countDown();
        assertThat(last.await(10, TimeUnit.SECONDS)).as("whether the last asked for ran").isTrue();

        assertThat(ran).as("what ran").containsExactly("first", "first ended", "third");
    }

    @Test
    @DisplayName("Once it ends, what runs is interrupted and nothing more runs")
    void endsWhatRuns() throws Exception {
        final Turns turns = new Turns("test ");
        final CountDownLatch runs = new CountDownLatch(1);
        final CountDownLatch interrupted = new CountDownLatch(1);
        final List<String> ran = new CopyOnWriteArrayList<>();
        turns.ask(
                "one",
                () -> {
                    runs.countDown();
                    try {
                        Thread.sleep(60_000);
                    } catch (InterruptedException ex) {
                        interrupted.countDown();
                    }
                });
        await(runs);

        turns.end();
        turns.ask("two", () -> ran.add("two"));

        assertThat(interrupted.await(10, TimeUnit.SECONDS)).as("whether it was ended").isTrue();
        Thread.sleep(100);
        assertThat(ran).as("what ran after the end").isEmpty();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}

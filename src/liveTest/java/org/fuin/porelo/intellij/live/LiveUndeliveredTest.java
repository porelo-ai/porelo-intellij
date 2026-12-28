package org.fuin.porelo.intellij.live;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.gate.HeldItem;
import org.fuin.porelo.intellij.gate.HeldState;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.machine.Tunnel;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Releases a held item of a real task at a forge that does not take it: {@code
 * PORELO_LIVE_UNDELIVERED_TASK} on {@code PORELO_LIVE_HOST} holds an outgoing comment, and its
 * forge refuses every write until a held text says {@value #LOSE}, from when on it loses the answer
 * to each. The test takes the item off the list, so the task is set up anew for each run.
 */
@Tag("live")
class LiveUndeliveredTest {

    private static final String LOSE = "lose the answer";

    private static final Duration PATIENCE = Duration.ofSeconds(100);

    @TempDir Path runtime;

    private static String env(String name) {
        final String value = System.getenv(name);
        assertThat(value).as("the environment variable " + name).isNotBlank();
        return value;
    }

    @Test
    @DisplayName(
            "A released item the forge refuses comes back with a new revision, and one whose answer is lost is only taken off the list")
    void followsAReleaseThatDoesNotArrive() throws Exception {
        final Machine machine =
                Machine.overSsh(
                        "live",
                        env("PORELO_LIVE_HOST"),
                        env("PORELO_LIVE_SOCKET"),
                        Path.of(env("PORELO_LIVE_SSH_CONFIG")));
        final String task = env("PORELO_LIVE_UNDELIVERED_TASK");
        final BlockingQueue<HeldState> states = new LinkedBlockingQueue<>();

        try (Tunnel tunnel = Tunnel.raise(machine, runtime, List.of("ssh"), LimitFactors.DEFAULT);
                Gate stream = LiveGates.opened(tunnel.socket());
                Gate gate = LiveGates.opened(tunnel.socket())) {
            Thread.ofVirtual()
                    .start(
                            () -> {
                                try {
                                    stream.watchHeld(states::add);
                                } catch (RuntimeException ex) {
                                    // Closed at the test's end; a stream lost before starves it.
                                }
                            });
            final HeldItem item =
                    gate.heldItems(task).items().stream()
                            .filter(one -> one.editable() && one.undelivered() == null)
                            .findFirst()
                            .orElseThrow(() -> new AssertionError("no comment held by " + task));
            final @Nullable String first = revision(states, task, null);

            gate.decideItem(item, HeldItem.Decision.RELEASE);
            final HeldItem refused = back(gate, task, item.id());
            final @Nullable String second = revision(states, task, first);

            assertThat(refused.undelivered().outcome()).as("the outcome").isEqualTo("refused");
            assertThat(refused.undelivered().reason()).as("why").isNotBlank();
            assertThat(refused.digest()).as("its digest").isEqualTo(item.digest());

            gate.decideItem(refused, HeldItem.Decision.RELEASE);
            revision(states, task, second);
            HeldItem now = gate.editItem(back(gate, task, item.id()), "Changed, now " + LOSE);

            assertThat(now.undelivered())
                    .as("how the release ended, after the text was changed")
                    .isEqualTo(refused.undelivered());

            // The forge may refuse once more until it sees the text.
            for (int i = 0; i < 10 && !now.mayStand(); i++) {
                gate.decideItem(now, HeldItem.Decision.RELEASE);
                now = back(gate, task, item.id());
            }
            final HeldItem unknown = now;
            assertThat(unknown.undelivered())
                    .as("a release whose answer was lost")
                    .isEqualTo(new HeldItem.Undelivered("unknown", null));
            assertThatThrownBy(() -> gate.decideItem(unknown, HeldItem.Decision.RELEASE))
                    .as("a second release of it")
                    .isInstanceOf(IllegalArgumentException.class);

            gate.decideItem(unknown, HeldItem.Decision.REFUSE);

            assertThat(gate.heldItems(task).items())
                    .as("the items after it was taken off the list")
                    .extracting(HeldItem::id)
                    .doesNotContain(item.id());
        }
    }

    // While it is being sent it is not listed.
    private static HeldItem back(Gate gate, String task, String id) throws InterruptedException {
        final long end = System.nanoTime() + PATIENCE.toNanos();
        while (System.nanoTime() < end) {
            for (final HeldItem one : gate.heldItems(task).items()) {
                if (one.id().equals(id) && one.undelivered() != null) {
                    return one;
                }
            }
            Thread.sleep(300);
        }
        throw new AssertionError("item " + id + " did not come back within " + PATIENCE);
    }

    /** Waits until the stream names a revision of the task's list other than the one before. */
    private static String revision(
            BlockingQueue<HeldState> states, String task, @Nullable String before)
            throws InterruptedException {
        final long end = System.nanoTime() + PATIENCE.toNanos();
        while (System.nanoTime() < end) {
            final @Nullable HeldState state = states.poll(1, TimeUnit.SECONDS);
            final @Nullable String now = state == null ? null : state.revisions().get(task);
            if (now != null && !now.equals(before)) {
                return now;
            }
        }
        throw new AssertionError("no revision after " + before + " within " + PATIENCE);
    }
}

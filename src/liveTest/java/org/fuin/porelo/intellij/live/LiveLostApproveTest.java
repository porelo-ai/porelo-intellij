package org.fuin.porelo.intellij.live;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.intellij.gate.FailureLog;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.gate.WaitingReader;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.machine.Tunnel;
import org.fuin.porelo.intellij.usecase.Decide;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Approves a push at a real daemon over a connection cut once the call has gone - run alone, as
 * {@code ./gradlew liveTest}, never in the build.
 *
 * <p>The machine is the one {@code LiveGateTest} names; {@code PORELO_LIVE_CUT_TASK} is a task
 * there whose push waits. The push may be forwarded, so it is set up anew for each run.
 */
@Tag("live")
class LiveLostApproveTest {

    @TempDir Path runtime;

    private static String env(String name) {
        final String value = System.getenv(name);
        assertThat(value).as("the environment variable " + name).isNotBlank();
        return value;
    }

    @Test
    @DisplayName(
            "An Approve whose connection is cut after it went is sent once, and what is said is what the daemon lists then")
    void aCutApproveSaysWhatWaits() throws Exception {
        final Machine machine =
                Machine.overSsh(
                        "live",
                        env("PORELO_LIVE_HOST"),
                        env("PORELO_LIVE_SOCKET"),
                        Path.of(env("PORELO_LIVE_SSH_CONFIG")));
        final String task = env("PORELO_LIVE_CUT_TASK");
        try (Tunnel tunnel = Tunnel.raise(machine, runtime, List.of("ssh"), LimitFactors.DEFAULT);
                ServerSocketChannel cutting =
                        ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            final Path between = runtime.resolve("cut.sock");
            cutting.bind(UnixDomainSocketAddress.of(between));
            final AtomicBoolean cut = new AtomicBoolean();
            final Thread relay =
                    Thread.ofVirtual().start(() -> relay(cutting, tunnel.socket(), cut));
            final Waiting.Entry entry = waiting(machine, tunnel, task).getFirst();
            final AtomicInteger opened = new AtomicInteger();
            final Decide decide =
                    new Decide(
                            any -> {
                                if (opened.getAndIncrement() > 0) {
                                    return LiveGates.opened(tunnel.socket());
                                }
                                final var gate = LiveGates.opened(between);
                                cut.set(true);
                                return gate;
                            },
                            FailureLog.NONE);

            final Decide.Approval approval = decide.approve(entry, "");
            final boolean waits = !waiting(machine, tunnel, task).isEmpty();

            System.out.println("LIVE " + approval + ", waits after it: " + waits);
            assertThat(approval)
                    .as("what came of it")
                    .isInstanceOfSatisfying(
                            Decide.Lost.class,
                            lost -> {
                                assertThat(lost.words())
                                        .as("what is said")
                                        .startsWith("The answer to Approve was lost: ");
                                if (lost.waitsNoMore()) {
                                    assertThat(waits).as("whether it still waits").isFalse();
                                }
                            });
            cutting.close();
            relay.join();
        }
    }

    private static List<Waiting.Entry> waiting(Machine machine, Tunnel tunnel, String task) {
        return WaitingReader.read(List.of(machine), any -> LiveGates.opened(tunnel.socket()))
                .pushes()
                .stream()
                .filter(push -> push.push().name().equals(task))
                .toList();
    }

    // One connection: passes both ways until told to cut, then passes one more message on and
    // closes before its answer.
    private static void relay(ServerSocketChannel from, Path to, AtomicBoolean cut) {
        try (SocketChannel client = from.accept();
                SocketChannel daemon = SocketChannel.open(UnixDomainSocketAddress.of(to))) {
            final Thread back =
                    Thread.ofVirtual()
                            .start(
                                    () -> {
                                        try {
                                            pass(daemon, client, cut);
                                        } catch (IOException ex) {
                                            // Cut.
                                        }
                                    });
            pass(client, daemon, new AtomicBoolean());
            back.join();
        } catch (IOException ex) {
            // Cut.
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private static void pass(SocketChannel from, SocketChannel to, AtomicBoolean cut)
            throws IOException {
        final ByteBuffer bytes = ByteBuffer.allocate(65536);
        while (from.read(bytes.clear()) >= 0) {
            if (cut.get()) {
                to.close();
                from.close();
                return;
            }
            bytes.flip();
            while (bytes.hasRemaining()) {
                to.write(bytes);
            }
        }
    }
}

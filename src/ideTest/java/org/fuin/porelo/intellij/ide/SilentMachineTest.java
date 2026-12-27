package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.common.ThreadLeakTracker;
import com.intellij.testFramework.junit5.TestApplication;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.contracts.http.standin.HttpStandIn;
import org.fuin.porelo.intellij.machine.Machines;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * The tabs start the watch on the event thread: one that waits there for a machine's answer freezes
 * the whole IDE for as long as that machine is silent.
 */
@TestApplication
class SilentMachineTest {

    @TempDir Path dir;

    @BeforeAll
    static void virtualThreadsStay() {
        ThreadLeakTracker.longRunningThreadCreated(
                ApplicationManager.getApplication(),
                "MasterPoller",
                "VirtualThread-unblocker",
                "ForkJoinPool-1-");
    }

    @Test
    @Timeout(60)
    @DisplayName("Opening waits for no machine that is silent, and one that answers later is shown")
    void waitsForNoSilentMachine() throws Exception {
        final Machines machines =
                new Machines(Map.of("XDG_RUNTIME_DIR", dir.toString()), dir.resolve("home"));
        final Path socket = machines.localSocket();
        Files.createDirectories(socket.getParent());
        final PoreloWatch watch = new PoreloWatch(() -> machines);
        try {
            try (ServerSocketChannel silent =
                    ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
                silent.bind(UnixDomainSocketAddress.of(socket));
                watch.start();
                // Taken and never answered: the read now waits for this machine.
                try (SocketChannel asked = silent.accept()) {
                    assertThat(asked.isConnected()).as("whether the machine was asked").isTrue();
                    CompletableFuture.runAsync(watch::start).get(5, TimeUnit.SECONDS);
                    assertThat(watch.last())
                            .as("what is shown while the machine is silent")
                            .isEqualTo(Snapshot.NONE);
                }
            }
            await(watch, 1);
            assertThat(watch.last().waiting().silent().getFirst().why())
                    .as("what is said of the machine that did not answer")
                    .startsWith("does not answer: ");
            Files.deleteIfExists(socket);
            try (HttpStandIn answering = HttpStandIn.at(socket)) {
                answering.on(
                        org.fuin.porelo.contracts.daemon.machine.Operation.LIMITS,
                        (received, answer) ->
                                answer.document(
                                        Map.of(
                                                "line",
                                                "services=1.0,machines=1.0,polling=1.0,retries=1.0",
                                                "services",
                                                1.0,
                                                "machines",
                                                1.0,
                                                "polling",
                                                1.0,
                                                "retries",
                                                1.0)));
                answering.on(
                        org.fuin.porelo.contracts.daemon.taskcontrol.Operation.PROJECTS,
                        (received, answer) -> answer.document(Map.of("projects", List.of())));
                watch.readNow();
                await(watch, 0);
            }
        } finally {
            watch.dispose();
        }
    }

    @Test
    @Timeout(60)
    @DisplayName("Opening waits for nothing that is done with an answer, such as asking git")
    void waitsForNoListener() throws Exception {
        final Machines machines =
                new Machines(Map.of("XDG_RUNTIME_DIR", dir.toString()), dir.resolve("home"));
        final PoreloWatch watch = new PoreloWatch(() -> machines);
        final CountDownLatch told = new CountDownLatch(1);
        final CountDownLatch goOn = new CountDownLatch(1);
        final Disposable parent = Disposer.newDisposable();
        watch.listen(
                snapshot -> {
                    told.countDown();
                    try {
                        goOn.await();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                },
                parent);
        try {
            watch.readNow();
            told.await();
            CompletableFuture.runAsync(watch::start).get(5, TimeUnit.SECONDS);
        } finally {
            goOn.countDown();
            Disposer.dispose(parent);
            watch.dispose();
        }
    }

    // The test's own limit ends a wait for what never comes.
    private static void await(PoreloWatch watch, int silent) throws InterruptedException {
        while (watch.last().at() == null || watch.last().waiting().silent().size() != silent) {
            Thread.sleep(20);
        }
    }
}

package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;

import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.contracts.daemon.gate.Operation;
import org.fuin.porelo.contracts.http.standin.HttpStandIn;
import org.fuin.porelo.intellij.DaemonDocuments;
import org.fuin.porelo.intellij.gate.Waiting;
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
                    assertThat(watch.last().at())
                            .as("when something was read, while the machine is silent")
                            .isNull();
                    assertThat(watch.last().waiting())
                            .as("what is shown meanwhile")
                            .isEqualTo(Waiting.NONE);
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

    @Test
    @Timeout(120)
    @DisplayName(
            "While one machine is silent, what waits on another is shown and a new push there announced; the silent one is waited on, then paused, and shown as before once it answers")
    void aSilentMachineDelaysNoOther() throws Exception {
        final Path file = dir.resolve("config/porelo-connections/connections.json");
        Files.createDirectories(file.getParent());
        final Path silentSocket = dir.resolve("silent.sock");
        final Path otherSocket = dir.resolve("other.sock");
        Files.writeString(
                file,
                """
                {"version": 1, "connections": [
                  {"name": "silent", "kind": "socket", "socket": "%s"},
                  {"name": "other", "kind": "socket", "socket": "%s"}
                ]}
                """
                        .formatted(silentSocket, otherSocket));
        final Machines machines =
                new Machines(
                        Map.of(
                                "XDG_RUNTIME_DIR",
                                dir.toString(),
                                "XDG_CONFIG_HOME",
                                dir.resolve("config").toString()),
                        dir.resolve("home"));
        final AtomicInteger waiting = new AtomicInteger(1);
        final List<String> noticed = new CopyOnWriteArrayList<>();
        final Disposable parent = Disposer.newDisposable();
        ApplicationManager.getApplication()
                .getMessageBus()
                .connect(parent)
                .subscribe(
                        Notifications.TOPIC,
                        new Notifications() {
                            @Override
                            public void notify(Notification notification) {
                                noticed.add(
                                        notification.getTitle() + "|" + notification.getContent());
                            }
                        });
        final PoreloWatch watch = new PoreloWatch(() -> machines);
        try (HttpStandIn other = HttpStandIn.at(otherSocket)) {
            answers(other, waiting);
            try (ServerSocketChannel silent =
                    ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
                silent.bind(UnixDomainSocketAddress.of(silentSocket));
                watch.readNow();
                until(() -> watch.last().waiting().pushes().size() == 1);
                until(() -> said(watch, "silent").contains("silent is waited on"));
                until(() -> said(watch.held(), "silent").contains("silent is waited on"));

                waiting.set(2);
                watch.readNow();
                until(() -> watch.last().waiting().pushes().size() == 2);
                until(() -> noticed.stream().anyMatch(one -> one.contains("push-2")));
                assertThat(noticed)
                        .as("the notices, the first answer summed up")
                        .hasSize(2)
                        .first()
                        .isEqualTo("One push waits for review|On other");
                assertThat(said(watch, "silent"))
                        .as("the machine not answered yet")
                        .contains("silent is waited on");
            }
            until(() -> said(watch, "silent").contains("silent is paused until "));
            until(() -> said(watch.held(), "silent").contains("silent is paused until "));

            Files.deleteIfExists(silentSocket);
            try (HttpStandIn back = HttpStandIn.at(silentSocket)) {
                answers(back, new AtomicInteger(1));
                Thread.sleep(500);
                assertThat(back.received()).as("calls to a paused machine").isEmpty();
                watch.readHeldAgain();
                until(
                        () ->
                                said(watch, "silent").isEmpty()
                                        && said(watch.held(), "silent").isEmpty());
                until(() -> watch.last().waiting().pushes().size() == 3);
            }
        } finally {
            watch.dispose();
            Disposer.dispose(parent);
        }
    }

    private static String said(PoreloWatch watch, String machine) {
        return watch.last().waiting().silent().stream()
                .filter(one -> one.machine().equals(machine))
                .map(Waiting.Silent::line)
                .collect(java.util.stream.Collectors.joining());
    }

    private static String said(Held held, String machine) {
        final Waiting.Silent silent = held.unreadable().get(machine);
        return silent == null ? "" : Held.said(silent);
    }

    private static void until(java.util.function.BooleanSupplier reached)
            throws InterruptedException {
        while (!reached.getAsBoolean()) {
            Thread.sleep(20);
        }
    }

    /** Answers what the watch asks; the pushes that wait are as many as the number says. */
    private static void answers(HttpStandIn daemon, AtomicInteger waiting) {
        daemon.on(
                org.fuin.porelo.contracts.daemon.machine.Operation.LIMITS,
                (received, answer) ->
                        answer.document(
                                DaemonDocuments.limits(
                                        Map.of(
                                                "line",
                                                "services=0.4,machines=1.0,polling=1.0,retries=1.0"))));
        daemon.on(
                org.fuin.porelo.contracts.daemon.taskcontrol.Operation.PROJECTS,
                (received, answer) ->
                        answer.document(
                                DaemonDocuments.projects(
                                        Map.of(
                                                "projects",
                                                List.of(
                                                        Map.of(
                                                                "name",
                                                                "p",
                                                                "pending",
                                                                waiting.get(),
                                                                "repositories",
                                                                List.of(
                                                                        Map.of(
                                                                                "name",
                                                                                "r",
                                                                                "own",
                                                                                true,
                                                                                "upstream",
                                                                                "u",
                                                                                "pending",
                                                                                waiting
                                                                                        .get()))))))));
        daemon.on(
                Operation.PENDING,
                (received, answer) ->
                        answer.document(
                                DaemonDocuments.pending(
                                        Map.of(
                                                "mirror",
                                                "/m",
                                                "mode",
                                                "gatekeeping",
                                                "seededFrom",
                                                "",
                                                "pending",
                                                java.util.stream.IntStream.rangeClosed(
                                                                1, waiting.get())
                                                        .mapToObj(
                                                                push ->
                                                                        Map.of(
                                                                                "name",
                                                                                "push-" + push,
                                                                                "commit",
                                                                                "9119cf0a6a99d1e2b3c4d5e6f708192a3b4c5d6e",
                                                                                "subject",
                                                                                "s",
                                                                                "waiting",
                                                                                "w",
                                                                                "at",
                                                                                "2026-10-07T16:00:0"
                                                                                        + push
                                                                                        + "Z",
                                                                                "fetch",
                                                                                "f"))
                                                        .toList()))));
        daemon.on(
                Operation.REVIEW,
                (received, answer) ->
                        answer.document(
                                Map.of(
                                        "diff", "", "log", "", "asked", "", "base", "", "files",
                                        List.of())));
        daemon.on(
                Operation.HELD_ITEMS,
                (received, answer) -> answer.document(Map.of("items", List.of())));
    }

    // The test's own limit ends a wait for what never comes.
    private static void await(PoreloWatch watch, int silent) throws InterruptedException {
        while (watch.last().at() == null || watch.last().waiting().silent().size() != silent) {
            Thread.sleep(20);
        }
    }
}

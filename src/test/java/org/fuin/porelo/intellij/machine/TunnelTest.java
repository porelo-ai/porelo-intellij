package org.fuin.porelo.intellij.machine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Raises tunnels with a stand-in for ssh in a process of its own, so what is asked of ssh and what
 * the plugin does with its answer are both seen.
 */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason =
                "a tunnel forwards to a unix socket with ssh -L, which the plugin raises on Linux only; Windows relays over ssh instead")
class TunnelTest {

    private static final Path CONFIG = Path.of("/home/dev/.config/porelo/ssh/build1.conf");

    private static final Machine BUILD1 =
            Machine.overSsh("build 1", "build1", "/run/user/1001/porelo/porelod.sock", CONFIG);

    @TempDir Path dir;

    private List<String> ssh(String does) {
        final String java = ProcessHandle.current().info().command().orElseThrow();
        // Its source file, which java runs as it is: the test's class path is longer than one
        // command line may be.
        return List.of(
                java,
                Path.of("src/test/java", FakeSsh.class.getName().replace('.', '/') + ".java")
                        .toString(),
                does,
                dir.resolve("args").toString());
    }

    @Test
    @DisplayName(
            "The tunnel forwards the remote socket to the plugin's own, owner-only, and asks ssh for no prompt")
    void forwardsToThePluginsOwnSocket() throws IOException {
        try (Tunnel tunnel = Tunnel.raise(BUILD1, dir, ssh("forward"), LimitFactors.DEFAULT)) {
            assertThat(tunnel.socket())
                    .as("the plugin's end")
                    .isEqualTo(Tunnel.socketFor(dir, BUILD1));
            assertThat(tunnel.up()).as("whether ssh runs").isTrue();
            assertThat(
                            PosixFilePermissions.toString(
                                    Files.getPosixFilePermissions(tunnel.socket())))
                    .as("who may use the socket")
                    .isEqualTo("rw-------");
            assertThat(Files.readAllLines(dir.resolve("args"), StandardCharsets.UTF_8))
                    .as("what ssh was given")
                    .containsExactly(
                            "-F",
                            CONFIG.toString(),
                            "-N",
                            "-o",
                            "BatchMode=yes",
                            "-o",
                            "ExitOnForwardFailure=yes",
                            "-o",
                            "ServerAliveInterval=15",
                            "-o",
                            "ControlMaster=no",
                            "-o",
                            "ControlPath=none",
                            "-L",
                            Tunnel.socketFor(dir, BUILD1) + ":/run/user/1001/porelo/porelod.sock",
                            "--",
                            "build1");
        }
        assertThat(Tunnel.socketFor(dir, BUILD1))
                .as("the socket once the tunnel is closed")
                .doesNotExist();
    }

    @Test
    @DisplayName(
            "Closing the tunnel lets ssh end on its own, so it can end what it started, such as a proxy command")
    void letsSshEndOnItsOwn() throws IOException {
        try (Tunnel tunnel = Tunnel.raise(BUILD1, dir, ssh("forward"), LimitFactors.DEFAULT)) {
            assertThat(tunnel.up()).as("whether ssh runs").isTrue();
        }
        assertThat(dir.resolve("args.ended"))
                .as("what ssh left once it could end on its own, after the tunnel was closed")
                .exists();
    }

    @Test
    @DisplayName("When ssh refuses, its own words are said")
    void saysWhatSshSaid() {
        assertThatThrownBy(() -> Tunnel.raise(BUILD1, dir, ssh("refuse"), LimitFactors.DEFAULT))
                .as("a refused host key")
                .isInstanceOf(UnreachedException.class)
                .hasMessageContaining("exit code 255")
                .hasMessageContaining("Host key verification failed.");
    }

    @Test
    @DisplayName(
            "ssh that never forwards is ended after the wait, so no ssh is left running for a tunnel that never came up")
    void endsSshThatNeverForwards() throws InterruptedException {
        assertThatThrownBy(() -> Tunnel.raise(BUILD1, dir, ssh("hang"), Duration.ofMillis(1500)))
                .as("a tunnel that does not come up")
                .isInstanceOf(UnreachedException.class)
                .hasMessageContaining(
                        "did not forward /run/user/1001/porelo/porelod.sock within 1500 ms");
        List<ProcessHandle> left = fakeSsh(dir);
        for (int tries = 0; tries < 100 && !left.isEmpty(); tries++) {
            Thread.sleep(100);
            left = fakeSsh(dir);
        }
        assertThat(left).as("the ssh started for it, still running").isEmpty();
    }

    @Test
    @DisplayName(
            "When the IDE is killed, the ssh it raised ends with it and the next start can raise the tunnel again")
    void endsSshWhenTheIdeIsKilled() throws IOException, InterruptedException {
        final Process ide = startIde();
        final List<ProcessHandle> started;
        try {
            started = tunnelOf(ide);
        } finally {
            ide.destroyForcibly();
        }
        ide.waitFor();
        assertEnded(started);
        try (Tunnel again = Tunnel.raise(BUILD1, dir, ssh("forward"), LimitFactors.DEFAULT)) {
            assertThat(again.up()).as("whether the tunnel raised after the kill runs").isTrue();
        }
    }

    @Test
    @EnabledOnOs(
            value = OS.LINUX,
            disabledReason = "the pipe is opened again through /proc, which only Linux has")
    @DisplayName(
            "When the IDE is killed while another program still holds the IDE's end of the tunnel's pipe, ssh ends with the IDE")
    void endsSshWhenTheIdeIsKilledWhileAnotherProgramHoldsItsPipe()
            throws IOException, InterruptedException {
        final Process ide = startIde();
        final List<ProcessHandle> started;
        Process holder = null;
        try {
            started = tunnelOf(ide);
            final long watchdog =
                    ide.children()
                            .filter(child -> child.info().command().orElse("").endsWith("sh"))
                            .findFirst()
                            .orElseThrow()
                            .pid();
            // As a program the IDE starts outside the JDK would, which inherits the pipe's write
            // end: the pipe the watchdog reads, opened again for writing.
            holder =
                    new ProcessBuilder(
                                    "/bin/sh",
                                    "-c",
                                    "exec 7>/proc/" + watchdog + "/fd/0; echo held; exec sleep 60")
                            .redirectError(ProcessBuilder.Redirect.INHERIT)
                            .start();
            assertThat(
                            new BufferedReader(
                                            new InputStreamReader(
                                                    holder.getInputStream(),
                                                    StandardCharsets.UTF_8))
                                    .readLine())
                    .as("what the program holding the pipe said once it held it")
                    .isEqualTo("held");
            ide.destroyForcibly();
            ide.waitFor();
            assertEnded(started);
            assertThat(holder.isAlive())
                    .as("whether the program holding the pipe still held it while ssh ended")
                    .isTrue();
        } finally {
            ide.destroyForcibly();
            if (holder != null) {
                holder.destroyForcibly();
            }
        }
    }

    // The IDE's stand-in, with its tunnel up.
    private Process startIde() throws IOException {
        final List<String> command = new java.util.ArrayList<>();
        command.add(ProcessHandle.current().info().command().orElseThrow());
        // In an argument file: the test's class path is longer than one command line may be.
        final Path classPath = dir.resolve("child.args");
        Files.writeString(
                classPath,
                "-cp\n\"" + System.getProperty("java.class.path") + "\"\n",
                StandardCharsets.UTF_8);
        command.add("@" + classPath);
        command.add(TunnelChild.class.getName());
        command.add(dir.toString());
        command.addAll(ssh("forward"));
        final ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectError(ProcessBuilder.Redirect.INHERIT);
        return builder.start();
    }

    private static List<ProcessHandle> tunnelOf(Process ide) throws IOException {
        final BufferedReader says =
                new BufferedReader(
                        new InputStreamReader(ide.getInputStream(), StandardCharsets.UTF_8));
        assertThat(says.readLine())
                .as("what the IDE said once its tunnel was up")
                .startsWith("up ");
        final List<ProcessHandle> started = ide.descendants().toList();
        assertThat(started).as("the processes the IDE started for its tunnel").isNotEmpty();
        return started;
    }

    private static void assertEnded(List<ProcessHandle> started) throws InterruptedException {
        final long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline && started.stream().anyMatch(ProcessHandle::isAlive)) {
            Thread.sleep(100);
        }
        final List<ProcessHandle> left = started.stream().filter(ProcessHandle::isAlive).toList();
        // A failing run must not leave them running past the suite.
        left.forEach(ProcessHandle::destroyForcibly);
        assertThat(left)
                .as("what of the killed IDE's tunnel still runs after the tunnel's ready time")
                .isEmpty();
    }

    // This test's own: another test's stand-in may still be ending.
    private static List<ProcessHandle> fakeSsh(Path dir) {
        return ProcessHandle.current()
                .descendants()
                .filter(
                        handle -> {
                            final String line = handle.info().commandLine().orElse("");
                            return line.contains("FakeSsh") && line.contains(dir.toString());
                        })
                .toList();
    }

    @Test
    @DisplayName("Something already answering at the plugin's end is left alone, and named")
    void leavesSomethingAnsweringAlone() throws IOException {
        final Path socket = Tunnel.socketFor(dir, BUILD1);
        try (ServerSocketChannel other = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            other.bind(UnixDomainSocketAddress.of(socket));

            assertThatThrownBy(
                            () -> Tunnel.raise(BUILD1, dir, ssh("forward"), LimitFactors.DEFAULT))
                    .as("a socket in use")
                    .isInstanceOf(MachinesException.class)
                    .hasMessageContaining("Something already answers at " + socket);
            assertThat(dir.resolve("args")).as("whether ssh was started").doesNotExist();
        }
    }

    @Test
    @DisplayName(
            "Another machine under the same name gets another socket, so a decision on its way never reaches it")
    void anotherMachineGetsAnotherSocket() {
        final Machine other =
                Machine.overSsh("build 1", "build2", "/run/user/1001/porelo/porelod.sock", CONFIG);

        assertThat(Tunnel.socketFor(dir, other))
                .as("the plugin's end")
                .isNotEqualTo(Tunnel.socketFor(dir, BUILD1));
    }

    @Test
    @DisplayName("A stale socket nothing answers at is replaced")
    void replacesAStaleSocket() throws IOException {
        Files.createFile(Tunnel.socketFor(dir, BUILD1));

        try (Tunnel tunnel = Tunnel.raise(BUILD1, dir, ssh("forward"), LimitFactors.DEFAULT)) {
            assertThat(tunnel.up()).as("whether ssh runs").isTrue();
        }
    }

    @Test
    @DisplayName("A host ssh would read as an option is refused before ssh starts")
    void refusesAHostThatLooksLikeAnOption() {
        final Machine evil =
                Machine.overSsh("evil", "-oProxyCommand=touch /tmp/x", "/r.sock", CONFIG);

        assertThatThrownBy(() -> Tunnel.raise(evil, dir, ssh("forward"), LimitFactors.DEFAULT))
                .as("a host starting with '-'")
                .isInstanceOf(MachinesException.class)
                .hasMessageContaining("which ssh would read as an option");
        assertThat(dir.resolve("args")).as("whether ssh was started").doesNotExist();
    }

    @Test
    @DisplayName("The wait for a tunnel to come up follows the machine's machines factor")
    void waitsForTheTunnelByTheMachinesFactor() {
        assertThatThrownBy(
                        () ->
                                Tunnel.raise(
                                        BUILD1,
                                        dir,
                                        ssh("hang"),
                                        LimitFactors.parse("machines=0.15")))
                .as("a tunnel that does not come up")
                .isInstanceOf(MachinesException.class)
                .hasMessageContaining("within 1500 ms");
    }

    @Test
    @DisplayName(
            "A remote socket ssh's forward could split at a colon is refused before ssh starts")
    void refusesARemoteSocketThatIsNoPlainPath() {
        final Machine sly = Machine.overSsh("sly", "build1", "/x:evil.example:80", CONFIG);

        assertThatThrownBy(() -> Tunnel.raise(sly, dir, ssh("forward"), LimitFactors.DEFAULT))
                .as("a remote socket with a colon")
                .isInstanceOf(MachinesException.class)
                .hasMessageContaining("which ssh could read as more than a path");
        assertThat(dir.resolve("args")).as("whether ssh was started").doesNotExist();
    }
}

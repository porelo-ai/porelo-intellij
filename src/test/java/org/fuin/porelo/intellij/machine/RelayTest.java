package org.fuin.porelo.intellij.machine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.daemon.taskcontrol.Operation;
import org.fuin.porelo.contracts.http.standin.HttpStandIn;
import org.fuin.porelo.intellij.DaemonDocuments;
import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.gate.Project;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Opens relays over ssh with a stand-in for {@code ssh} in a process of its own, which reads the
 * remote command as a shell would and joins it to a stand-in daemon on a real unix socket, so what
 * is asked of ssh and what the plugin reads through it are both seen.
 */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason =
                "its stand-in daemon, porelo-contracts-http-stand-in's HttpStandIn, makes its socket owner-only with POSIX permissions, which Windows has not")
class RelayTest {

    private static final Path CONFIG = Path.of("/home/dev/.config/porelo/ssh/build1.conf");

    @TempDir Path dir;

    private HttpStandIn daemon;

    private Path daemonSocket;

    @BeforeEach
    void startTheDaemon() throws IOException {
        daemonSocket = dir.resolve("porelod.sock");
        daemon = HttpStandIn.at(daemonSocket);
        daemon.on(
                Operation.INFO,
                (received, answering) -> answering.document(DaemonDocuments.info()));
        daemon.on(
                Operation.PROJECTS,
                (received, answering) ->
                        answering.document(
                                DaemonDocuments.projects(
                                        Map.of(
                                                "projects",
                                                List.of(
                                                        Map.of(
                                                                "name",
                                                                "default",
                                                                "securityClass",
                                                                "guarded",
                                                                "file",
                                                                "/home/a/.local/state/porelo/default/project.yml",
                                                                "mirror",
                                                                "",
                                                                "pending",
                                                                0,
                                                                "tasks",
                                                                0,
                                                                "running",
                                                                0,
                                                                "prepared",
                                                                true,
                                                                "preparedState",
                                                                "READY",
                                                                "repositories",
                                                                List.of()))))));
    }

    @AfterEach
    void stopTheDaemon() throws Exception {
        daemon.close();
    }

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
            "A machine over ssh is read through the relay, ssh asked for no prompt and the remote socket quoted as one word")
    void readsTheDaemonOverSsh() throws IOException {
        final Machine build1 =
                Machine.overSsh("build 1", "dev@build1", daemonSocket.toString(), CONFIG);

        try (Relay relay = Relay.overSsh(build1, dir, ssh("connect"), LimitFactors.DEFAULT);
                Gate gate = new Gate(relay.socket())) {
            assertThat(relay.socket())
                    .as("the plugin's end")
                    .isEqualTo(dir.resolve("porelo-intellij-build-1.sock"));
            assertThat(gate.projects())
                    .extracting(Project::name)
                    .as("the projects read over ssh")
                    .containsExactly("default");
        }
        final List<String> once =
                List.of(
                        "-F",
                        CONFIG.toString(),
                        "-T",
                        "-o",
                        "BatchMode=yes",
                        "-o",
                        "ServerAliveInterval=15",
                        "-o",
                        "ControlMaster=no",
                        "-o",
                        "ControlPath=none",
                        "--",
                        "dev@build1",
                        "porelo daemon connect --socket '" + dir + "/porelod.sock'");
        assertThat(Files.readAllLines(dir.resolve("args"), StandardCharsets.UTF_8))
                .as("what ssh was given, in turn: the probe and the gate's connection")
                .containsExactlyElementsOf(
                        java.util.stream.Stream.concat(once.stream(), once.stream()).toList());
        assertThat(dir.resolve("porelo-intellij-build-1.sock"))
                .as("the socket once the relay is closed")
                .doesNotExist();
    }

    @Test
    @DisplayName(
            "A machine ssh cannot reach is refused in ssh's own words, and no end of the plugin's is left")
    void saysWhatSshSaidWhenItCannotReach() {
        final Machine build1 =
                Machine.overSsh("build 1", "dev@build1", daemonSocket.toString(), CONFIG);

        assertThatThrownBy(() -> Relay.overSsh(build1, dir, ssh("refuse"), LimitFactors.DEFAULT))
                .as("a host whose key ssh does not know")
                .isInstanceOf(UnreachedException.class)
                .hasMessage(
                        "Porelo's daemon in 'build 1' does not answer through ssh to dev@build1"
                                + " (exit code 255): Host key verification failed.");
        assertThat(dir.toFile().list())
                .as("what is left beside the daemon's socket and ssh's arguments")
                .containsExactlyInAnyOrder("porelod.sock", "args", "args.ended");
    }

    @Test
    @DisplayName(
            "A remote socket that is not plain path characters is refused before ssh runs, as no remote shell may read it as a command")
    void refusesARemoteSocketAShellCouldReadAsACommand() {
        // Single quotes hold under a POSIX shell, but fish ends them at \', and Windows' own
        // quoting
        // may not keep a " in one argument.
        for (final String remote :
                List.of(
                        "/run/a\\' ; id #",
                        "/run/a\" && id #",
                        "/run/a;id",
                        "/run/a b",
                        "/run/$(id)")) {
            assertThatThrownBy(
                            () ->
                                    Relay.overSsh(
                                            Machine.overSsh("sly", "dev@build1", remote, CONFIG),
                                            dir,
                                            ssh("connect"),
                                            LimitFactors.DEFAULT))
                    .as("the remote socket " + remote)
                    .isInstanceOf(MachinesException.class)
                    .hasMessageContaining("which the remote shell could read as more than a path");
        }
        assertThat(dir.resolve("args")).as("whether ssh was started").doesNotExist();
    }

    @Test
    @DisplayName("A host that ssh would read as one of its options is refused before ssh runs")
    void refusesAHostThatReadsAsAnOption() {
        final Machine sly =
                Machine.overSsh("sly", "-oProxyCommand=touch", daemonSocket.toString(), CONFIG);

        assertThatThrownBy(() -> Relay.overSsh(sly, dir, ssh("connect"), LimitFactors.DEFAULT))
                .as("a host that starts with '-'")
                .isInstanceOf(MachinesException.class)
                .hasMessageContaining("which ssh would read as an option");
        assertThat(dir.resolve("args")).as("whether ssh was started").doesNotExist();
    }

    @Test
    @DisplayName("The wait for a relay's daemon to answer follows the machine's machines factor")
    void waitsForTheRelayByTheMachinesFactor() {
        final Machine build1 =
                Machine.overSsh("build 1", "dev@build1", daemonSocket.toString(), CONFIG);
        final long started = System.nanoTime();

        assertThatThrownBy(
                        () ->
                                Relay.overSsh(
                                        build1,
                                        dir,
                                        ssh("hang"),
                                        LimitFactors.parse("machines=0.1")))
                .as("ssh that never answers")
                .isInstanceOf(UnreachedException.class)
                .hasMessageContaining("does not answer through ssh to dev@build1");
        // At 1.0 the probe waits ten seconds for an answer and ten more for ssh to end.
        assertThat(Duration.ofNanos(System.nanoTime() - started))
                .as("how long the probe waited")
                .isLessThan(Duration.ofSeconds(8));
    }

    @Test
    @DisplayName(
            "A daemon that refuses to say what it is counts as answering, and its refusal is said")
    void saysWhatTheDaemonRefused() {
        daemon.on(
                Operation.INFO,
                (received, answering) -> answering.error("MethodNotFound", 404, Map.of()));
        final Machine build1 =
                Machine.overSsh("build 1", "dev@build1", daemonSocket.toString(), CONFIG);

        assertThatThrownBy(() -> Relay.overSsh(build1, dir, ssh("connect"), LimitFactors.DEFAULT))
                .as("a daemon without the call")
                .isInstanceOf(MachinesException.class)
                .hasMessage(
                        "Porelo's daemon in 'build 1' answers through ssh to dev@build1, but not"
                                + " what it is: MethodNotFound");
    }

    @Test
    @DisplayName("Of an ssh that says much, the end is kept, where it says why it failed")
    void keepsTheEndOfWhatSshSaid() {
        final Machine build1 =
                Machine.overSsh("build 1", "dev@build1", daemonSocket.toString(), CONFIG);

        assertThatThrownBy(() -> Relay.overSsh(build1, dir, ssh("chatty"), LimitFactors.DEFAULT))
                .as("ssh that fails after a long banner")
                .isInstanceOf(MachinesException.class)
                .hasMessageEndingWith("Host key verification failed.");
    }
}

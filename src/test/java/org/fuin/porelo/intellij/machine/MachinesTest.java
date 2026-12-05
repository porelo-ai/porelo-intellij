package org.fuin.porelo.intellij.machine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** Reads the machines from a file shaped as the interface writes it. */
class MachinesTest {

    @TempDir Path dir;

    private Machines machines() {
        return new Machines(
                Map.of(
                        "XDG_CONFIG_HOME",
                        dir.resolve("config").toString(),
                        "XDG_RUNTIME_DIR",
                        dir.resolve("run").toString()),
                dir.resolve("home"));
    }

    private void write(String json) throws IOException {
        final Path file = dir.resolve("config/porelo/frontend.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, json, StandardCharsets.UTF_8);
    }

    /** Writes a host's ssh configuration where the interface writes it from the host card. */
    private Path sshConfig(Path folder, String host) throws IOException {
        final Path config = folder.resolve("porelo/ssh").resolve(host + ".conf");
        Files.createDirectories(config.getParent());
        Files.writeString(config, "Host " + host + "\n", StandardCharsets.UTF_8);
        return config;
    }

    @Test
    @DisabledOnOs(
            value = OS.WINDOWS,
            disabledReason =
                    "it reads the interface's file as Linux writes it, with Linux sockets, which are no paths on Windows")
    @DisplayName(
            "A machine with a host and a remote socket is reached through a tunnel, one without is opened as it is")
    void readsBothKindsOfMachine() throws IOException {
        final Path build1 = sshConfig(dir.resolve("config"), "build1");
        write(
                """
                {"refreshSeconds": 60, "muted": [],
                 "machines": [
                   {"name": "build1", "socket": "/run/user/1000/porelo-tunnel-build1.sock",
                    "host": "build1", "remoteSocket": "/run/user/1001/porelo/porelod.sock"},
                   {"name": "forwarded", "socket": "/tmp/somebody-elses.sock"}
                 ]}
                """);

        final List<Machine> all = machines().all();

        assertThat(all)
                .as("the interface's machines in its order, then this computer's daemon")
                .containsExactly(
                        new Machine(
                                "build1",
                                Path.of("/run/user/1000/porelo-tunnel-build1.sock"),
                                "build1",
                                "/run/user/1001/porelo/porelod.sock",
                                build1),
                        new Machine("forwarded", Path.of("/tmp/somebody-elses.sock")),
                        new Machine(
                                Machines.THIS_COMPUTER, dir.resolve("run/porelo/porelod.sock")));
        assertThat(all)
                .extracting(Machine::needsATunnel)
                .as("which of them needs a tunnel")
                .containsExactly(true, false, false);
    }

    @Test
    @DisabledOnOs(
            value = OS.WINDOWS,
            disabledReason =
                    "it reads the interface's file as Linux writes it, with Linux sockets, which are no paths on Windows")
    @DisplayName(
            "A server the interface keeps as a host entry, with no socket of its own, is reached over ssh through its card's configuration")
    void reachesAServerEntryOverSsh() throws IOException {
        final Path walk = sshConfig(dir.resolve("config"), "porelo-walk");
        write(
                """
                {"form": 2,
                 "machines": [
                   {"name": "porelo-walk", "host": "porelo-walk",
                    "remoteSocket": "/run/user/1017/porelo/porelod.sock",
                    "kind": "host", "hostProject": "porelo-walk"},
                   {"name": "half", "host": "porelo-walk", "kind": "host"}
                 ]}
                """);

        final Machines.Listed listed = machines().read();

        assertThat(listed.machines())
                .as("the server over ssh, then this computer's daemon")
                .containsExactly(
                        Machine.overSsh(
                                "porelo-walk",
                                "porelo-walk",
                                "/run/user/1017/porelo/porelod.sock",
                                walk),
                        new Machine(
                                Machines.THIS_COMPUTER, dir.resolve("run/porelo/porelod.sock")));
        assertThat(listed.unreachable())
                .as("a server entry that names no remote socket")
                .containsExactly(
                        new Machines.Unreachable(
                                "half",
                                "is a server entry that names no host or no remote socket"));
    }

    @Test
    @DisplayName("This computer's daemon is not listed twice when the interface names it")
    void doesNotListThisComputerTwice() throws IOException {
        write(
                "{\"machines\": [{\"name\": \"here\", \"socket\": \""
                        + dir.resolve("run/porelo/porelod.sock").toString().replace("\\", "\\\\")
                        + "\"}]}");

        assertThat(machines().all())
                .extracting(Machine::name)
                .as("the machines")
                .containsExactly("here");
    }

    @Test
    @DisplayName("Without the interface's file, this computer's daemon is the one machine")
    void withoutTheFileThisComputerIsReached() {
        assertThat(machines().all())
                .as("the machines")
                .containsExactly(
                        new Machine(
                                Machines.THIS_COMPUTER, dir.resolve("run/porelo/porelod.sock")));
    }

    @Test
    @DisplayName("An entry without a socket is dropped, as the interface drops it")
    void dropsAnEntryWithoutASocket() throws IOException {
        write("{\"machines\": [{\"name\": \"b\"}]}");

        assertThat(machines().all())
                .extracting(Machine::name)
                .as("the machines")
                .containsExactly(Machines.THIS_COMPUTER);
    }

    @Test
    @DisplayName("An entry without a name is refused in words, never read as no machine")
    void refusesAnEntryWithoutAName() throws IOException {
        write("{\"machines\": [{\"name\": \"\", \"socket\": \"/a.sock\"}]}");

        assertThatThrownBy(() -> machines().all())
                .as("a nameless entry")
                .isInstanceOf(MachinesException.class)
                .hasMessageContaining("frontend.json")
                .hasMessageContaining("machine 1 in frontend.json has no name");
    }

    @Test
    @DisplayName("A list of a version the plugin does not know is refused in words, never read")
    void refusesAListOfAnUnknownVersion() throws IOException {
        write(
                "{\"machinesVersion\": 2, \"machines\": [{\"name\": \"vm\", \"socket\":"
                        + " \"/a.sock\"}]}");

        assertThatThrownBy(() -> machines().all())
                .as("a list of version 2")
                .isInstanceOf(MachinesException.class)
                .hasMessageContaining("machinesVersion 2");
    }

    @Test
    @DisabledOnOs(
            value = OS.WINDOWS,
            disabledReason =
                    "it reads the interface's file as Linux writes it, with Linux sockets, which are no paths on Windows")
    @DisplayName(
            "A WSL entry and one of an unknown kind are kept as not reachable, never opened as a path")
    void keepsEntriesOfAKindItDoesNotSpeak() throws IOException {
        write(
                """
                {"machines": [
                   {"name": "Ubuntu on Windows", "kind": "wsl", "distribution": "Ubuntu"},
                   {"name": "later", "kind": "tcp", "socket": "/tmp/would-be-opened.sock"},
                   {"name": "forwarded", "socket": "/tmp/somebody-elses.sock"}
                 ]}
                """);

        final Machines.Listed listed = machines().read();

        assertThat(listed.machines())
                .extracting(Machine::name)
                .as("the machines the plugin reaches")
                .containsExactly("forwarded", Machines.THIS_COMPUTER);
        assertThat(listed.unreachable())
                .as("what it keeps but does not reach, in the file's order")
                .containsExactly(
                        new Machines.Unreachable(
                                "Ubuntu on Windows",
                                "is a WSL distribution ('Ubuntu'), which this plugin does not reach yet"),
                        new Machines.Unreachable(
                                "later", "is of a kind this plugin does not know ('tcp')"));
    }

    @Test
    @DisplayName(
            "On Windows the file is under APPDATA, a WSL entry and an ssh entry are reached, and no Linux socket is")
    void onWindowsAWslEntryAndAnSshEntryAreReached() throws IOException {
        final Path file = dir.resolve("roaming/porelo/frontend.json");
        Files.createDirectories(file.getParent());
        final Path build1 = sshConfig(dir.resolve("roaming"), "build1");
        Files.writeString(
                file,
                """
                {"machines": [
                   {"name": "Ubuntu on Windows", "kind": "wsl", "distribution": "Ubuntu"},
                   {"name": "build1", "socket": "C:\\\\Users\\\\a\\\\t.sock", "host": "build1",
                    "remoteSocket": "/run/user/1001/porelo/porelod.sock"},
                   {"name": "carried over", "socket": "/run/user/1000/porelo/porelod.sock"},
                   {"name": "nameless distribution", "kind": "wsl"}
                 ]}
                """,
                StandardCharsets.UTF_8);
        final Machines windows =
                new Machines(
                        Map.of(
                                "APPDATA",
                                dir.resolve("roaming").toString(),
                                "LOCALAPPDATA",
                                dir.resolve("local").toString()),
                        dir.resolve("home"),
                        true);

        final Machines.Listed listed = windows.read();

        assertThat(windows.file())
                .as("where the interface keeps the file on Windows")
                .isEqualTo(file);
        assertThat(listed.machines())
                .as(
                        "what the plugin reaches on Windows: no daemon of this computer's own,"
                                + " and the machine over ssh without the interface's own end")
                .containsExactly(
                        Machine.wsl("Ubuntu on Windows", "Ubuntu"),
                        Machine.overSsh(
                                "build1", "build1", "/run/user/1001/porelo/porelod.sock", build1));
        assertThat(listed.unreachable())
                .as("what it keeps but does not reach there")
                .containsExactly(
                        new Machines.Unreachable(
                                "carried over",
                                "is a socket of a Linux machine, which Windows cannot open"),
                        new Machines.Unreachable(
                                "nameless distribution",
                                "is a WSL distribution entry that names no" + " distribution"));
        assertThat(windows.runtimeDirectory())
                .as("where the plugin's own sockets go on Windows")
                .isEqualTo(dir.resolve("local/porelo-intellij"));
    }

    @Test
    @DisplayName(
            "On Windows the plugin runs Windows' own ssh.exe, and a SystemRoot that is no drive's directory names no other program")
    void onWindowsItRunsWindowsOwnSsh() {
        final Path home = dir.resolve("home");

        assertThat(new Machines(Map.of("SystemRoot", "D:\\Windows"), home, true).ssh())
                .as("the ssh under SystemRoot")
                .isEqualTo("D:\\Windows\\System32\\OpenSSH\\ssh.exe");
        assertThat(
                        new Machines(
                                        Map.of("SystemRoot", "\\\\evil\\share\\x\" & calc & \""),
                                        home,
                                        true)
                                .ssh())
                .as("the ssh when SystemRoot names a share and a command")
                .isEqualTo("C:\\Windows\\System32\\OpenSSH\\ssh.exe");
        assertThat(new Machines(Map.of(), home).ssh()).as("the ssh on Linux").isEqualTo("ssh");
    }

    @Test
    @DisabledOnOs(
            value = OS.WINDOWS,
            disabledReason =
                    "it reads the interface's file as Linux writes it, with Linux sockets, which are no paths on Windows")
    @DisplayName(
            "A host without the ssh configuration from its card is not reached, naming the file, so the person's own ssh never takes its place")
    void aHostWithoutItsSshConfigurationIsNotReached() throws IOException {
        write(
                """
                {"machines": [
                   {"name": "build1", "socket": "/run/user/1000/porelo-tunnel-build1.sock",
                    "host": "build1", "remoteSocket": "/run/user/1001/porelo/porelod.sock"}
                 ]}
                """);

        final Machines.Listed listed = machines().read();

        assertThat(listed.machines())
                .extracting(Machine::name)
                .as("the machines the plugin reaches")
                .containsExactly(Machines.THIS_COMPUTER);
        assertThat(listed.unreachable())
                .as("what it keeps but does not reach")
                .containsExactly(
                        new Machines.Unreachable(
                                "build1",
                                "has no ssh configuration from its host card, "
                                        + dir.resolve("config/porelo/ssh/build1.conf")));
    }

    @Test
    @DisabledOnOs(
            value = OS.WINDOWS,
            disabledReason =
                    "it reads the interface's file as Linux writes it, with Linux sockets, which are no paths on Windows")
    @DisplayName(
            "A host named as no host card names one is not reached, so it never leads ssh to another file, account or option")
    void aHostThatIsNoHostCardsNameIsNotReached() throws IOException {
        for (final String host : List.of("dev@build1", "../build1", "-oProxyCommand=x", "Build1")) {
            sshConfig(dir.resolve("config"), "build1");
            write(
                    """
                    {"machines": [
                       {"name": "m", "socket": "/run/user/1000/m.sock",
                        "host": "%s", "remoteSocket": "/run/user/1001/porelo/porelod.sock"}
                     ]}
                    """
                            .formatted(host));

            final Machines.Listed listed = machines().read();

            assertThat(listed.machines())
                    .extracting(Machine::name)
                    .as("the machines the plugin reaches, with the host " + host)
                    .containsExactly(Machines.THIS_COMPUTER);
            assertThat(listed.unreachable())
                    .as("what it keeps but does not reach, with the host " + host)
                    .containsExactly(
                            new Machines.Unreachable(
                                    "m",
                                    "names the host '"
                                            + host
                                            + "', which is no host name a host card gives"));
        }
    }

    @Test
    @DisplayName("A host without a remote socket is refused, naming the file and the machine")
    void refusesHalfATunnel() throws IOException {
        sshConfig(dir.resolve("config"), "h");
        write("{\"machines\": [{\"name\": \"half\", \"socket\": \"/a.sock\", \"host\": \"h\"}]}");

        assertThatThrownBy(() -> machines().all())
                .as("a tunnel with one end")
                .isInstanceOf(MachinesException.class)
                .hasMessageContaining("frontend.json")
                .hasMessageContaining("'half'")
                .hasMessageContaining("without a remote socket");
    }

    @Test
    @DisplayName("A file that is not JSON is refused, never read as no machines")
    void refusesAFileThatIsNotJson() throws IOException {
        write("{\"machines\": [");

        assertThatThrownBy(() -> machines().all())
                .as("a broken file")
                .isInstanceOf(MachinesException.class)
                .hasMessageContaining("frontend.json is not JSON");
    }

    @Test
    @DisplayName("An empty or relative XDG_CONFIG_HOME is not set, and the file is under ~/.config")
    void anEmptyOrRelativeConfigHomeIsNotSet() {
        final Path home = dir.resolve("home");

        assertThat(new Machines(Map.of("XDG_CONFIG_HOME", ""), home).file())
                .as("with an empty variable")
                .isEqualTo(home.resolve(".config/porelo/frontend.json"));
        assertThat(new Machines(Map.of("XDG_CONFIG_HOME", "relative"), home).file())
                .as("with a relative one")
                .isEqualTo(home.resolve(".config/porelo/frontend.json"));
    }

    @Test
    @DisplayName(
            "The second machine of a name is not reached, so it is never read or decided through the first one's connection")
    @DisabledOnOs(
            value = OS.WINDOWS,
            disabledReason =
                    "it reads the interface's file as Linux writes it, with Linux sockets, which are no paths on Windows")
    void theSecondMachineOfANameIsNotReached() throws IOException {
        sshConfig(dir.resolve("config"), "other");
        write(
                """
                {"machines": [
                   {"name": "x", "socket": "/run/user/1000/a.sock"},
                   {"name": "x", "socket": "/run/user/1000/b.sock",
                    "host": "other", "remoteSocket": "/run/user/1001/porelo/porelod.sock"}
                 ]}
                """);

        final Machines.Listed listed = machines().read();

        assertThat(listed.machines())
                .filteredOn(machine -> machine.name().equals("x"))
                .as("the machines named x the plugin reaches")
                .containsExactly(new Machine("x", Path.of("/run/user/1000/a.sock")));
        assertThat(listed.unreachable())
                .extracting(Machines.Unreachable::name)
                .as("the entries it keeps but does not reach")
                .containsExactly("x");
    }

    @Test
    @DisplayName(
            "A socket that is no absolute path is refused, so a tunnel never forwards to a port or opens a file where the IDE happens to run")
    void refusesASocketThatIsNoPath() throws IOException {
        sshConfig(dir.resolve("config"), "h");
        write(
                "{\"machines\": [{\"name\": \"port\", \"socket\": \"/a.sock\", \"host\": \"h\", \"remoteSocket\": \"localhost:22\"}]}");
        assertThatThrownBy(() -> machines().all())
                .as("a remote socket that is a port")
                .isInstanceOf(MachinesException.class)
                .hasMessageContaining("'port'");

        write("{\"machines\": [{\"name\": \"here\", \"socket\": \"rel.sock\"}]}");
        assertThatThrownBy(() -> machines().all())
                .as("a relative socket")
                .isInstanceOf(MachinesException.class)
                .hasMessageContaining("'here'");
    }

    @Test
    @DisabledOnOs(
            value = OS.WINDOWS,
            disabledReason =
                    "it reads the interface's file as Linux writes it, with Linux sockets, which are no paths on Windows")
    @DisplayName(
            "A server entry without the ssh configuration from its card is not reached, naming the file")
    void aServerWithoutItsSshConfigurationIsNotReached() throws IOException {
        write(
                """
                {"form": 2, "machines": [
                   {"name": "porelo-walk", "host": "porelo-walk",
                    "remoteSocket": "/run/user/1017/porelo/porelod.sock", "kind": "host"}
                 ]}
                """);

        assertThat(machines().read().unreachable())
                .as("what it keeps but does not reach")
                .containsExactly(
                        new Machines.Unreachable(
                                "porelo-walk",
                                "has no ssh configuration from its host card, "
                                        + dir.resolve("config/porelo/ssh/porelo-walk.conf")));
    }

    @Test
    @DisplayName("On Windows a server entry is relayed to over ssh like any machine over ssh")
    void onWindowsAServerEntryIsRelayedTo() throws IOException {
        final Path file = dir.resolve("roaming/porelo/frontend.json");
        Files.createDirectories(file.getParent());
        final Path walk = sshConfig(dir.resolve("roaming"), "porelo-walk");
        Files.writeString(
                file,
                """
                {"form": 2, "machines": [
                   {"name": "porelo-walk", "host": "porelo-walk",
                    "remoteSocket": "/run/user/1017/porelo/porelod.sock", "kind": "host"}
                 ]}
                """,
                StandardCharsets.UTF_8);
        final Machines windows =
                new Machines(
                        Map.of("APPDATA", dir.resolve("roaming").toString()),
                        dir.resolve("home"),
                        true);

        assertThat(windows.all())
                .as("the server, over ssh, and no daemon of this computer's own")
                .containsExactly(
                        Machine.overSsh(
                                "porelo-walk",
                                "porelo-walk",
                                "/run/user/1017/porelo/porelod.sock",
                                walk));
    }
}

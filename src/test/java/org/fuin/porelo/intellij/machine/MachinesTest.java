package org.fuin.porelo.intellij.machine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.connections.ConnectionList;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Reads the machines from porelo-connections' list. What the list's format refuses is held to
 * porelo-connections' own cases in {@link ConnectionListContractTest}; these are what the plugin
 * does with each entry it reads.
 */
class MachinesTest {

    private static final String LINUX_SOCKETS =
            "it reads Linux sockets, which are no paths on Windows";

    private static final String LINUX_PLACE =
            "porelo-connections places a Linux list only under an absolute Linux path";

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

    private Machines windows() {
        return new Machines(
                Map.of(
                        "APPDATA",
                        dir.resolve("roaming").toString(),
                        "LOCALAPPDATA",
                        dir.resolve("local").toString()),
                dir.resolve("home"),
                true);
    }

    private void write(String json) throws IOException {
        write(dir.resolve("config/porelo-connections/connections.json"), json);
    }

    private static void write(Path file, String json) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, json, StandardCharsets.UTF_8);
    }

    /** Writes a host's ssh configuration where porelo-connections places it, beside its list. */
    private static Path sshConfig(Path folder, String host) throws IOException {
        final Path config = folder.resolve("porelo-connections/ssh").resolve(host + ".conf");
        Files.createDirectories(config.getParent());
        Files.writeString(config, "Host " + host + "\n", StandardCharsets.UTF_8);
        return config;
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = LINUX_SOCKETS)
    @DisplayName(
            "A socket entry is opened as it is, a host entry is reached over ssh through its configuration")
    void readsASocketAndAHost() throws IOException {
        final Path walk = sshConfig(dir.resolve("config"), "porelo-walk");
        write(
                """
                {"version": 1, "connections": [
                   {"name": "porelo-walk", "kind": "host", "host": "porelo-walk",
                    "remoteSocket": "/run/user/1017/porelo/porelod.sock"},
                   {"name": "forwarded", "kind": "socket", "socket": "/tmp/somebody-elses.sock"}
                 ]}
                """);

        final Machines.Listed listed = machines().read();

        assertThat(listed.machines())
                .as("the list's machines in its order, then this computer's daemon")
                .containsExactly(
                        Machine.overSsh(
                                "porelo-walk",
                                "porelo-walk",
                                "/run/user/1017/porelo/porelod.sock",
                                walk),
                        new Machine("forwarded", Path.of("/tmp/somebody-elses.sock")),
                        new Machine(
                                Machines.THIS_COMPUTER, dir.resolve("run/porelo/porelod.sock")));
        assertThat(listed.unreachable()).as("what it does not reach").isEmpty();
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = LINUX_SOCKETS)
    @DisplayName("This computer's daemon is not listed twice when the list names it")
    void doesNotListThisComputerTwice() throws IOException {
        write(
                "{\"version\": 1, \"connections\": [{\"name\": \"here\", \"kind\": \"socket\","
                        + " \"socket\": \""
                        + dir.resolve("run/porelo/porelod.sock").toString().replace("\\", "\\\\")
                        + "\"}]}");

        assertThat(machines().all())
                .extracting(Machine::name)
                .as("the machines")
                .containsExactly("here");
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = LINUX_SOCKETS)
    @DisplayName(
            "An entry with this computer's name but another socket keeps this computer's daemon out, so the two are never read through one another")
    void anEntryOfThisComputersNameIsNotReadThroughIt() throws IOException {
        write(
                """
                {"version": 1, "connections": [
                   {"name": "This computer", "kind": "socket", "socket": "/run/user/1000/a.sock"}
                 ]}
                """);

        final Machines.Listed listed = machines().read();

        assertThat(listed.machines())
                .as("the machines the plugin reaches")
                .containsExactly(new Machine("This computer", Path.of("/run/user/1000/a.sock")));
        assertThat(listed.unreachable())
                .extracting(Machines.Unreachable::name)
                .as("the entries it keeps but does not reach")
                .containsExactly(Machines.THIS_COMPUTER);
    }

    @Test
    @DisplayName("Without the list, this computer's daemon is the one machine")
    void withoutTheListThisComputerIsReached() {
        assertThat(machines().all())
                .as("the machines")
                .containsExactly(
                        new Machine(
                                Machines.THIS_COMPUTER, dir.resolve("run/porelo/porelod.sock")));
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = LINUX_PLACE)
    @DisplayName("A list porelo-connections refuses is refused naming the list, never read")
    void aRefusedListIsRefusedNamingIt() throws IOException {
        write("{\"version\": 1, \"connections\": [");

        assertThatThrownBy(() -> machines().all())
                .as("a broken list")
                .isInstanceOf(MachinesException.class)
                .hasMessageContaining(
                        dir.resolve("config/porelo-connections/connections.json").toString())
                .hasMessageContaining("the list is not JSON");
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = LINUX_PLACE)
    @DisplayName("A list that cannot be read is refused naming it, never read as no machines")
    void anUnreadableListIsRefused() throws IOException {
        Files.createDirectories(dir.resolve("config/porelo-connections/connections.json"));

        assertThatThrownBy(() -> machines().all())
                .as("a list that is a directory")
                .isInstanceOf(MachinesException.class)
                .hasMessageContaining(
                        "Cannot read " + dir.resolve("config/porelo-connections/connections.json"));
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = LINUX_PLACE)
    @DisplayName(
            "A configuration folder that is no path is refused in words, never thrown through the IDE")
    void aPlaceThatIsNoPathIsRefused() {
        final Machines machines =
                new Machines(Map.of("XDG_CONFIG_HOME", "/a\u0000b"), dir.resolve("home"));

        assertThatThrownBy(machines::all)
                .as("a configuration folder with a NUL in it")
                .isInstanceOf(MachinesException.class)
                .hasMessageContaining("The list of machines has no place");
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = LINUX_SOCKETS)
    @DisplayName(
            "A WSL entry off Windows and one of an unknown kind are kept as not reachable, never opened as a path")
    void keepsEntriesItDoesNotReach() throws IOException {
        write(
                """
                {"version": 1, "connections": [
                   {"name": "Ubuntu on Windows", "kind": "wsl", "distribution": "Ubuntu"},
                   {"name": "later", "kind": "tcp", "socket": "/tmp/would-be-opened.sock"},
                   {"name": "forwarded", "kind": "socket", "socket": "/tmp/somebody-elses.sock"}
                 ]}
                """);

        final Machines.Listed listed = machines().read();

        assertThat(listed.machines())
                .extracting(Machine::name)
                .as("the machines the plugin reaches")
                .containsExactly("forwarded", Machines.THIS_COMPUTER);
        assertThat(listed.unreachable())
                .as("what it keeps but does not reach, in the list's order")
                .containsExactly(
                        new Machines.Unreachable(
                                "Ubuntu on Windows",
                                "is a WSL distribution ('Ubuntu'), which only Windows reaches"),
                        new Machines.Unreachable(
                                "later", "is of a kind this plugin does not know ('tcp')"));
    }

    @Test
    @DisplayName(
            "On Windows a WSL entry is reached, no Linux socket is, and a host only through its ssh configuration beside the list under APPDATA")
    void onWindowsAWslEntryIsReachedAndNoLinuxSocket() {
        final Machines windows =
                new Machines(
                        Map.of("APPDATA", "C:\\Users\\a\\AppData\\Roaming"),
                        dir.resolve("home"),
                        true);

        final Machines.Listed listed =
                windows.read(
                        ConnectionList.read(
                                """
                                {"version": 1, "connections": [
                                   {"name": "Ubuntu on Windows", "kind": "wsl",
                                    "distribution": "Ubuntu"},
                                   {"name": "build1", "kind": "host", "host": "build1",
                                    "remoteSocket": "/run/user/1001/porelo/porelod.sock"},
                                   {"name": "carried over", "kind": "socket",
                                    "socket": "/run/user/1000/porelo/porelod.sock"}
                                 ]}
                                """));

        assertThat(windows.file().toString())
                .as("where the list lies on Windows")
                .isEqualTo("C:\\Users\\a\\AppData\\Roaming\\porelo-connections\\connections.json");
        assertThat(listed.machines())
                .as("what the plugin reaches on Windows: no daemon of this computer's own")
                .containsExactly(Machine.wsl("Ubuntu on Windows", "Ubuntu"));
        assertThat(listed.unreachable())
                .as("what it keeps but does not reach there")
                .containsExactly(
                        new Machines.Unreachable(
                                "build1",
                                "has no ssh configuration, C:\\Users\\a\\AppData\\Roaming"
                                        + "\\porelo-connections\\ssh\\build1.conf"),
                        new Machines.Unreachable(
                                "carried over",
                                "is a socket of a Linux machine, which Windows cannot open"));
    }

    @Test
    @EnabledOnOs(
            value = OS.WINDOWS,
            disabledReason = "porelo-connections names the Windows place as Windows writes it")
    @DisplayName(
            "On Windows the list under APPDATA is read, and a host with its ssh configuration is relayed to")
    void onWindowsTheListIsReadAndAHostReached() throws IOException {
        final Path build1 = sshConfig(dir.resolve("roaming"), "build1");
        write(
                dir.resolve("roaming/porelo-connections/connections.json"),
                """
                {"version": 1, "connections": [
                   {"name": "build1", "kind": "host", "host": "build1",
                    "remoteSocket": "/run/user/1001/porelo/porelod.sock"}
                 ]}
                """);
        final Machines windows = windows();

        assertThat(windows.all())
                .as("the host over ssh, and no daemon of this computer's own")
                .containsExactly(
                        Machine.overSsh(
                                "build1", "build1", "/run/user/1001/porelo/porelod.sock", build1));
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
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = LINUX_SOCKETS)
    @DisplayName(
            "A host without its ssh configuration is not reached, naming the file, so the person's own ssh never takes its place")
    void aHostWithoutItsSshConfigurationIsNotReached() throws IOException {
        write(
                """
                {"version": 1, "connections": [
                   {"name": "porelo-walk", "kind": "host", "host": "porelo-walk",
                    "remoteSocket": "/run/user/1017/porelo/porelod.sock"}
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
                                "porelo-walk",
                                "has no ssh configuration, "
                                        + dir.resolve(
                                                "config/porelo-connections/ssh/porelo-walk.conf")));
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = LINUX_SOCKETS)
    @DisplayName(
            "A socket that is no absolute path is refused, so a tunnel never forwards to a port or opens a file where the IDE happens to run")
    void refusesASocketThatIsNoPath() throws IOException {
        sshConfig(dir.resolve("config"), "h");
        write(
                "{\"version\": 1, \"connections\": [{\"name\": \"port\", \"kind\": \"host\","
                        + " \"host\": \"h\", \"remoteSocket\": \"localhost:22\"}]}");
        assertThatThrownBy(() -> machines().all())
                .as("a remote socket that is a port")
                .isInstanceOf(MachinesException.class)
                .hasMessageContaining("'port'");

        write(
                "{\"version\": 1, \"connections\": [{\"name\": \"here\", \"kind\": \"socket\","
                        + " \"socket\": \"rel.sock\"}]}");
        assertThatThrownBy(() -> machines().all())
                .as("a relative socket")
                .isInstanceOf(MachinesException.class)
                .hasMessageContaining("'here'");
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = LINUX_PLACE)
    @DisplayName("An empty or relative XDG_CONFIG_HOME is not set, and the list is under ~/.config")
    void anEmptyOrRelativeConfigHomeIsNotSet() {
        final Path home = dir.resolve("home");

        assertThat(new Machines(Map.of("XDG_CONFIG_HOME", ""), home).file())
                .as("with an empty variable")
                .isEqualTo(home.resolve(".config/porelo-connections/connections.json"));
        assertThat(new Machines(Map.of("XDG_CONFIG_HOME", "relative"), home).file())
                .as("with a relative one")
                .isEqualTo(home.resolve(".config/porelo-connections/connections.json"));
    }

    @Test
    @DisplayName("On Windows without APPDATA the list is under the home's AppData\\Roaming")
    void onWindowsWithoutAppDataTheListIsUnderTheHome() {
        final Path home = dir.resolve("home");

        assertThat(new Machines(Map.of(), home, true).file().toString())
                .as("on Windows without APPDATA")
                .isEqualTo(home + "\\AppData\\Roaming\\porelo-connections\\connections.json");
    }
}

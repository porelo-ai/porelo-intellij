package org.fuin.porelo.intellij.machine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.fuin.porelo.connections.Connection;
import org.fuin.porelo.connections.ConnectionKind;
import org.fuin.porelo.connections.ConnectionList;
import org.fuin.porelo.connections.ConnectionListException;
import org.fuin.porelo.connections.ConnectionsFile;
import org.fuin.porelo.connections.ConnectionsPlace;
import org.fuin.porelo.connections.OperatingSystem;
import org.jspecify.annotations.Nullable;

/**
 * Reads the machines the person keeps in porelo-connections' list, never writing them.
 *
 * <p>porelo-connections names the list's place and reads it: a list it refuses is refused in its
 * words, never read as fewer machines, and a missing list names no machine. An entry of {@code
 * kind} {@code socket} is a daemon's socket on this computer, opened as it is, except on Windows,
 * which cannot open a Linux socket. One of {@code kind} {@code host} is reached over ssh, through a
 * tunnel the plugin raises or, on Windows, relayed to, and only through the ssh configuration
 * porelo-connections places beside its list; one without it is kept and shown as one the plugin
 * does not reach. A WSL distribution ({@code kind} {@code wsl}) is reached on Windows only;
 * elsewhere, and of any other kind, it is kept and shown as one the plugin does not reach. This
 * computer's own daemon is reached as well, with no tunnel, whether or not the list names it,
 * except on Windows, which has none.
 */
public final class Machines {

    /** What this computer's daemon is called when the list does not name it. */
    public static final String THIS_COMPUTER = "This computer";

    private final Map<String, String> environment;

    private final Path home;

    private final boolean windows;

    /**
     * Reads with the given environment, as on Linux, so a test needs nothing of the machine it runs
     * on.
     *
     * @param environment The variables, as {@link System#getenv()} gives them.
     * @param home The person's home directory.
     */
    public Machines(Map<String, String> environment, Path home) {
        this(environment, home, false);
    }

    /**
     * Reads with the given environment, on Linux or on Windows.
     *
     * @param environment The variables, as {@link System#getenv()} gives them.
     * @param home The person's home directory.
     * @param windows Whether the IDE runs on Windows, where the list lies under {@code APPDATA} and
     *     this computer has no daemon of its own.
     */
    public Machines(Map<String, String> environment, Path home, boolean windows) {
        this.environment = Map.copyOf(environment);
        this.home = home;
        this.windows = windows;
    }

    /**
     * Returns every machine the person reaches: those the list names, in its order, and this
     * computer's daemon when none of them is it.
     *
     * @return The machines; on Linux never empty, since this computer's daemon is among them.
     * @throws MachinesException If the list exists and cannot be read or is refused.
     */
    public List<Machine> all() {
        return read().machines();
    }

    /**
     * Returns every machine the person reaches, as {@link #all()} does, and the entries the plugin
     * keeps but cannot reach, each with why.
     *
     * @return Both, the list's order kept in each.
     * @throws MachinesException If the list exists and cannot be read or is refused.
     */
    public Listed read() {
        return read(load());
    }

    /**
     * Returns what a list names, as {@link #read()} does with the one at its place.
     *
     * @param list The list, read.
     * @return The machines and the entries the plugin keeps but cannot reach.
     */
    Listed read(ConnectionList list) {
        final List<Machine> machines = new ArrayList<>();
        final List<Unreachable> unreachable = new ArrayList<>();
        named(list, machines, unreachable);
        if (windows) {
            // Porelo runs on Linux; on Windows its daemons are in WSL distributions, each an entry
            // of its own.
            return new Listed(machines, unreachable);
        }
        final Path local = localSocket();
        if (machines.stream().noneMatch(machine -> local.equals(machine.socket()))) {
            add(machines, unreachable, new Machine(THIS_COMPUTER, local));
        }
        return new Listed(machines, unreachable);
    }

    /**
     * What the list names, read.
     *
     * @param machines The machines the plugin reaches; on Linux never empty.
     * @param unreachable The entries it keeps but cannot reach, each with why.
     */
    public record Listed(List<Machine> machines, List<Unreachable> unreachable) {

        /**
         * Copies the lists.
         *
         * @param machines The machines.
         * @param unreachable The entries it cannot reach.
         */
        public Listed {
            machines = List.copyOf(machines);
            unreachable = List.copyOf(unreachable);
        }
    }

    /**
     * An entry of the list that the plugin keeps and shows, but does not reach.
     *
     * @param name What the person calls it.
     * @param why Why it is not reached, as a clause that follows its name.
     */
    public record Unreachable(String name, String why) {}

    /**
     * Returns porelo-connections' list, where the person's machines are kept.
     *
     * @return The place porelo-connections names: {@code
     *     $XDG_CONFIG_HOME/porelo-connections/connections.json}, under {@code ~/.config} when that
     *     is not set, and under {@code APPDATA} on Windows.
     */
    public Path file() {
        try {
            return place().list();
        } catch (IllegalArgumentException ex) {
            throw new MachinesException(
                    "The list of machines has no place: " + ex.getMessage(), ex);
        }
    }

    /**
     * Returns this computer's daemon socket.
     *
     * @return {@code $XDG_RUNTIME_DIR/porelo/porelod.sock}, or under {@code /run/user/<uid>} when
     *     that is not set.
     */
    public Path localSocket() {
        return runtimeDirectory().resolve("porelo").resolve("porelod.sock");
    }

    /**
     * Returns the ssh the plugin runs, for a relay and for git's fetch.
     *
     * @return On Windows its own OpenSSH, {@code %SystemRoot%\System32\OpenSSH\ssh.exe}, which uses
     *     Windows' OpenSSH Authentication Agent where Git for Windows' own ssh knows neither the
     *     agent nor the person's hosts; elsewhere {@code ssh} as the path finds it.
     */
    public String ssh() {
        if (!windows) {
            return "ssh";
        }
        final String root = environment.getOrDefault("SystemRoot", "");
        // Only a drive's directory is taken; anything else would name another program to run.
        return (root.matches("[A-Za-z]:\\\\[A-Za-z0-9 ._()\\\\-]*") ? root : "C:\\Windows")
                        .replaceAll("\\\\+$", "")
                + "\\System32\\OpenSSH\\ssh.exe";
    }

    /**
     * Returns where this person's sockets go.
     *
     * @return {@code $XDG_RUNTIME_DIR}, or {@code /run/user/<uid>} when that is not set.
     */
    public Path runtimeDirectory() {
        if (windows) {
            final String local = set("LOCALAPPDATA");
            return (local == null ? home.resolve("AppData").resolve("Local") : Path.of(local))
                    .resolve("porelo-intellij");
        }
        final String runtime = set("XDG_RUNTIME_DIR");
        return runtime == null ? Path.of("/run/user", uid()) : Path.of(runtime);
    }

    private ConnectionList load() {
        final Path file = file();
        try {
            return ConnectionsFile.read(file);
        } catch (IOException ex) {
            throw new MachinesException("Cannot read " + file + ": " + ex.getMessage(), ex);
        } catch (ConnectionListException ex) {
            // Its words name the file already.
            throw new MachinesException(String.valueOf(ex.getMessage()), ex);
        }
    }

    private void named(ConnectionList list, List<Machine> machines, List<Unreachable> unreachable) {
        final Path file = file();
        for (final Connection entry : list.connections()) {
            final String name = entry.name();
            final ConnectionKind kind = entry.kind();
            if (kind.equals(ConnectionKind.WSL)) {
                if (windows) {
                    add(machines, unreachable, Machine.wsl(name, text(entry.distribution())));
                } else {
                    unreachable.add(
                            new Unreachable(
                                    name,
                                    "is a WSL distribution ('"
                                            + text(entry.distribution())
                                            + "'), which only Windows reaches"));
                }
                continue;
            }
            if (kind.equals(ConnectionKind.HOST)) {
                final String host = text(entry.host());
                final Path sshConfig = sshConfig(file, host);
                if (!Files.isRegularFile(sshConfig)) {
                    unreachable.add(
                            new Unreachable(name, "has no ssh configuration, " + sshConfig));
                    continue;
                }
                // Reached over ssh: through a tunnel the plugin raises, or relayed on Windows.
                add(
                        machines,
                        unreachable,
                        built(
                                file,
                                () ->
                                        Machine.overSsh(
                                                name,
                                                host,
                                                text(entry.remoteSocket()),
                                                sshConfig)));
                continue;
            }
            if (!kind.equals(ConnectionKind.SOCKET)) {
                unreachable.add(
                        new Unreachable(
                                name,
                                "is of a kind this plugin does not know ('" + kind.word() + "')"));
                continue;
            }
            if (windows) {
                unreachable.add(
                        new Unreachable(
                                name, "is a socket of a Linux machine, which Windows cannot open"));
                continue;
            }
            add(
                    machines,
                    unreachable,
                    built(file, () -> new Machine(name, Path.of(text(entry.socket())))));
        }
    }

    // Connections, caches and decisions are kept by a machine's name, so a second machine of one
    // name would be read and decided through the first one's.
    private static void add(
            List<Machine> machines, List<Unreachable> unreachable, Machine machine) {
        if (machines.stream().anyMatch(known -> known.name().equals(machine.name()))) {
            unreachable.add(
                    new Unreachable(
                            machine.name(),
                            "has the name of a machine before it, and the two cannot be told apart"));
        } else {
            machines.add(machine);
        }
    }

    private static Machine built(Path file, Supplier<Machine> machine) {
        try {
            return machine.get();
        } catch (IllegalArgumentException ex) {
            throw new MachinesException(file + ": " + ex.getMessage(), ex);
        }
    }

    private ConnectionsPlace place() {
        try {
            return ConnectionsPlace.of(
                    environment, home, windows ? OperatingSystem.WINDOWS : OperatingSystem.LINUX);
        } catch (IllegalArgumentException ex) {
            // A configuration folder that is no path, a quote in APPDATA say, is said, never thrown
            // through the IDE.
            throw new MachinesException(
                    "The list of machines has no place: " + ex.getMessage(), ex);
        }
    }

    private Path sshConfig(Path file, String host) {
        try {
            return place().sshConfig(host);
        } catch (IllegalArgumentException ex) {
            // The list's reader refuses such a host already; one that reaches here is refused too.
            throw new MachinesException(file + ": " + ex.getMessage(), ex);
        }
    }

    private static String text(@Nullable String value) {
        return value == null ? "" : value;
    }

    private @Nullable String set(String name) {
        // An empty variable is unset, as porelo-connections reads it, and a relative one is no
        // place at
        // all.
        final String value = environment.get(name);
        return value == null || value.isEmpty() || !Path.of(value).isAbsolute() ? null : value;
    }

    private String uid() {
        final Object uid;
        try {
            uid = Files.getAttribute(home, "unix:uid");
        } catch (IOException | UnsupportedOperationException ex) {
            throw new MachinesException(
                    "XDG_RUNTIME_DIR is not set, and the user id cannot be read from "
                            + home
                            + ": "
                            + ex.getMessage(),
                    ex);
        }
        return String.valueOf(uid);
    }
}

package org.fuin.porelo.intellij.machine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.fuin.porelo.wire.machines.MachineList;
import org.fuin.porelo.wire.machines.MachineListException;
import org.jspecify.annotations.Nullable;

/**
 * Reads the machines the person set up in the interface, never writing them.
 *
 * <p>The interface keeps them in {@code $XDG_CONFIG_HOME/porelo/frontend.json}, under {@code
 * machines}, each with {@code name}, {@code socket}, and {@code host} with {@code remoteSocket} or
 * neither. An entry of {@code kind} {@code host}, a server the interface set up or took from a host
 * card, names {@code host} and {@code remoteSocket} and no socket of its own, and is reached over
 * ssh. A WSL distribution ({@code kind} {@code wsl}, with its {@code distribution}) is reached on
 * Windows only; elsewhere, and of any other kind, it is kept and shown as one the plugin does not
 * reach, never opened as a path. On Windows a machine over ssh is relayed to, and a socket of a
 * Linux machine is not reached. A machine over ssh is reached only through {@code
 * porelo/ssh/<host>.conf} beside that file, which the interface writes from the host's card; one
 * without it is kept and shown as one the plugin does not reach. Only those fields are read; the
 * file holds the interface's other settings too. porelo-wire's {@link MachineList} reads the list:
 * a list of a version it does not know, an entry without a name and a field that is not text are
 * refused in words, never read as fewer machines. This computer's own daemon is reached as well,
 * with no tunnel, whether or not the file names it, except on Windows, which has none.
 */
public final class Machines {

    /** What this computer's daemon is called when the interface's file does not name it. */
    public static final String THIS_COMPUTER = "This computer";

    /**
     * A host's name, as a host card gives it: one lower-case DNS label, which is also the name of
     * its ssh configuration's file and can be neither a path nor an option of ssh.
     */
    private static final Pattern HOST = Pattern.compile("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?");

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
     * @param windows Whether the IDE runs on Windows, where the interface keeps its file under
     *     {@code APPDATA} and this computer has no daemon of its own.
     */
    public Machines(Map<String, String> environment, Path home, boolean windows) {
        this.environment = Map.copyOf(environment);
        this.home = home;
        this.windows = windows;
    }

    /**
     * Returns every machine the person reaches: those the interface names, in its order, and this
     * computer's daemon when none of them is it.
     *
     * @return The machines, never empty.
     * @throws MachinesException If the interface's file exists and cannot be read as it writes it.
     */
    public List<Machine> all() {
        return read().machines();
    }

    /**
     * Returns every machine the person reaches, as {@link #all()} does, and the entries the plugin
     * keeps but cannot reach: those of a {@code kind} it does not speak.
     *
     * @return Both, the interface's order kept in each.
     * @throws MachinesException If the interface's file exists and cannot be read as it writes it.
     */
    public Listed read() {
        final List<Machine> machines = new ArrayList<>();
        final List<Unreachable> unreachable = new ArrayList<>();
        named(machines, unreachable);
        if (windows) {
            // Porelo runs on Linux; on Windows its daemons are in WSL distributions, each an entry
            // of its own.
            return new Listed(machines, unreachable);
        }
        final Path local = localSocket();
        if (machines.stream()
                .noneMatch(machine -> !machine.needsATunnel() && local.equals(machine.socket()))) {
            add(machines, unreachable, new Machine(THIS_COMPUTER, local));
        }
        return new Listed(machines, unreachable);
    }

    /**
     * What the interface's file names, read.
     *
     * @param machines The machines the plugin reaches, never empty.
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
     * An entry of the interface's file that the plugin keeps and shows, but does not reach.
     *
     * @param name What the person calls it.
     * @param why Why it is not reached, as a clause that follows its name.
     */
    public record Unreachable(String name, String why) {}

    /**
     * Returns the interface's file, where it keeps the machines.
     *
     * @return {@code $XDG_CONFIG_HOME/porelo/frontend.json}, or under {@code ~/.config} when that
     *     is not set.
     */
    public Path file() {
        if (windows) {
            final String roaming = set("APPDATA");
            return (roaming == null ? home.resolve("AppData").resolve("Roaming") : Path.of(roaming))
                    .resolve("porelo")
                    .resolve("frontend.json");
        }
        final String config = set("XDG_CONFIG_HOME");
        return (config == null ? home.resolve(".config") : Path.of(config))
                .resolve("porelo")
                .resolve("frontend.json");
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

    private void named(List<Machine> machines, List<Unreachable> unreachable) {
        final Path file = file();
        final String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (NoSuchFileException ex) {
            return;
        } catch (IOException ex) {
            throw new MachinesException("Cannot read " + file + ": " + ex.getMessage(), ex);
        }
        final MachineList list;
        try {
            list = MachineList.read(text);
        } catch (MachineListException ex) {
            throw new MachinesException(file + ": " + ex.getMessage(), ex);
        }
        for (final org.fuin.porelo.wire.machines.Machine entry : list.machines()) {
            final String name = entry.name();
            final String kind = text(entry.kind());
            final String distribution = text(entry.distribution());
            if (kind.equals(org.fuin.porelo.wire.machines.Machine.WSL) && windows) {
                if (distribution.isEmpty()) {
                    unreachable.add(
                            new Unreachable(
                                    name,
                                    "is a WSL distribution entry that names no distribution"));
                } else {
                    add(machines, unreachable, Machine.wsl(name, distribution));
                }
                continue;
            }
            // A server the interface set up or took from a host card: reached over ssh as below.
            final boolean server = kind.equals(org.fuin.porelo.wire.machines.Machine.HOST);
            if (!kind.isEmpty() && !server) {
                unreachable.add(
                        new Unreachable(
                                name,
                                kind.equals(org.fuin.porelo.wire.machines.Machine.WSL)
                                        ? "is a WSL distribution ('"
                                                + distribution
                                                + "'), which this plugin does not reach yet"
                                        : "is of a kind this plugin does not know ('"
                                                + kind
                                                + "')"));
                continue;
            }
            final String host = text(entry.host());
            if (server && (host.isEmpty() || text(entry.remoteSocket()).isEmpty())) {
                unreachable.add(
                        new Unreachable(
                                name, "is a server entry that names no host or no remote socket"));
                continue;
            }
            final @Nullable Path sshConfig = host.isEmpty() ? null : sshConfig(host);
            if (!host.isEmpty() && (sshConfig == null || !Files.isRegularFile(sshConfig))) {
                unreachable.add(
                        new Unreachable(
                                name,
                                sshConfig == null
                                        ? "names the host '"
                                                + host
                                                + "', which is no host name a host card gives"
                                        : "has no ssh configuration from its host card, "
                                                + sshConfig));
                continue;
            }
            if (sshConfig != null && (windows || server)) {
                // The interface's socket, if any, is its own end of a tunnel; the plugin raises its
                // own, or relays over ssh on Windows.
                add(machines, unreachable, overSsh(file, entry, sshConfig));
                continue;
            }
            if (windows && !text(entry.socket()).isEmpty()) {
                unreachable.add(
                        new Unreachable(
                                name, "is a socket of a Linux machine, which Windows cannot open"));
                continue;
            }
            final Machine machine = machine(file, entry, sshConfig);
            if (machine != null) {
                add(machines, unreachable, machine);
            }
        }
    }

    // Connections, caches and decisions are kept by a machine's name, so a second machine of one
    // name would be read and decided through the first one's; the interface drops it too.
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

    /**
     * Returns where the interface keeps the ssh configuration of a host.
     *
     * @param host The host's name, as a machine's entry names it.
     * @return {@code porelo/ssh/<host>.conf} beside the interface's file, or {@code null} when the
     *     name is no host name a host card gives.
     */
    public @Nullable Path sshConfig(String host) {
        return HOST.matcher(host).matches()
                ? file().resolveSibling("ssh").resolve(host + ".conf")
                : null;
    }

    private static @Nullable Machine machine(
            Path file, org.fuin.porelo.wire.machines.Machine entry, @Nullable Path sshConfig) {
        final String socket = text(entry.socket());
        // The interface drops these itself when it reads the file, so they are nothing the person
        // sees.
        if (socket.isEmpty()) {
            return null;
        }
        final String host = text(entry.host());
        final String remoteSocket = text(entry.remoteSocket());
        try {
            return new Machine(
                    entry.name(),
                    Path.of(socket),
                    host.isEmpty() ? null : host,
                    remoteSocket.isEmpty() ? null : remoteSocket,
                    null,
                    sshConfig);
        } catch (IllegalArgumentException ex) {
            throw new MachinesException(file + ": " + ex.getMessage(), ex);
        }
    }

    private static Machine overSsh(
            Path file, org.fuin.porelo.wire.machines.Machine entry, Path sshConfig) {
        final String remoteSocket = text(entry.remoteSocket());
        try {
            return new Machine(
                    entry.name(),
                    null,
                    text(entry.host()),
                    remoteSocket.isEmpty() ? null : remoteSocket,
                    null,
                    sshConfig);
        } catch (IllegalArgumentException ex) {
            throw new MachinesException(file + ": " + ex.getMessage(), ex);
        }
    }

    private static String text(@Nullable String value) {
        return value == null ? "" : value;
    }

    private @Nullable String set(String name) {
        // An empty variable is unset, as the interface reads it, and a relative one is no place at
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

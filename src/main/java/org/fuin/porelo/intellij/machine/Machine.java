package org.fuin.porelo.intellij.machine;

import java.nio.file.Path;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * One machine whose daemon the person reaches.
 *
 * <p>Either its socket is opened as it is - this computer's daemon, or a forward somebody else
 * keeps up - or it is reached over ssh to {@code host}, relayed to through {@code porelo daemon
 * connect} on Windows, which cannot forward to a unix socket, and elsewhere through a tunnel the
 * plugin raises to {@code remoteSocket} with a socket of its own, or it is a WSL distribution the
 * plugin reaches through {@code wsl.exe}, again through a socket of its own. A machine over ssh is
 * reached only through the ssh configuration porelo-connections places beside its list, never
 * through the person's own, so the host key written there is the one ssh accepts; the person's key
 * stays in their agent.
 *
 * @param name What the person calls it.
 * @param socket The unix socket that is opened as it is, or {@code null} for a WSL distribution and
 *     for a machine reached over ssh.
 * @param host Where the machine is, as its ssh configuration names it, or {@code null} when it is
 *     not reached over ssh.
 * @param remoteSocket The daemon's socket on that machine, or {@code null} when it is not reached
 *     over ssh.
 * @param distribution The WSL distribution, or {@code null} for any other machine.
 * @param sshConfig The ssh configuration that reaches {@code host}, given to every ssh with {@code
 *     -F}; {@code null} exactly when there is no host.
 */
public record Machine(
        String name,
        @Nullable Path socket,
        @Nullable String host,
        @Nullable String remoteSocket,
        @Nullable String distribution,
        @Nullable Path sshConfig) {

    /**
     * Checks that a machine is reached one way, and that a machine over ssh names its remote
     * socket.
     *
     * @param name What the person calls it.
     * @param socket The unix socket that is opened as it is, or {@code null} for a WSL distribution
     *     and for a machine relayed to over ssh.
     * @param host Where the machine is, or {@code null}.
     * @param remoteSocket The daemon's socket there, or {@code null}.
     * @param distribution The WSL distribution, or {@code null}.
     * @param sshConfig The ssh configuration that reaches the host, or {@code null}.
     */
    public Machine {
        Objects.requireNonNull(name, "name");
        if ((socket != null ? 1 : 0) + (host != null ? 1 : 0) + (distribution != null ? 1 : 0)
                != 1) {
            throw new IllegalArgumentException(
                    "Machine '"
                            + name
                            + "' needs exactly one of a socket, a host or a WSL distribution");
        }
        if ((host == null) != (remoteSocket == null)) {
            throw new IllegalArgumentException(
                    "Machine '"
                            + name
                            + "' names "
                            + (host == null ? "a remote socket" : "a host")
                            + " without "
                            + (host == null ? "a host" : "a remote socket")
                            + "; a tunnel needs both");
        }
        // A relative socket would be opened where the IDE happens to run, and a remote one that is
        // no path, such as localhost:22, would make the tunnel forward to a port.
        if (socket != null && !socket.isAbsolute()) {
            throw new IllegalArgumentException(
                    "Machine '"
                            + name
                            + "' names the socket '"
                            + socket
                            + "', which is no absolute path");
        }
        if (remoteSocket != null && !remoteSocket.startsWith("/")) {
            throw new IllegalArgumentException(
                    "Machine '"
                            + name
                            + "' names the remote socket '"
                            + remoteSocket
                            + "', which is no absolute path");
        }
        if (distribution != null && host != null) {
            throw new IllegalArgumentException(
                    "Machine '" + name + "' is a WSL distribution and names a host too");
        }
        // Without its own configuration ssh would take the person's, whose hosts and known keys
        // may lead to another machine than the host card names.
        if ((host == null) != (sshConfig == null)) {
            throw new IllegalArgumentException(
                    "Machine '"
                            + name
                            + "' names "
                            + (host == null
                                    ? "an ssh configuration without a host"
                                    : "a host without the ssh configuration that reaches it"));
        }
        if (sshConfig != null && !sshConfig.isAbsolute()) {
            throw new IllegalArgumentException(
                    "Machine '"
                            + name
                            + "' names the ssh configuration '"
                            + sshConfig
                            + "', which is no absolute path");
        }
    }

    /**
     * Creates a machine reached through a socket opened as it is.
     *
     * @param name What the person calls it.
     * @param socket The unix socket.
     */
    public Machine(String name, Path socket) {
        this(name, Objects.requireNonNull(socket, "socket"), null, null, null, null);
    }

    /**
     * Creates a machine that is a WSL distribution of this computer.
     *
     * @param name What the person calls it.
     * @param distribution The distribution's name, as {@code wsl.exe -l} lists it.
     * @return The machine.
     */
    public static Machine wsl(String name, String distribution) {
        return new Machine(
                name, null, null, null, Objects.requireNonNull(distribution, "distribution"), null);
    }

    /**
     * Creates a machine the plugin relays to over ssh, as it does from Windows.
     *
     * @param name What the person calls it.
     * @param host Where the machine is, as the ssh configuration names it.
     * @param remoteSocket The daemon's socket there.
     * @param sshConfig The ssh configuration that reaches the host.
     * @return The machine.
     */
    public static Machine overSsh(String name, String host, String remoteSocket, Path sshConfig) {
        return new Machine(
                name,
                null,
                Objects.requireNonNull(host, "host"),
                Objects.requireNonNull(remoteSocket, "remoteSocket"),
                null,
                Objects.requireNonNull(sshConfig, "sshConfig"));
    }

    /**
     * Tells whether the machine is reached over ssh: relayed to {@code porelo daemon connect} on
     * Windows, tunnelled to elsewhere.
     *
     * @return {@code true} when the machine names a host.
     */
    public boolean relayedOverSsh() {
        return host != null;
    }

    /**
     * Tells whether the machine is a WSL distribution the plugin reaches through {@code wsl.exe}.
     *
     * @return {@code true} when it names a distribution.
     */
    public boolean inWsl() {
        return distribution != null;
    }
}

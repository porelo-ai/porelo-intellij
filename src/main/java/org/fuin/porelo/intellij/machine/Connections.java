package org.fuin.porelo.intellij.machine;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * The tunnels, relays and WSL bridges the plugin holds to reach its machines' daemons, each kept
 * while it forwards and raised again when it dropped.
 */
public final class Connections implements AutoCloseable {

    /** A machine's tunnel, relay or bridge, raised by one caller at a time. */
    private static final class Slot {

        private @Nullable Machine machine;

        private volatile @Nullable Up up;
    }

    /** What reaches a machine through a socket of the plugin's. */
    private interface Up extends AutoCloseable {

        Path socket();

        boolean up();

        @Override
        void close();
    }

    // One lock each: a map's own would let one machine's slow ssh hold up another's.
    private final Map<String, Slot> slots = new ConcurrentHashMap<>();

    private final Supplier<Path> runtimeDirectory;

    private final List<String> ssh;

    private final List<String> wsl;

    private final boolean relay;

    private volatile boolean closed;

    /**
     * Holds no connection yet.
     *
     * @param runtimeDirectory Where the plugin's ends go, made when asked.
     * @param ssh The ssh command, {@code ssh}, or Windows' own {@code ssh.exe} there, unless a test
     *     stands in for it.
     * @param wsl The {@code wsl.exe} command, {@code wsl.exe} unless a test stands in for it.
     * @param relay Whether a machine over ssh is relayed to through {@code porelo daemon connect},
     *     as on Windows, which cannot forward to a unix socket; elsewhere the plugin raises its own
     *     tunnel to it.
     */
    public Connections(
            Supplier<Path> runtimeDirectory, List<String> ssh, List<String> wsl, boolean relay) {
        this.runtimeDirectory = runtimeDirectory;
        this.ssh = List.copyOf(ssh);
        this.wsl = List.copyOf(wsl);
        this.relay = relay;
    }

    /**
     * Returns the socket a gate to a machine connects to, raising its tunnel, relay or bridge first
     * when it needs one that is not up.
     *
     * @param machine The machine.
     * @param factors The factors last read from the machine, or all four at 1.0; one raised now
     *     waits on its start by them.
     * @return Its daemon's socket, or the plugin's end of a tunnel, relay or bridge to it.
     * @throws MachinesException If the tunnel, relay or bridge cannot be raised.
     */
    public Path socketOf(Machine machine, LimitFactors factors) {
        // A read or a decision that ends after the IDE closed would leave a new ssh behind.
        if (closed) {
            throw closing(machine);
        }
        if (!machine.inWsl() && !machine.relayedOverSsh()) {
            return Objects.requireNonNull(
                    machine.socket(), "a machine reached directly has a socket");
        }
        final Slot slot = slots.computeIfAbsent(machine.name(), name -> new Slot());
        synchronized (slot) {
            final Up existing = slot.up;
            if (existing != null && existing.up() && machine.equals(slot.machine)) {
                return existing.socket();
            }
            slot.up = null;
            if (existing != null) {
                existing.close();
            }
            final Up raised = raised(machine, factors);
            slot.machine = machine;
            slot.up = raised;
            // One opened while the IDE closed may be in no list that closing read, so it is ended
            // here.
            if (closed) {
                final MachinesException closing = closing(machine);
                try {
                    raised.close();
                } catch (RuntimeException ex) {
                    closing.addSuppressed(ex);
                }
                throw closing;
            }
            return raised.socket();
        }
    }

    private Up raised(Machine machine, LimitFactors factors) {
        final Path directory = runtimeDirectory.get();
        if (machine.inWsl()) {
            final WslBridge bridge = WslBridge.open(machine, directory, wsl, factors);
            return up(bridge::socket, bridge::up, bridge::close);
        }
        if (relay) {
            final Relay relayed = Relay.overSsh(machine, directory, ssh, factors);
            return up(relayed::socket, relayed::up, relayed::close);
        }
        final Tunnel tunnel = Tunnel.raise(machine, directory, ssh, factors);
        return up(tunnel::socket, tunnel::up, tunnel::close);
    }

    private static Up up(Supplier<Path> socket, BooleanSupplier up, Runnable close) {
        return new Up() {
            @Override
            public Path socket() {
                return socket.get();
            }

            @Override
            public boolean up() {
                return up.getAsBoolean();
            }

            @Override
            public void close() {
                close.run();
            }
        };
    }

    private static MachinesException closing(Machine machine) {
        return new MachinesException(
                "The plugin is closing; '" + machine.name() + "' is not reached");
    }

    @Override
    public void close() {
        closed = true;
        // Each is closed even if another fails, so no ssh or wsl.exe outlives the IDE for that.
        MachinesException failed = null;
        for (final Slot slot : slots.values()) {
            final Up open = slot.up;
            if (open == null) {
                continue;
            }
            try {
                open.close();
            } catch (RuntimeException ex) {
                if (failed == null) {
                    failed =
                            new MachinesException(
                                    "Cannot close a connection: " + ex.getMessage(), ex);
                } else {
                    failed.addSuppressed(ex);
                }
            }
        }
        if (failed != null) {
            throw failed;
        }
    }
}

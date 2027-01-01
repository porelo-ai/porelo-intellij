package org.fuin.porelo.intellij.ide;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.openapi.Disposable;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.gate.HeldItem;
import org.fuin.porelo.intellij.gate.HeldList;
import org.fuin.porelo.intellij.gate.HeldState;
import org.fuin.porelo.intellij.gate.PausedException;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.machine.Machine;
import org.jspecify.annotations.Nullable;

/** Holds the held-item streams, state, listeners, and notifications for all machines. */
final class HeldWatch {

    private final PoreloWatch watch;

    /** Each machine's stream of tasks, followed for their held items. */
    private final Streams streams;

    private final Turns reads = new Turns("Porelo held items of ");

    /** Each machine's tasks' held counts as last answered, kept across a stream that reopens. */
    private final Map<String, Map<String, Integer>> heldCounts = new ConcurrentHashMap<>();

    private final List<Consumer<Held>> heldListeners = new CopyOnWriteArrayList<>();

    private volatile Held held = Held.NONE;

    private volatile List<Machine> followed = List.of();

    /** Guards each change of {@link #held}; never held while a machine is asked. */
    private final Object heldLock = new Object();

    /** One lock per machine, held while its items are read. */
    private final Map<String, Object> heldReads = new ConcurrentHashMap<>();

    HeldWatch(PoreloWatch watch) {
        this.watch = watch;
        this.streams = new Streams(watch, "tasks", Following::new);
    }

    Held held() {
        return held;
    }

    void listenHeld(Consumer<Held> listener, Disposable parent) {
        heldListeners.add(listener);
        com.intellij.openapi.util.Disposer.register(parent, () -> heldListeners.remove(listener));
    }

    /** Reads the items of every machine followed again, in the background. */
    void readAll() {
        followed.forEach(this::read);
    }

    /** Reads one machine's items again, in the background. */
    void read(Machine machine) {
        reads.ask(machine.name(), () -> readHeld(machine));
    }

    /** Follows the machines listed now, and forgets what others held. */
    void follow(List<Machine> listed) {
        synchronized (heldLock) {
            followed = List.copyOf(listed);
        }
        streams.only(listed, this::forgetHeld);
        final java.util.Set<String> shown = new java.util.HashSet<>(held.items().keySet());
        shown.addAll(held.unreadable().keySet());
        listed.forEach(machine -> shown.remove(machine.name()));
        shown.forEach(this::forgetHeld);
    }

    void end() {
        reads.end();
        streams.end();
    }

    /**
     * Follows a machine's stream of tasks for their held counts: its held items are read again
     * whenever a count or a revision moved, and a task whose count rose is announced once they are
     * read.
     */
    private final class Following implements Streams.Followed {

        private final Machine machine;

        Following(Machine machine) {
            this.machine = machine;
        }

        @Override
        public void follow(Gate gate, Runnable delivered) {
            // A stream opened again reads once, since what it missed is unknown.
            final java.util.concurrent.atomic.AtomicReference<@Nullable HeldState> answered =
                    new java.util.concurrent.atomic.AtomicReference<>();
            gate.watchHeld(
                    state -> {
                        delivered.run();
                        final Map<String, @Nullable Integer> counts = state.counts();
                        final Map<String, Integer> before =
                                heldCounts.getOrDefault(machine.name(), Map.of());
                        heldCounts.put(machine.name(), Held.known(before, counts));
                        updateHeld(machine, now -> now.counted(machine.name(), state));
                        if (!state.equals(answered.getAndSet(state))) {
                            readHeld(machine);
                        }
                        announceHeld(state, machine.name(), Held.rose(before, counts));
                    });
        }

        // A stream that ended may be a daemon that went; reading it again says so. One that
        // answers the read but not the stream is said too: no rise would be announced.
        @Override
        public void ended(@Nullable String why) {
            if (readHeld(machine) && why != null) {
                updateHeld(
                        machine,
                        before ->
                                before.unreadable(
                                        machine.name(),
                                        "its count of held items cannot be followed: " + why));
            }
        }
    }

    // One read per machine at a time, so an older answer is never published after a newer one.
    boolean readHeld(Machine machine) {
        synchronized (heldReads.computeIfAbsent(machine.name(), name -> new Object())) {
            final String name = machine.name();
            final String what = "Reading the items held on " + name;
            final HeldList read;
            try (WaitedOn ignored =
                    new WaitedOn(
                            () ->
                                    updateHeld(
                                            machine,
                                            now -> now.silent(Waiting.Silent.waitedOn(name))))) {
                read = watch.calls().read(machine, what, gate -> gate.heldItems(null));
            } catch (PausedException ex) {
                updateHeld(machine, before -> before.silent(Waiting.Silent.paused(name, ex)));
                return false;
            } catch (RuntimeException ex) {
                // An interrupted read is none that failed: the IDE closes, or the machine is
                // listed no longer.
                if (!Thread.currentThread().isInterrupted()) {
                    final String why = Failures.LOG.failed(what, ex);
                    updateHeld(machine, before -> before.unreadable(name, why));
                }
                return false;
            }
            updateHeld(machine, before -> before.with(name, read));
            return true;
        }
    }

    // Behind a read under way, whose answer may be older than the change.
    void changed(Machine machine, HeldItem item) {
        synchronized (heldReads.computeIfAbsent(machine.name(), name -> new Object())) {
            updateHeld(machine, before -> before.changed(machine.name(), item));
        }
    }

    private void forgetHeld(String machine) {
        heldCounts.remove(machine);
        updateHeld(null, before -> before.without(machine));
    }

    /**
     * Changes what is held and tells the listeners.
     *
     * @param machine The machine it is of; what one followed no longer, or listed otherwise by now,
     *     said is dropped. {@code null} when it is of no answer.
     * @param change What it changes.
     */
    private void updateHeld(
            @Nullable Machine machine, java.util.function.UnaryOperator<Held> change) {
        final Held now;
        synchronized (heldLock) {
            if (machine != null && !followed.contains(machine)) {
                return;
            }
            now = change.apply(held);
            held = now;
        }
        publishHeld(now);
    }

    private void publishHeld(Held now) {
        for (final Consumer<Held> listener : heldListeners) {
            try {
                listener.accept(now);
            } catch (RuntimeException ex) {
                PoreloWatch.LOG.warn("A listener of the held items failed", ex);
            }
        }
    }

    private static void announceHeld(HeldState state, String machine, Map<String, Integer> rose) {
        rose.forEach(
                (task, count) -> {
                    try {
                        final Notification notification =
                                PoreloWatch.notification(
                                        count == 1
                                                ? "One item held for your decision"
                                                : count + " items held for your decision",
                                        Notices.heldContent(
                                                task, machine, state.protections().get(task)));
                        notification.addAction(
                                NotificationAction.create(
                                        "Show",
                                        (event, shown) -> {
                                            if (event.getProject() != null) {
                                                HeldPanel.show(event.getProject());
                                                shown.expire();
                                            }
                                        }));
                        notification.notify(null);
                    } catch (RuntimeException ex) {
                        PoreloWatch.LOG.warn("Cannot announce the items held by " + task, ex);
                    }
                });
    }
}

package org.fuin.porelo.intellij.ide;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.openapi.Disposable;
import com.intellij.util.concurrency.AppExecutorUtil;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.fuin.porelo.intellij.gate.Causes;
import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.gate.Gates;
import org.fuin.porelo.intellij.gate.HeldItem;
import org.fuin.porelo.intellij.gate.HeldList;
import org.fuin.porelo.intellij.gate.HeldState;
import org.fuin.porelo.intellij.machine.Machine;
import org.jspecify.annotations.Nullable;

/** Holds the held-item streams, state, listeners, and notifications for all machines. */
final class HeldWatch {

    private final PoreloWatch watch;

    private final java.util.Set<Gate> streaming;

    /** The machines whose stream of tasks is followed for their held items, by name. */
    private final Map<String, Thread> heldStreams = new ConcurrentHashMap<>();

    /** Each machine's tasks' held counts as last answered, kept across a stream that reopens. */
    private final Map<String, Map<String, Integer>> heldCounts = new ConcurrentHashMap<>();

    private final List<Consumer<Held>> heldListeners = new CopyOnWriteArrayList<>();

    private volatile Held held = Held.NONE;

    /** Guards each change of {@link #held}; never held while a machine is asked. */
    private final Object heldLock = new Object();

    /** One lock per machine, held while its items are read. */
    private final Map<String, Object> heldReads = new ConcurrentHashMap<>();

    HeldWatch(PoreloWatch watch, java.util.Set<Gate> streaming) {
        this.watch = watch;
        this.streaming = streaming;
    }

    Held held() {
        return held;
    }

    void listenHeld(Consumer<Held> listener, Disposable parent) {
        heldListeners.add(listener);
        com.intellij.openapi.util.Disposer.register(parent, () -> heldListeners.remove(listener));
    }

    void readHeldNow() {
        AppExecutorUtil.getAppExecutorService()
                .execute(
                        () -> {
                            final List<Machine> listed;
                            try {
                                listed = PoreloWatch.machines().read().machines();
                            } catch (RuntimeException ex) {
                                // Already said by the read of what waits.
                                return;
                            }
                            listed.forEach(this::readHeld);
                        });
    }

    void forgetUnlisted(java.util.Set<String> names) {
        final java.util.Set<String> shown = new java.util.HashSet<>(held.items().keySet());
        shown.addAll(held.unreadable().keySet());
        for (final String gone : shown) {
            if (!names.contains(gone)) {
                forgetHeld(gone);
            }
        }
    }

    void follow(Machine machine) {
        heldStreams.computeIfAbsent(
                machine.name(),
                name ->
                        Thread.ofVirtual()
                                .name("Porelo held items of " + name)
                                .start(() -> streamHeld(machine)));
    }

    /**
     * Follows a machine's stream of tasks for their held counts: its held items are read again
     * whenever a count or a revision moved, and a task whose count rose is announced once they are
     * read.
     */
    private void streamHeld(Machine machine) {
        final Reopening reopening = new Reopening();
        try {
            while (!watch.disposed() && PoreloWatch.listed(machine)) {
                Gate gate = null;
                @Nullable String ended = null;
                try {
                    gate = watch.opened(machine);
                    streaming.add(gate);
                    // A stream opened again reads once, since what it missed is unknown.
                    final java.util.concurrent.atomic.AtomicReference<@Nullable HeldState>
                            answered = new java.util.concurrent.atomic.AtomicReference<>();
                    gate.watchHeld(
                            state -> {
                                reopening.delivered();
                                final Map<String, @Nullable Integer> counts = state.counts();
                                final Map<String, Integer> before =
                                        heldCounts.getOrDefault(machine.name(), Map.of());
                                heldCounts.put(machine.name(), Held.known(before, counts));
                                updateHeld(now -> now.counted(machine.name(), counts));
                                if (!state.equals(answered.getAndSet(state))) {
                                    readHeld(machine);
                                }
                                announceHeld(machine.name(), Held.rose(before, counts));
                            });
                } catch (RuntimeException ex) {
                    ended = Causes.words(ex);
                    PoreloWatch.LOG.info(
                            "The stream of tasks of "
                                    + machine.name()
                                    + " ended: "
                                    + Failures.line(ended));
                } finally {
                    if (gate != null) {
                        streaming.remove(gate);
                        Gates.closeQuietly(gate);
                    }
                }
                if (watch.disposed()) {
                    return;
                }
                // A stream that ended may be a daemon that went; reading it again says so. One
                // that answers the read but not the stream is said too: no rise would be announced.
                if (readHeld(machine) && ended != null) {
                    final String why = ended;
                    updateHeld(
                            before ->
                                    before.unreadable(
                                            machine.name(),
                                            "its count of held items cannot be followed: " + why));
                }
                final Duration wait = reopening.next(watch.factorsOf(machine));
                PoreloWatch.LOG.info(
                        "The stream of tasks of "
                                + machine.name()
                                + " waits "
                                + wait.toSeconds()
                                + " s before it is opened again");
                Thread.sleep(wait.toMillis());
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            // A machine listed again under its name meanwhile has a stream of its own, kept.
            if (heldStreams.remove(machine.name(), Thread.currentThread())
                    && !watch.disposed()
                    && !named(machine.name())) {
                forgetHeld(machine.name());
            }
        }
    }

    // One read per machine at a time, so an older answer is never published after a newer one.
    boolean readHeld(Machine machine) {
        synchronized (heldReads.computeIfAbsent(machine.name(), name -> new Object())) {
            final String what = "Reading the items held on " + machine.name();
            try {
                final HeldList read =
                        watch.calls().read(machine, what, gate -> gate.heldItems(null));
                updateHeld(before -> before.with(machine.name(), read));
                return true;
            } catch (RuntimeException ex) {
                final String why = Failures.LOG.failed(what, ex);
                updateHeld(before -> before.unreadable(machine.name(), why));
                return false;
            }
        }
    }

    // Behind a read under way, whose answer may be older than the change.
    void changed(Machine machine, HeldItem item) {
        synchronized (heldReads.computeIfAbsent(machine.name(), name -> new Object())) {
            updateHeld(before -> before.changed(machine.name(), item));
        }
    }

    private static boolean named(String name) {
        try {
            return PoreloWatch.machines().read().machines().stream()
                    .anyMatch(one -> one.name().equals(name));
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private void forgetHeld(String machine) {
        heldCounts.remove(machine);
        updateHeld(before -> before.without(machine));
    }

    private void updateHeld(java.util.function.UnaryOperator<Held> change) {
        final Held now;
        synchronized (heldLock) {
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

    private static void announceHeld(String machine, Map<String, Integer> rose) {
        rose.forEach(
                (task, count) -> {
                    try {
                        final Notification notification =
                                PoreloWatch.notification(
                                        count == 1
                                                ? "One item held for your decision"
                                                : count + " items held for your decision",
                                        Notices.heldContent(task, machine));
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

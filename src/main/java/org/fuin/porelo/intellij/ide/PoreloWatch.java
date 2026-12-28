package org.fuin.porelo.intellij.ide;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.util.concurrency.AppExecutorUtil;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.intellij.cache.ReviewCache;
import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.gate.HeldFile;
import org.fuin.porelo.intellij.gate.HeldItem;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.gate.WaitingReader;
import org.fuin.porelo.intellij.machine.Connections;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.machine.Machines;
import org.fuin.porelo.intellij.machine.MachinesException;
import org.fuin.porelo.intellij.usecase.Caches;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * Reads what waits at every machine's gates, once a minute times the daemons' polling factor and on
 * demand, whatever project is open or none, and says when something new waits.
 *
 * <p>Each tunnel it raises is kept while it forwards and closed with the IDE; a tunnel that dropped
 * is raised again at the next read.
 */
@Service(Service.Level.APP)
public final class PoreloWatch implements Disposable {

    /** The notification group, as {@code plugin.xml} declares it. */
    public static final String NOTIFICATIONS = "Porelo";

    /** How often every machine is read, before the polling factor. */
    private static final Duration EVERY = Duration.ofSeconds(60);

    /**
     * How long a machine's stream that ended waits before it is opened again, before the factor.
     */
    private static final Duration REOPEN = Duration.ofSeconds(10);

    /**
     * The factors each machine's daemon answered last, by name, for what starts before it is asked.
     */
    private final Map<String, LimitFactors> factors = new ConcurrentHashMap<>();

    /** The gates the streams hold open, closed with the IDE, which ends their streams. */
    private final java.util.Set<Gate> streaming =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private volatile boolean disposed;

    private final Connections connections =
            new Connections(
                    PoreloWatch::runtimeDirectory,
                    List.of(machines().ssh()),
                    List.of("wsl.exe"),
                    windows());

    private final List<Consumer<Snapshot>> listeners = new CopyOnWriteArrayList<>();

    static final Logger LOG = Logger.getInstance(PoreloWatch.class);

    private volatile Snapshot last = Snapshot.NONE;

    private final ProjectStreams projectStreams = new ProjectStreams(this, streaming);

    private final HeldWatch heldWatch = new HeldWatch(this, streaming);

    /**
     * Held while machines are asked and what they said is told, so an older answer is never told
     * after a newer one; never taken on the event thread.
     */
    private final Object reading = new Object();

    /** What has been announced, kept across a read in which its machine did not answer. */
    private Waiting seen = Waiting.NONE;

    private @Nullable ScheduledFuture<?> schedule;

    private final Supplier<Machines> listing;

    /** The IDE's own watch, of the machines the person listed. */
    public PoreloWatch() {
        this(PoreloWatch::machines);
    }

    PoreloWatch(Supplier<Machines> listing) {
        this.listing = listing;
    }

    /**
     * Returns the IDE's one watch.
     *
     * @return It.
     */
    public static PoreloWatch get() {
        return ApplicationManager.getApplication().getService(PoreloWatch.class);
    }

    /** Starts reading, from now; a second call changes nothing. */
    public synchronized void start() {
        if (schedule == null) {
            next(Duration.ZERO);
        }
    }

    private synchronized void next(Duration delay) {
        if (!disposed) {
            schedule =
                    AppExecutorUtil.getAppScheduledExecutorService()
                            .schedule(this::tick, delay.toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    // Scheduled anew after each read, so a polling factor read meanwhile sets the next delay.
    private void tick() {
        try {
            read();
        } finally {
            next(every(listedFactors()));
        }
    }

    /**
     * Returns how long until every machine is read again.
     *
     * @param read The factors the machines answered.
     * @return A minute times the largest polling factor among them, which looks least often.
     */
    static Duration every(Collection<LimitFactors> read) {
        return widest(read).polling(EVERY);
    }

    /**
     * Returns, for each of the four, the largest factor any machine answered: what a limit that
     * serves no one machine waits by.
     *
     * @param read The factors the machines answered.
     * @return The largest of each, or all four at 1.0 when none answered.
     */
    static LimitFactors widest(Collection<LimitFactors> read) {
        if (read.isEmpty()) {
            return LimitFactors.DEFAULT;
        }
        final LimitFactors first = read.iterator().next();
        BigDecimal services = first.services();
        BigDecimal machines = first.machines();
        BigDecimal polling = first.polling();
        BigDecimal retries = first.retries();
        for (final LimitFactors one : read) {
            services = services.max(one.services());
            machines = machines.max(one.machines());
            polling = polling.max(one.polling());
            retries = retries.max(one.retries());
        }
        return new LimitFactors(services, machines, polling, retries);
    }

    /**
     * Returns the factors of the machines still listed, so one taken out no longer counts.
     *
     * @param read The factors read, by machine name.
     * @param listed The names of the machines listed now.
     * @return Their factors.
     */
    static Collection<LimitFactors> ofListed(
            Map<String, LimitFactors> read, java.util.Set<String> listed) {
        return read.entrySet().stream()
                .filter(entry -> listed.contains(entry.getKey()))
                .map(Map.Entry::getValue)
                .toList();
    }

    // A list that cannot be read counts no machine, so every limit waits by 1.0.
    private Collection<LimitFactors> listedFactors() {
        try {
            return ofListed(
                    factors,
                    machines().read().machines().stream()
                            .map(Machine::name)
                            .collect(java.util.stream.Collectors.toSet()));
        } catch (RuntimeException ex) {
            return List.of();
        }
    }

    /**
     * Returns how long a machine's stream that ended waits before it is opened again.
     *
     * @param machine The factors its daemon answered last.
     * @return Ten seconds times its retries factor.
     */
    static Duration reopen(LimitFactors machine) {
        return machine.retryPause(REOPEN);
    }

    /** Reads again now, in the background. */
    public void readNow() {
        AppExecutorUtil.getAppExecutorService().execute(this::read);
    }

    /**
     * Returns what was read last.
     *
     * @return The last snapshot.
     */
    public Snapshot last() {
        return last;
    }

    /**
     * Tells a listener every new snapshot, on the thread that read it, until the given parent is
     * disposed.
     *
     * @param listener Gets each snapshot.
     * @param parent Ends the listening when it is disposed.
     */
    public void listen(Consumer<Snapshot> listener, Disposable parent) {
        listeners.add(listener);
        com.intellij.openapi.util.Disposer.register(parent, () -> listeners.remove(listener));
    }

    /**
     * Returns the held items read last.
     *
     * @return Every machine's held items, and the machines that could not be read.
     */
    public Held held() {
        return heldWatch.held();
    }

    /**
     * Tells a listener that the held items changed, on the thread that read them, until the given
     * parent is disposed; two machines' changes may arrive out of order, so {@link #held()} gives
     * what stands now.
     *
     * @param listener Gets each state.
     * @param parent Ends the listening when it is disposed.
     */
    public void listenHeld(Consumer<Held> listener, Disposable parent) {
        heldWatch.listenHeld(listener, parent);
    }

    /** Reads every listed machine's held items again now, in the background. */
    public void readHeldNow() {
        heldWatch.readHeldNow();
    }

    /**
     * Decides one held item as it was shown, then reads that machine's held items again, whether
     * the daemon took the decision or refused it, so what is shown is what stands now.
     *
     * <p>Blocks; never call it on the event thread.
     *
     * @param machine The name of the machine that holds it.
     * @param item The item as it was shown.
     * @param decision What is decided.
     * @throws org.fuin.porelo.intellij.gate.ItemRefusedException If the daemon refused it.
     * @throws org.fuin.porelo.intellij.gate.GateException If the daemon could not be asked.
     * @throws MachinesException If the machine is no longer listed.
     */
    public void decide(String machine, HeldItem item, HeldItem.Decision decision) {
        final Machine listed = listed(machine, "nothing was decided");
        try (Gate gate = gate(listed)) {
            gate.decideItem(item, decision);
        } finally {
            heldWatch.readHeld(listed);
        }
    }

    /**
     * Changes the text of one held item at its machine and then reads that machine's items again.
     * Asks the daemon, so never on the UI thread.
     *
     * @param machine The machine that holds the item, by name.
     * @param item The item as it was shown.
     * @param text The new text.
     * @return The item as the daemon holds it now.
     * @throws org.fuin.porelo.intellij.gate.ItemRefusedException If the daemon refused it; nothing
     *     was changed.
     * @throws org.fuin.porelo.intellij.gate.GateException If the daemon could not be asked.
     * @throws MachinesException If the machine is no longer listed.
     */
    HeldItem edit(String machine, HeldItem item, String text) {
        final Machine listed = listed(machine, "nothing was changed");
        try (Gate gate = gate(listed)) {
            final HeldItem changed = gate.editItem(item, text);
            heldWatch.changed(listed, changed);
            return changed;
        } finally {
            heldWatch.readHeld(listed);
        }
    }

    /**
     * Reads the file a held comment stands on. Asks the daemon, so never on the UI thread.
     *
     * @param machine The machine that holds the comment, by name.
     * @param item The comment.
     * @return Its file on both sides.
     * @throws org.fuin.porelo.intellij.gate.GateException If the daemon could not be asked or
     *     refused.
     * @throws MachinesException If the machine is no longer listed.
     */
    HeldFile heldFile(String machine, HeldItem item) {
        try (Gate gate = gate(listed(machine, "nothing was read"))) {
            return gate.heldFile(item);
        }
    }

    private static Machine listed(String machine, String nothing) {
        return machines().read().machines().stream()
                .filter(one -> one.name().equals(machine))
                .findFirst()
                .orElseThrow(
                        () ->
                                new MachinesException(
                                        "The machine "
                                                + machine
                                                + " is no longer listed; "
                                                + nothing));
    }

    /**
     * Returns the plugin's own cache, with the waits each machine's daemon answered.
     *
     * @return The caches.
     */
    Caches caches() {
        return new Caches() {
            @Override
            public ReviewCache of(Machine machine) {
                return cache(factorsOf(machine));
            }

            @Override
            public ReviewCache local() {
                return anyCache();
            }
        };
    }

    /**
     * Returns a repository's remotes.
     *
     * @param root The git root of the person's repository.
     * @return Each remote's name and address.
     */
    Map<String, String> remotes(Path root) {
        return OpenProjects.remotes(anyCache().remoteUrls(root));
    }

    /**
     * Returns the directory that holds a repository's branches.
     *
     * @param root The git root of the person's repository.
     * @return Its path.
     */
    Path gitDirectory(Path root) {
        return anyCache().gitDirectory(root);
    }

    // A repository of the person's comes from no one machine.
    private ReviewCache anyCache() {
        return cache(widest(listedFactors()));
    }

    private static ReviewCache cache(LimitFactors factors) {
        final String set = System.getenv("XDG_CACHE_HOME");
        final Path root =
                set == null || set.isEmpty() || !Path.of(set).isAbsolute()
                        ? Path.of(System.getProperty("user.home"), ".cache")
                        : Path.of(set);
        return new ReviewCache(
                root.resolve("porelo-intellij"), Map.of(), machines().ssh(), factors);
    }

    /**
     * Opens a gate to a machine, through a tunnel when it needs one, and reads the factors its
     * daemon answers, which its later waits and this machine's next start follow.
     *
     * @param machine The machine.
     * @return The gate; the caller closes it.
     * @throws org.fuin.porelo.intellij.gate.GateException If the daemon answers no limits line.
     */
    public Gate gate(Machine machine) {
        final LimitFactors known = factorsOf(machine);
        final Gate gate = new Gate(connections.socketOf(machine, known), known);
        try {
            factors.put(machine.name(), gate.limits());
        } catch (RuntimeException ex) {
            closeQuietly(gate);
            throw ex;
        }
        return gate;
    }

    LimitFactors factorsOf(Machine machine) {
        return factors.getOrDefault(machine.name(), LimitFactors.DEFAULT);
    }

    boolean disposed() {
        return disposed;
    }

    @Override
    public synchronized void dispose() {
        disposed = true;
        if (schedule != null) {
            schedule.cancel(true);
        }
        streaming.forEach(PoreloWatch::closeQuietly);
        connections.close();
    }

    private void read() {
        readAnd(
                before ->
                        WaitingReader.read(
                                listing.get().read(), this::gate, before.waiting(), Failures.LOG));
        follow();
    }

    /**
     * Reads one machine again, keeping what the others said, as porelo-connections' list names it
     * now, so a stream opened before its configuration went cannot read it.
     */
    void read(Machine machine) {
        readAnd(
                before ->
                        before.waiting()
                                .readOne(listing.get().read(), machine, this::gate, Failures.LOG));
    }

    // The event thread takes the watch's own lock to start it, so nothing that may wait, such as a
    // machine or git, runs under that one.
    private void readAnd(Function<Snapshot, Waiting> read) {
        synchronized (reading) {
            final Snapshot before = last;
            publish(before, Snapshot.after(before, () -> read.apply(before)));
        }
    }

    /**
     * Follows the stream of projects of every machine listed, so a push is announced within seconds
     * of its arrival; the minute's read stays for a machine whose stream is not open.
     */
    private void follow() {
        final List<Machine> listed;
        try {
            listed = listing.get().read().machines();
        } catch (RuntimeException ex) {
            // Already said by the read.
            return;
        }
        final java.util.Set<String> names =
                listed.stream().map(Machine::name).collect(java.util.stream.Collectors.toSet());
        heldWatch.forgetUnlisted(names);
        for (final Machine machine : listed) {
            heldWatch.follow(machine);
            projectStreams.follow(machine);
        }
    }

    static boolean listed(Machine machine) {
        try {
            return machines().read().machines().contains(machine);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    // A stream's gate is closed to end it; closing what already ended is no news.
    static void closeQuietly(Gate gate) {
        try {
            gate.close();
        } catch (RuntimeException ex) {
            // See above.
        }
    }

    private void publish(Snapshot before, Snapshot now) {
        last = now;
        // Nothing here may end the scheduled reads: a failed notice or listener is logged.
        try {
            NewPushNotices.tell(before, now, seen);
        } catch (RuntimeException ex) {
            LOG.warn("Cannot tell what is new", ex);
        }
        seen = now.waiting().seenAfter(seen);
        for (final Consumer<Snapshot> listener : listeners) {
            try {
                listener.accept(now);
            } catch (RuntimeException ex) {
                LOG.warn("A listener of the watch failed", ex);
            }
        }
    }

    static Notification notification(String title, String content) {
        return NotificationGroupManager.getInstance()
                .getNotificationGroup(NOTIFICATIONS)
                .createNotification(title, content, NotificationType.INFORMATION);
    }

    private static Path runtimeDirectory() {
        final Path directory = machines().runtimeDirectory();
        try {
            java.nio.file.Files.createDirectories(directory);
        } catch (java.io.IOException ex) {
            throw new MachinesException("Cannot make " + directory + ": " + ex.getMessage(), ex);
        }
        return directory;
    }

    static Machines machines() {
        return new Machines(System.getenv(), Path.of(System.getProperty("user.home")), windows());
    }

    private static boolean windows() {
        return System.getProperty("os.name", "").startsWith("Windows");
    }
}

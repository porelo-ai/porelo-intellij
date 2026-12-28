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
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.fuin.porelo.intellij.cache.ReviewCache;
import org.fuin.porelo.intellij.gate.Gate;
import org.fuin.porelo.intellij.gate.GateException;
import org.fuin.porelo.intellij.gate.Gates;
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
 * demand, whatever project is open or none, and says when something new waits. The machines are
 * read side by side, so one that is silent delays no other.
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
     * The factors each machine's daemon answered last, by name, for what starts before it is asked.
     */
    private final Map<String, LimitFactors> factors = new ConcurrentHashMap<>();

    private volatile boolean disposed;

    private final Connections connections =
            new Connections(
                    PoreloWatch::runtimeDirectory,
                    List.of(machines().ssh()),
                    List.of("wsl.exe"),
                    windows());

    private final List<Consumer<Snapshot>> listeners = new CopyOnWriteArrayList<>();

    static final Logger LOG = Logger.getInstance(PoreloWatch.class);

    private final MachineCalls calls =
            new MachineCalls(
                    this::opened, this::factorsOf, line -> LOG.info(line), this::pauseChanged);

    private final Turns reads = new Turns("Porelo read of ");

    private volatile Snapshot last = Snapshot.NONE;

    private final Streams projectStreams =
            new Streams(this, "projects", machine -> new ProjectStreams(this, machine));

    private final HeldWatch heldWatch = new HeldWatch(this);

    /**
     * Held only while an answer is taken into what is shown, never while a machine, git or a
     * listener is waited for.
     */
    private final Object merging = new Object();

    /** Held while the list of machines is read and what is no longer listed is ended. */
    private final Object reconciling = new Object();

    /** Tells the listeners and the notices, in the order the answers were taken in. */
    private final ExecutorService telling =
            AppExecutorUtil.createBoundedApplicationPoolExecutor("Porelo watch tells", 1);

    /** The machines that answered since they were listed, whose first answer was summed up. */
    private final Set<String> answered = new HashSet<>();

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
            readAll();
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
    static Collection<LimitFactors> ofListed(Map<String, LimitFactors> read, Set<String> listed) {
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
                    listing.get().read().machines().stream()
                            .map(Machine::name)
                            .collect(java.util.stream.Collectors.toSet()));
        } catch (RuntimeException ex) {
            return List.of();
        }
    }

    /** Reads again now, in the background. */
    public void readNow() {
        AppExecutorUtil.getAppExecutorService().execute(this::readAll);
    }

    /** Reads again now, in the background, and asks a machine that is paused once. */
    public void readAgain() {
        AppExecutorUtil.getAppExecutorService()
                .execute(
                        () -> {
                            askPausedNow();
                            readAll();
                        });
    }

    // A list that cannot be read is said by the read that follows.
    private void askPausedNow() {
        final List<Machine> listed;
        try {
            listed = listing.get().read().machines();
        } catch (RuntimeException ex) {
            return;
        }
        listed.forEach(calls::askNow);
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
     * Tells a listener that something else is shown, with the last snapshot and on a background
     * thread, until the given parent is disposed.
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

    /**
     * Reads every listed machine's held items again now, in the background, and asks a machine that
     * is paused once.
     */
    public void readHeldAgain() {
        AppExecutorUtil.getAppExecutorService()
                .execute(
                        () -> {
                            askPausedNow();
                            heldWatch.readAll();
                        });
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
     * @throws GateException If the daemon could not be asked.
     * @throws MachinesException If the machine is no longer listed.
     */
    public void decide(String machine, HeldItem item, HeldItem.Decision decision) {
        final Machine listed = listed(machine, "nothing was decided");
        try (Gate gate = calls.open(listed)) {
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
     * @throws GateException If the daemon could not be asked.
     * @throws MachinesException If the machine is no longer listed.
     */
    HeldItem edit(String machine, HeldItem item, String text) {
        final Machine listed = listed(machine, "nothing was changed");
        try (Gate gate = calls.open(listed)) {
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
     * @throws GateException If the daemon could not be asked or refused.
     * @throws MachinesException If the machine is no longer listed.
     */
    HeldFile heldFile(String machine, HeldItem item) {
        return calls.read(
                listed(machine, "nothing was read"),
                "Reading the file of item " + item.id() + " on " + machine,
                gate -> gate.heldFile(item));
    }

    private Machine listed(String machine, String nothing) {
        return listing.get().read().machines().stream()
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
     * Returns the way every machine is asked: again after a wait where no answer came.
     *
     * @return The calls.
     */
    MachineCalls calls() {
        return calls;
    }

    /**
     * Opens a gate to a machine once, through a tunnel when it needs one, and reads the factors its
     * daemon answers, which its later waits and this machine's next start follow.
     *
     * @param machine The machine.
     * @return The gate; the caller closes it.
     * @throws GateException If the daemon answers no limits line.
     */
    Gate opened(Machine machine) {
        final LimitFactors known = factorsOf(machine);
        final Gate gate = new Gate(connections.socketOf(machine, known), known);
        try {
            factors.put(machine.name(), gate.limits());
        } catch (RuntimeException ex) {
            Gates.closeQuietly(gate);
            throw ex;
        }
        return gate;
    }

    LimitFactors factorsOf(Machine machine) {
        return factors.getOrDefault(machine.name(), LimitFactors.DEFAULT);
    }

    @Override
    public synchronized void dispose() {
        disposed = true;
        if (schedule != null) {
            schedule.cancel(true);
        }
        reads.end();
        projectStreams.end();
        heldWatch.end();
        telling.shutdownNow();
        connections.close();
    }

    /**
     * Reads the list of machines, asks each what waits, and follows their streams, so a push is
     * announced within seconds of its arrival; the minute's read stays for a machine whose stream
     * is not open.
     */
    private void readAll() {
        // In turn, so an older list never takes the place of a newer one. No machine is asked here.
        synchronized (reconciling) {
            final Machines.Listed listed;
            try {
                listed = listing.get().read();
            } catch (RuntimeException ex) {
                final String why = Failures.LOG.failed("Reading the machines", ex);
                take(null, before -> before.unlisted(why), false);
                return;
            }
            final List<Machine> machines = listed.machines();
            calls.only(machines);
            take(null, before -> before.listed(listed), false);
            machines.forEach(this::read);
            heldWatch.follow(machines);
            projectStreams.only(machines, gone -> {});
        }
    }

    /**
     * Reads what waits on one machine again, in the background: at once, or after the read of it
     * that is under way. Nothing is read for a machine listed no longer, or otherwise by now.
     */
    void read(Machine machine) {
        reads.ask(machine.name(), () -> readOne(machine));
    }

    private void readOne(Machine machine) {
        if (disposed || !last.machines().contains(machine)) {
            return;
        }
        final String name = machine.name();
        final Waiting read;
        try (WaitedOn ignored =
                new WaitedOn(() -> take(machine, before -> before.waitedOn(name), false))) {
            read = WaitingReader.read(List.of(machine), calls, last.waiting(), Failures.LOG);
        } catch (GateException ex) {
            // Interrupted, as the IDE closes.
            return;
        }
        take(machine, before -> before.with(name, read), read.silent().isEmpty());
    }

    // Both tabs show a pause as it begins, and are read again once it is over.
    private void pauseChanged(Machine machine) {
        read(machine);
        heldWatch.read(machine);
        final Instant until = calls.pausedUntil(machine);
        if (until != null) {
            // A little later than the pause ends, so the read is let through.
            final long delay = Duration.between(Instant.now(), until).toMillis() + 50;
            AppExecutorUtil.getAppScheduledExecutorService()
                    .schedule(() -> read(machine), Math.max(0, delay), TimeUnit.MILLISECONDS);
        }
    }

    /**
     * Takes what was read into what is shown and lets it be told.
     *
     * @param machine The machine it is of, or {@code null} for the list itself. What one listed no
     *     longer, or otherwise by now, said is dropped.
     * @param change What it changes.
     * @param answers Whether the machine answered.
     */
    private void take(@Nullable Machine machine, UnaryOperator<Snapshot> change, boolean answers) {
        synchronized (merging) {
            final Snapshot before = last;
            if (machine != null && !before.machines().contains(machine)) {
                return;
            }
            final Snapshot now = change.apply(before);
            last = now;
            final Waiting waiting = now.waiting();
            answered.retainAll(waiting.asked());
            final boolean first = answers && machine != null && answered.add(machine.name());
            final List<Waiting.Entry> fresh = waiting.newSince(seen);
            seen = waiting.seenAfter(seen);
            if (disposed || !now.differs(before)) {
                return;
            }
            telling.execute(
                    () -> {
                        if (first && machine != null) {
                            quietly(() -> NewPushNotices.first(machine.name(), fresh.size()));
                        } else {
                            quietly(() -> NewPushNotices.tell(fresh));
                        }
                        listeners.forEach(listener -> quietly(() -> listener.accept(last)));
                    });
        }
    }

    // One that fails must not keep the others from being told.
    private static void quietly(Runnable tell) {
        try {
            tell.run();
        } catch (RuntimeException ex) {
            LOG.warn("Telling what waits failed", ex);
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

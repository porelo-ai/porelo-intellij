package org.fuin.porelo.intellij.gate;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.machine.Machines;
import org.jspecify.annotations.Nullable;

/**
 * Everything that waits at the gates of every machine the person reaches, newest first, and the
 * machines that did not answer - which are said, never shown as having nothing.
 *
 * @param pushes What waits, newest first.
 * @param silent The machines that did not answer, each with why.
 * @param asked The names of the machines that answered or were silent; of any other nothing is
 *     known.
 */
public record Waiting(List<Entry> pushes, List<Silent> silent, Set<String> asked) {

    /** Nothing read yet, so no machine asked. */
    public static final Waiting NONE = new Waiting(List.of(), List.of(), Set.of());

    /**
     * Copies the lists.
     *
     * @param pushes What waits.
     * @param silent The machines that did not answer.
     * @param asked The names of the machines that answered or were silent.
     */
    public Waiting {
        pushes = List.copyOf(pushes);
        silent = List.copyOf(silent);
        asked = Set.copyOf(asked);
    }

    /**
     * Returns what waits now and did not wait before: a push that is new, or one that moved to
     * another commit.
     *
     * <p>A machine that was silent before and answers now has nothing new to say for that alone;
     * its pushes are new only if they were never seen.
     *
     * @param before What waited when last read.
     * @return What is new, newest first.
     */
    public List<Entry> newSince(Waiting before) {
        final java.util.Set<String> seen = new java.util.HashSet<>();
        before.pushes().forEach(entry -> seen.add(entry.key()));
        return pushes.stream().filter(entry -> !seen.contains(entry.key())).toList();
    }

    /**
     * Returns what has been seen once this is read: what waits now, and what waited before on the
     * machines that did not answer now, so a machine silent for one read has nothing new to say
     * when it answers again.
     *
     * @param before What had been seen before.
     * @return What has been seen.
     */
    public Waiting seenAfter(Waiting before) {
        final java.util.Set<String> silentNow = new java.util.HashSet<>();
        silent.forEach(machine -> silentNow.add(machine.machine()));
        final java.util.Set<String> known = new java.util.HashSet<>();
        pushes.forEach(entry -> known.add(entry.key()));
        final List<Entry> seen = new ArrayList<>(pushes);
        before.pushes().stream()
                .filter(entry -> silentNow.contains(entry.machine().name()))
                .filter(entry -> known.add(entry.key()))
                .forEach(seen::add);
        return new Waiting(seen, silent, asked);
    }

    /**
     * Tells whether a machine's projects say something else waits now than before: a repository
     * whose count of waiting pushes moved, one that appeared with pushes, or one that went while
     * pushes waited in it. Any other change, such as a task started, says nothing of the gate.
     *
     * @param before The projects the machine answered last.
     * @param now The projects it answers now.
     * @return Whether its gates are to be read again.
     */
    public static boolean pendingMoved(List<Project> before, List<Project> now) {
        return !counts(before).equals(counts(now));
    }

    private static java.util.Map<String, Integer> counts(List<Project> projects) {
        final java.util.Map<String, Integer> counts = new java.util.HashMap<>();
        for (final Project project : projects) {
            for (final Project.Repository repository : project.repositories()) {
                if (repository.pending() > 0) {
                    counts.put(project.name() + "\u0000" + repository.name(), repository.pending());
                }
            }
        }
        return counts;
    }

    /**
     * Returns what waits once one machine was read again: what that read says of it, and everything
     * of the other machines as it was. A machine that gave no answer keeps the pushes it answered
     * last, beside the word that it is silent.
     *
     * @param machine The machine's name.
     * @param read What reading that machine alone said.
     * @return What waits now, newest first.
     */
    public Waiting withMachine(String machine, Waiting read) {
        final boolean kept =
                read.silent().stream().anyMatch(silence -> silence.machine().equals(machine));
        final List<Entry> merged = new ArrayList<>();
        pushes.stream()
                .filter(entry -> kept || !entry.machine().name().equals(machine))
                .forEach(merged::add);
        merged.addAll(read.pushes());
        merged.sort(Comparator.comparing((Entry entry) -> entry.push().at()).reversed());
        final List<Silent> quiet = new ArrayList<>();
        // An entry the list itself rules out stays, whatever its namesake answers.
        silent.stream()
                .filter(
                        one ->
                                one.state() == Silent.State.UNREACHED
                                        || !one.machine().equals(machine))
                .forEach(quiet::add);
        quiet.addAll(read.silent());
        final Set<String> machines = new java.util.HashSet<>(asked);
        machines.addAll(read.asked());
        return new Waiting(merged, quiet, machines);
    }

    /**
     * Returns this with the machine waited on, as a read of it takes long.
     *
     * @param machine The machine's name.
     * @return What waits now.
     */
    public Waiting waitedOn(String machine) {
        return withMachine(
                machine,
                new Waiting(List.of(), List.of(Silent.waitedOn(machine)), Set.of(machine)));
    }

    /**
     * Returns what is known of the machines listed now: nothing of one taken out of the list or
     * listed otherwise since, and of each the list names but the plugin does not reach, why.
     *
     * @param listed The machines, as porelo-connections' list names them now.
     * @return What waits on them.
     */
    public Waiting listed(Machines.Listed listed) {
        final Set<String> names =
                listed.machines().stream()
                        .map(Machine::name)
                        .collect(java.util.stream.Collectors.toSet());
        final List<Silent> quiet = new ArrayList<>();
        silent.stream()
                .filter(one -> one.state() != Silent.State.UNREACHED)
                .filter(one -> names.contains(one.machine()))
                .forEach(quiet::add);
        final Set<String> machines = new java.util.HashSet<>(asked);
        machines.retainAll(names);
        for (final Machines.Unreachable entry : listed.unreachable()) {
            quiet.add(new Silent(entry.name(), Silent.State.UNREACHED, entry.why()));
            machines.add(entry.name());
        }
        return new Waiting(
                pushes.stream()
                        .filter(entry -> listed.machines().contains(entry.machine()))
                        .toList(),
                quiet,
                machines);
    }

    /**
     * Returns what a push's row says of its machine, whose last answer it is from.
     *
     * @param entry A push that waits.
     * @return Words that name the machine, or {@code null} when it answers or is only waited on.
     */
    public @Nullable String stale(Entry entry) {
        final String machine = entry.machine().name();
        for (final Silent one : silent) {
            if (one.machine().equals(machine)) {
                switch (one.state()) {
                    case NO_ANSWER -> {
                        return machine + " does not answer";
                    }
                    case PAUSED -> {
                        return machine + " is paused";
                    }
                    case WAITED_ON, UNREACHED -> {
                        // Its pushes may be as they were.
                    }
                }
            }
        }
        return null;
    }

    /**
     * Says what the push an open review shows is in this read: the same, moved to another commit,
     * gone from a machine that answered, or unknown because its machine did not answer or was not
     * asked, as one taken out of the list.
     *
     * @param shown The push as the review was opened with it.
     * @return What it is now.
     */
    public Now now(Entry shown) {
        final String machine = shown.machine().name();
        if (!asked.contains(machine)
                || silent.stream().anyMatch(one -> one.machine().equals(machine))) {
            return new Now.Unknown();
        }
        for (final Entry entry : pushes) {
            if (entry.machine().name().equals(machine)
                    && entry.project().equals(shown.project())
                    && entry.repository().equals(shown.repository())
                    && entry.push().name().equals(shown.push().name())) {
                return entry.push().commit().equals(shown.push().commit())
                        ? new Now.Same()
                        : new Now.Moved(entry);
            }
        }
        return new Now.Gone();
    }

    /** What the push an open review shows is in a newer read. */
    public sealed interface Now {

        /** It still waits at the commit shown. */
        record Same() implements Now {}

        /**
         * It waits at another commit.
         *
         * @param entry The push as it waits now.
         */
        record Moved(Entry entry) implements Now {}

        /** Its machine answered, and it waits no more: decided elsewhere. */
        record Gone() implements Now {}

        /** Its machine did not answer or was not asked, or nothing was read: nothing is said. */
        record Unknown() implements Now {}
    }

    /**
     * Returns what waits grouped by project and repository, the group with the newest push first.
     *
     * <p>A group's label is {@code project / repository}; where the same one waits on several
     * machines, each group also names its machine, and only then.
     *
     * @return The groups, each with its pushes newest first.
     */
    public List<Group> groups() {
        // Keyed apart from the label, which two places can share, such as project 'a / b' with
        // repository 'c' and project 'a' with repository 'b / c'.
        final java.util.Map<String, java.util.Set<String>> machines = new java.util.HashMap<>();
        for (final Entry entry : pushes) {
            machines.computeIfAbsent(place(entry), key -> new java.util.HashSet<>())
                    .add(entry.machine().name());
        }
        final java.util.Map<String, List<Entry>> groups = new java.util.LinkedHashMap<>();
        for (final Entry entry : pushes) {
            groups.computeIfAbsent(
                            place(entry)
                                    + (several(machines, entry)
                                            ? "\u0000" + entry.machine().name()
                                            : ""),
                            key -> new ArrayList<>())
                    .add(entry);
        }
        return groups.values().stream()
                .map(
                        group -> {
                            final Entry first = group.getFirst();
                            final String label = first.project() + " / " + first.repository();
                            return new Group(
                                    several(machines, first)
                                            ? label + " on " + first.machine().name()
                                            : label,
                                    group);
                        })
                .toList();
    }

    private static boolean several(
            java.util.Map<String, java.util.Set<String>> machines, Entry entry) {
        return machines.getOrDefault(place(entry), java.util.Set.of()).size() > 1;
    }

    private static String place(Entry entry) {
        return entry.project() + "\u0000" + entry.repository();
    }

    /**
     * Returns what waits grouped by machine and, under each, by project and repository; the machine
     * with the newest push first, and only machines where something waits.
     *
     * @return The machines, each with its groups, which name no machine.
     */
    public List<MachineGroup> byMachine() {
        final java.util.Map<String, List<Entry>> machines = new java.util.LinkedHashMap<>();
        for (final Entry entry : pushes) {
            machines.computeIfAbsent(entry.machine().name(), key -> new ArrayList<>()).add(entry);
        }
        return machines.entrySet().stream()
                .map(
                        machine ->
                                new MachineGroup(
                                        machine.getKey(),
                                        new Waiting(
                                                        machine.getValue(),
                                                        List.of(),
                                                        Set.of(machine.getKey()))
                                                .groups()))
                .toList();
    }

    /**
     * What waits on one machine.
     *
     * @param machine The machine's name.
     * @param groups Its projects and repositories where something waits.
     */
    public record MachineGroup(String machine, List<Group> groups) {

        /**
         * Copies the list.
         *
         * @param machine The machine's name.
         * @param groups The groups.
         */
        public MachineGroup {
            groups = List.copyOf(groups);
        }
    }

    /**
     * The pushes waiting at one repository's gate.
     *
     * @param label {@code project / repository}, with the machine where that alone does not say
     *     which.
     * @param pushes Its pushes, newest first.
     */
    public record Group(String label, List<Entry> pushes) {

        /**
         * Copies the list.
         *
         * @param label The label.
         * @param pushes The pushes.
         */
        public Group {
            pushes = List.copyOf(pushes);
        }
    }

    /**
     * One push that waits, and where.
     *
     * @param machine The machine whose gate it waits at.
     * @param project The project's name.
     * @param repository The repository's name.
     * @param mirror The path of the repository's gate mirror on the machine.
     * @param push The push.
     * @param farReaching How many of the files it changes reach far, as the daemon ranks them.
     */
    public record Entry(
            Machine machine,
            String project,
            String repository,
            String mirror,
            PendingPush push,
            int farReaching) {

        /**
         * Says where a review fetches this push from.
         *
         * <p>Over the host's ssh configuration to the host the plugin tunnels to, which {@link
         * Machine#sshConfig} names; for a WSL distribution, from the path Windows reaches it at;
         * from the mirror's path when the machine is this computer; and for a socket somebody else
         * forwards, from the ssh address the gate itself names.
         *
         * @param here Tells whether a directory exists on this computer.
         * @return A path or an {@code ssh://} address.
         * @throws GateException If the gate names no address that can be fetched from.
         */
        public String source(java.util.function.Predicate<String> here) {
            // The path is appended to a host or a distribution; anything but an absolute path of
            // its own would make it another host, port or distribution.
            if (!mirror.startsWith("/") || List.of(mirror.split("/")).contains("..")) {
                throw new GateException(
                        "The gate of "
                                + machine.name()
                                + " names the mirror '"
                                + mirror
                                + "', which is no absolute path of its own");
            }
            if (machine.distribution() != null) {
                return "//wsl.localhost/" + machine.distribution() + mirror;
            }
            if (machine.host() != null) {
                return "ssh://" + machine.host() + mirror;
            }
            if (here.test(mirror)) {
                return mirror;
            }
            // "git fetch <address> <refspec>", as the gate writes it for a person to run.
            final String[] words = push.fetch().strip().split("\\s+");
            if (words.length == 4
                    && words[0].equals("git")
                    && words[1].equals("fetch")
                    && words[2].startsWith("ssh://")
                    && words[2].endsWith(mirror)) {
                return words[2];
            }
            throw new GateException(
                    "The mirror "
                            + mirror
                            + " of "
                            + machine.name()
                            + " is not on this computer, and"
                            + " the gate names no ssh address for it: "
                            + push.fetch());
        }

        /**
         * Returns the ref the push waits under in the mirror. The gate names it, since the push's
         * name does not say it: the work of a removed task waits elsewhere than a task's push.
         *
         * @return The ref, such as {@code refs/porelo/incoming/<task>}.
         * @throws GateException If the gate's fetch names no ref.
         */
        public String ref() {
            // The last word of "git fetch <address> <ref>:<ref in the clone>"; an address may hold
            // spaces.
            final String words = push.fetch().strip();
            final String refs = words.substring(words.lastIndexOf(' ') + 1);
            final int colon = refs.indexOf(':');
            if (colon < 1) {
                throw new GateException(
                        "The gate of "
                                + machine.name()
                                + " names no ref that "
                                + push.name()
                                + " waits under: "
                                + push.fetch());
            }
            return refs.substring(0, colon);
        }

        /**
         * Returns the checkout the push goes into, where this computer reaches it as the daemon's
         * own: a path read on this computer for a daemon on another machine would be another
         * directory.
         *
         * @param here Tells whether a directory exists on this computer.
         * @return Its path as this computer names it, or {@code null} when the push goes elsewhere
         *     or its machine is another one.
         */
        public @Nullable String checkout(java.util.function.Predicate<String> here) {
            final @Nullable WorkTarget target = push.target();
            if (target == null || target.kind() != WorkTarget.Kind.CHECKOUT) {
                return null;
            }
            final String path = target.address();
            // As the mirror's: anything else could name another host or distribution.
            if (!path.startsWith("/")
                    || path.startsWith("//")
                    || List.of(path.split("/")).contains("..")) {
                return null;
            }
            if (machine.distribution() != null) {
                // Windows reads a backslash as another separator, so such a path could climb out.
                return path.contains("\\")
                        ? null
                        : "//wsl.localhost/" + machine.distribution() + path;
            }
            return machine.host() == null && here.test(mirror) ? path : null;
        }

        String key() {
            return String.join(
                    "\u0000", machine.name(), project, repository, push.name(), push.commit());
        }
    }

    /**
     * A machine that did not answer, or that the plugin does not reach.
     *
     * @param machine What the person calls it.
     * @param state What is the matter with it.
     * @param why A clause that follows its name: what failed, in the words of whatever failed, or
     *     why it is not reached.
     */
    public record Silent(String machine, State state, String why) {

        /** What is the matter with a machine that did not answer. */
        public enum State {
            /** Its last read failed. */
            NO_ANSWER,
            /** A read of it takes long. */
            WAITED_ON,
            /** It failed several times in a row and is not asked until a time. */
            PAUSED,
            /** The list names it in a way the plugin does not reach. */
            UNREACHED
        }

        /**
         * Says that a read of a machine takes long.
         *
         * @param machine What the person calls it.
         * @return It.
         */
        public static Silent waitedOn(String machine) {
            return new Silent(machine, State.WAITED_ON, "is waited on");
        }

        /**
         * Says until when a machine is not asked.
         *
         * @param machine What the person calls it.
         * @param paused The refusal to ask it.
         * @return It.
         */
        public static Silent paused(String machine, PausedException paused) {
            return new Silent(machine, State.PAUSED, paused.clause());
        }

        /**
         * Returns the line that says it below a list.
         *
         * @return The machine and what is the matter, marked as a warning unless it is only waited
         *     on.
         */
        public String line() {
            return (state == State.WAITED_ON ? "" : "⚠ ") + machine + " " + why;
        }
    }
}

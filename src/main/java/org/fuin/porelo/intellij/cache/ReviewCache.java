package org.fuin.porelo.intellij.cache;

import static org.fuin.porelo.intellij.cache.GitProcess.failed;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Pattern;
import org.fuin.porelo.intellij.cache.GitProcess.Result;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * Bare repositories of the plugin's own, one per gate, under its cache directory.
 *
 * <p>A review fetches the waiting push and the gate mirror's default branch there, and reads both
 * as git objects: with no working tree there is nothing an IDE could open as a project, import,
 * build or run, and no repository of the person's is written to. git runs without a prompt, with
 * the person's own configuration and ssh, except that a host reached through its ssh configuration
 * is reached through that alone.
 */
public final class ReviewCache {

    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}");

    /**
     * A push's name is one path segment of a ref; the gate names it, and a name is still checked
     * before git sees it.
     */
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    /** Where a gate keeps what waits: a task's push, or the work a removed task left. */
    private static final Pattern REF =
            Pattern.compile("refs/porelo/(?:incoming|rescued)/" + NAME.pattern());

    private static final String HEADS = "refs/heads/";

    /** Where a gate keeps what a task started on when no plain branch holds it, by its task. */
    private static final String KEPT_BASES = "refs/porelo/base/";

    /** Where a push fetched into a repository of the person's is kept, one ref each. */
    private static final String PERSONS = "refs/remotes/porelo/";

    /** A path on this computer or a share: it begins with a slash or a drive letter. */
    private static final Pattern PATH =
            Pattern.compile("(?:[/\\\\]|[A-Za-z]:[/\\\\]).*", Pattern.DOTALL);

    private static final Duration TIMEOUT = Duration.ofSeconds(120);

    /**
     * Two reviews of one gate at once, from two clicks or two projects, take turns in its cache.
     */
    private static final ConcurrentMap<Path, Object> TURNS = new ConcurrentHashMap<>();

    private final Path root;

    private final Map<String, String> environment;

    private final GitProcess git;

    /** What ssh runs as when the person named no ssh of their own: never asking at a terminal. */
    private final String sshWithoutPrompt;

    /**
     * Keeps the repositories under a directory, fetching over {@code ssh} as the path finds it.
     *
     * @param root The cache directory, such as {@code ~/.cache/porelo-intellij}.
     * @param environment Variables git runs with beyond the IDE's own, such as {@code
     *     GIT_CONFIG_GLOBAL} in a test.
     */
    public ReviewCache(Path root, Map<String, String> environment) {
        this(root, environment, "ssh");
    }

    /**
     * Keeps the repositories under a directory, fetching over the given ssh.
     *
     * @param root The cache directory, such as {@code ~/.cache/porelo-intellij}.
     * @param environment Variables git runs with beyond the IDE's own, such as {@code
     *     GIT_CONFIG_GLOBAL} in a test.
     * @param ssh The ssh git runs when the person named none of their own: on Windows its own
     *     {@code ssh.exe}, since Git for Windows' ssh knows neither its agent nor the person's
     *     hosts.
     */
    public ReviewCache(Path root, Map<String, String> environment, String ssh) {
        this(root, environment, ssh, LimitFactors.DEFAULT);
    }

    /**
     * Keeps the repositories under a directory, fetching over the given ssh, each git command
     * bounded by the {@code services} factor.
     *
     * @param root The cache directory, such as {@code ~/.cache/porelo-intellij}.
     * @param environment Variables git runs with beyond the IDE's own.
     * @param ssh The ssh git runs when the person named none of their own.
     * @param factors The factors read from the machine the repositories come from.
     */
    public ReviewCache(
            Path root, Map<String, String> environment, String ssh, LimitFactors factors) {
        this(root, environment, ssh, factors.services(TIMEOUT));
    }

    ReviewCache(Path root, Map<String, String> environment, Duration timeout) {
        this(root, environment, "ssh", timeout);
    }

    private ReviewCache(Path root, Map<String, String> environment, String ssh, Duration timeout) {
        this.root = root;
        this.environment = Map.copyOf(environment);
        this.git = new GitProcess(timeout);
        // git hands the command to a shell, which reads a path with a space or Windows'
        // backslashes as something else.
        this.sshWithoutPrompt =
                "'" + ssh.replace('\\', '/').replace("'", "'\\''") + "' -o BatchMode=yes";
    }

    /**
     * Returns the bare repository of one gate.
     *
     * @param machine The machine's name.
     * @param project The project's name.
     * @param repository The repository's name.
     * @return {@code <root>/<machine>/<project>/<repository>.git}, each part with every character
     *     but letters, digits, {@code _} and {@code -} made {@code -}.
     */
    public Path repository(String machine, String project, String repository) {
        return root.resolve(slug(machine))
                .resolve(slug(project))
                .resolve(slug(repository) + ".git");
    }

    /**
     * Fetches a waiting push and the commit the gate read it against, and says what it changes. The
     * mirror's refs only bring that commit: it is asked for by a ref, since ssh refuses a commit's
     * id, and it is what the push is compared with, whatever the ref holds by now.
     *
     * @param repository The gate's bare repository in this cache.
     * @param url Where the gate's mirror is: its path on this computer, {@code ssh://<host><path>},
     *     or {@code //wsl.localhost/<distribution><path>} on Windows.
     * @param sshConfig The ssh configuration that reaches the host of an {@code ssh://} address,
     *     given to ssh with {@code -F} over any ssh the person named; {@code null} for the person's
     *     own ssh.
     * @param name The push's name.
     * @param ref The ref it waits under in the mirror, as {@link #fetchInto} takes it too.
     * @param commit The commit that was shown, which is what the changes are of.
     * @param base What the gate read the push against.
     * @return What the commit changes against where it and the base last met.
     * @throws CacheException If git fails, the push no longer holds the commit that was shown, or
     *     the mirror no longer leads to the base.
     */
    public Changes fetch(
            Path repository,
            String url,
            @Nullable Path sshConfig,
            String name,
            String ref,
            String commit,
            Base base) {
        checked(name, ref, commit);
        checked(base);
        absolute(sshConfig);
        synchronized (
                TURNS.computeIfAbsent(
                        repository.toAbsolutePath().normalize(), key -> new Object())) {
            return fetched(repository, url, sshConfig, name, ref, commit, base);
        }
    }

    private Changes fetched(
            Path repository,
            String url,
            @Nullable Path sshConfig,
            String name,
            String ref,
            String commit,
            Base base) {
        if (!Files.isDirectory(repository)) {
            try {
                Files.createDirectories(repository.getParent());
            } catch (IOException ex) {
                throw new CacheException(
                        "Cannot create " + repository.getParent() + ": " + ex.getMessage(), ex);
            }
            text(null, "init", "--quiet", "--bare", repository.toString());
        }
        final String kept = KEPT_BASES + ref.substring(ref.lastIndexOf('/') + 1);
        final List<String> leading = new ArrayList<>();
        if (!base.commit().isEmpty()) {
            leading.add(kept);
            if (base.branch() != null) {
                leading.add(HEADS + base.branch());
            }
            leading.retainAll(refs(repository, url, sshConfig, List.copyOf(leading)));
        }
        final boolean keeps = leading.remove(kept);
        final List<String> wanted = new ArrayList<>(List.of("+" + ref + ":" + ref));
        wanted.addAll(leading);
        fetch(repository, url, sshConfig, wanted);
        final String fetched = text(repository, "rev-parse", "--verify", ref + "^{commit}").strip();
        if (!fetched.equals(commit)) {
            throw new CacheException(
                    name
                            + " now holds "
                            + fetched
                            + ", not "
                            + commit
                            + ", which was shown; read what waits again");
        }
        if (base.commit().isEmpty()) {
            return new Changes(
                    null,
                    Changes.EMPTY_TREE,
                    commit,
                    changes(repository, Changes.EMPTY_TREE, commit));
        }
        if (!holds(repository, base.commit()) && keeps) {
            fetch(repository, url, sshConfig, List.of(kept));
        }
        if (!holds(repository, base.commit())) {
            throw new CacheException(
                    name
                            + " is compared with "
                            + base.commit()
                            + ", which cannot be fetched: the gate's mirror has no ref of "
                            + (base.branch() == null
                                    ? ""
                                    : "the branch " + base.branch() + " or of ")
                            + "its task that leads to it");
        }
        // merge-base ends with 1 when the two never met, and anything else is a failure, not that.
        final Result met = run(repository, null, "merge-base", base.commit(), commit);
        final String from;
        if (met.exit() == 0) {
            from = met.text().strip();
        } else if (met.exit() == 1) {
            from = base.commit();
        } else {
            throw failed(new String[] {"merge-base", base.commit(), commit}, met);
        }
        return new Changes(base.branch(), from, commit, changes(repository, from, commit));
    }

    private void fetch(Path repository, String url, @Nullable Path sshConfig, List<String> wanted) {
        final List<String> arguments =
                new ArrayList<>(List.of("fetch", "--quiet", "--no-tags", "--", url));
        arguments.addAll(wanted);
        reach(
                List.of("--git-dir", repository.toString()),
                sshConfig,
                arguments.toArray(String[]::new));
    }

    private boolean holds(Path repository, String commit) {
        return run(repository, null, "rev-parse", "--quiet", "--verify", commit + "^{commit}")
                        .exit()
                == 0;
    }

    /**
     * Fetches a waiting push into a repository of the person's as {@code
     * refs/remotes/porelo/<name>}, and nothing else: no tag, no branch, no change to {@code HEAD},
     * the index or the working tree.
     *
     * @param root The git root of the person's repository.
     * @param url Where the gate's mirror is, as {@link #fetch} takes it.
     * @param sshConfig The ssh configuration that reaches its host, as {@link #fetch} takes it.
     * @param name The push's name.
     * @param waiting The ref it waits under in the mirror, as {@link #fetch} takes it.
     * @param commit The commit that was shown.
     * @throws CacheException If git fails, or the push no longer holds the commit that was shown;
     *     then the ref is not left behind.
     */
    public void fetchInto(
            Path root,
            String url,
            @Nullable Path sshConfig,
            String name,
            String waiting,
            String commit) {
        checked(name, waiting, commit);
        absolute(sshConfig);
        final String ref = PERSONS + name;
        final String fetched;
        try {
            reach(
                    List.of("-C", root.toString()),
                    sshConfig,
                    "fetch",
                    "--quiet",
                    "--no-tags",
                    "--",
                    url,
                    "+" + waiting + ":" + ref);
            fetched = textIn(root, "rev-parse", "--verify", ref + "^{commit}").strip();
            // A cancel that came after git's last wait still ends the fetch, and takes its ref.
            if (Thread.currentThread().isInterrupted()) {
                throw new CacheException("Interrupted while fetching " + name);
            }
        } catch (CacheException ex) {
            if (Thread.currentThread().isInterrupted()) {
                try {
                    forgetCancelled(root, ref);
                } catch (CacheException lost) {
                    ex.addSuppressed(lost);
                }
            }
            throw ex;
        }
        if (!fetched.equals(commit)) {
            textIn(root, "update-ref", "-d", ref);
            throw new CacheException(
                    name
                            + " now holds "
                            + fetched
                            + ", not "
                            + commit
                            + ", which was shown; read what waits again");
        }
    }

    /**
     * Deletes the ref of a fetch the person cancelled, which git may have written, or an earlier
     * fetch left, before the cancel reached it. The interrupt is set aside while git deletes it,
     * since git ends at once on an interrupted thread, and set again after.
     */
    private void forgetCancelled(Path root, String ref) {
        final boolean interrupted = Thread.interrupted();
        try {
            runIn(root, "update-ref", "-d", ref);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Deletes a decided push's ref from a repository of the person's, where {@link #fetchInto}
     * wrote it; a ref that is not there is no failure.
     *
     * @param root The git root of the person's repository.
     * @param name The push's name.
     * @throws CacheException If git cannot delete it.
     */
    public void forget(Path root, String name) {
        if (!NAME.matcher(name).matches()) {
            throw new CacheException("The push's name '" + name + "' is not a name the gate gives");
        }
        final String ref = PERSONS + name;
        if (runIn(root, "rev-parse", "--quiet", "--verify", ref).exit() == 0) {
            textIn(root, "update-ref", "-d", ref);
        }
    }

    /**
     * Fetches one remote of a repository of the person's, as they would themselves.
     *
     * @param root The git root of the person's repository.
     * @param remote The remote's name, as its configuration says it.
     * @throws CacheException If git fails, in git's own words.
     */
    public void fetchRemote(Path root, String remote) {
        if (remote.startsWith("-") || remote.isBlank()) {
            throw new CacheException("'" + remote + "' is not a remote's name");
        }
        textIn(root, "fetch", "--quiet", "--", remote);
    }

    /**
     * Returns the directory that holds a repository's branches, which a linked worktree shares with
     * the repository it belongs to.
     *
     * @param root The git root of the person's repository.
     * @return Its path.
     * @throws CacheException If git fails.
     */
    public Path gitDirectory(Path root) {
        return Path.of(
                textIn(root, "rev-parse", "--path-format=absolute", "--git-common-dir").strip());
    }

    /**
     * Returns what {@code git config} says of a repository's remotes' addresses: one {@code
     * remote.<name>.url <address>} a line, in git's order.
     *
     * @param root The git root of the person's repository.
     * @return The lines, or {@code ""} when it has no remote.
     * @throws CacheException If git cannot read the repository.
     */
    public String remoteUrls(Path root) {
        final String[] arguments = {"config", "--get-regexp", "^remote\\..*\\.url$"};
        final Result result = runIn(root, arguments);
        // config ends with 1 when nothing matches, which is a repository with no remote.
        if (result.exit() == 1 && result.error().isBlank()) {
            return "";
        }
        if (result.exit() != 0) {
            throw failed(arguments, result);
        }
        return result.text();
    }

    private static void checked(String name, String ref, String commit) {
        if (!NAME.matcher(name).matches()) {
            throw new CacheException("The push's name '" + name + "' is not a name the gate gives");
        }
        if (!REF.matcher(ref).matches()) {
            throw new CacheException("'" + ref + "' is not a ref a push waits under");
        }
        if (!COMMIT.matcher(commit).matches()) {
            throw new CacheException("'" + commit + "' is not a full commit id");
        }
    }

    private void checked(Base base) {
        if (!base.commit().isEmpty() && !COMMIT.matcher(base.commit()).matches()) {
            throw new CacheException("'" + base.commit() + "' is not a full commit id");
        }
        // git itself says what a branch may be called: no colon, pattern or space of a refspec.
        if (base.branch() != null
                && run((Path) null, null, "check-ref-format", HEADS + base.branch()).exit() != 0) {
            throw new CacheException("'" + base.branch() + "' is not a branch's name");
        }
    }

    /**
     * Returns a file as it is in a commit.
     *
     * @param repository The gate's bare repository in this cache.
     * @param commit The commit.
     * @param path The file's path.
     * @return Its bytes, or {@code null} when the commit has no such file.
     * @throws CacheException If git cannot read the repository or the commit.
     */
    public byte @Nullable [] file(Path repository, String commit, String path) {
        return files(repository, commit, List.of(path)).get(path);
    }

    /**
     * Returns files as they are in a commit, all read by one git.
     *
     * @param repository The gate's bare repository in this cache.
     * @param commit The commit.
     * @param paths The files' paths.
     * @return Each path's bytes, or {@code null} for a path the commit has no file at.
     * @throws CacheException If git cannot read the repository or the commit.
     */
    public Map<String, byte @Nullable []> files(
            Path repository, String commit, List<String> paths) {
        if (!COMMIT.matcher(commit).matches()) {
            throw new CacheException("'" + commit + "' is not a full commit id");
        }
        // A missing repository or commit would make every file read as absent.
        text(repository, "rev-parse", "--quiet", "--verify", commit + "^{tree}");
        final StringBuilder asked = new StringBuilder();
        for (final String path : paths) {
            if (path.indexOf('\n') >= 0) {
                throw new CacheException("A path holds a line break: " + path);
            }
            asked.append(commit).append(':').append(path).append('\n');
        }
        final Result result =
                run(
                        repository,
                        asked.toString().getBytes(StandardCharsets.UTF_8),
                        "cat-file",
                        "--batch");
        if (result.exit() != 0) {
            throw failed(new String[] {"cat-file", "--batch"}, result);
        }
        final Map<String, byte @Nullable []> files = new HashMap<>();
        final byte[] out = result.bytes();
        int at = 0;
        for (final String path : paths) {
            final int end = indexOf(out, (byte) '\n', at);
            if (end < 0) {
                throw new CacheException("git cat-file ended before " + path);
            }
            final String header = new String(out, at, end - at, StandardCharsets.UTF_8);
            at = end + 1;
            if (header.endsWith(" missing")) {
                files.put(path, null);
                continue;
            }
            final String[] words = header.split(" ");
            if (words.length != 3) {
                throw new CacheException("git cat-file answered '" + header + "' for " + path);
            }
            final int size = Integer.parseInt(words[2]);
            if (at + size > out.length) {
                throw new CacheException("git cat-file ended within " + path);
            }
            files.put(
                    path,
                    words[1].equals("blob")
                            ? java.util.Arrays.copyOfRange(out, at, at + size)
                            : null);
            at += size + 1;
        }
        return files;
    }

    /** Which of the refs named the mirror has. */
    private Set<String> refs(
            Path repository, String url, @Nullable Path sshConfig, List<String> named) {
        final List<String> arguments = new ArrayList<>(List.of("ls-remote", "--", url));
        arguments.addAll(named);
        final Set<String> there = new HashSet<>();
        for (final String line :
                reach(
                                List.of("--git-dir", repository.toString()),
                                sshConfig,
                                arguments.toArray(String[]::new))
                        .split("\n")) {
            // "<id> TAB <ref>"; git also lists a longer ref that ends in one asked for.
            final String ref = line.substring(line.indexOf('\t') + 1);
            if (named.contains(ref)) {
                there.add(ref);
            }
        }
        return there;
    }

    private List<Changes.Change> changes(Path repository, String from, String commit) {
        final List<Changes.Change> files = new ArrayList<>();
        // Each file as ":<base mode> <pushed mode> <base blob> <pushed blob> <status>" and its
        // path, so a comment is placed only on a side that holds a regular file.
        final String[] fields =
                text(repository, "diff", "--no-renames", "--raw", "-z", from, commit).split("\0");
        for (int at = 0; at + 1 < fields.length; at += 2) {
            final String[] raw = fields[at].split(" ");
            if (raw.length != 5 || !raw[0].startsWith(":")) {
                throw new CacheException("git diff answered '" + fields[at] + "'");
            }
            files.add(new Changes.Change(raw[4], fields[at + 1], raw[0].substring(1), raw[1]));
        }
        return files;
    }

    private String text(@Nullable Path repository, String... arguments) {
        final Result result = run(repository, null, arguments);
        if (result.exit() != 0) {
            throw failed(arguments, result);
        }
        return result.text();
    }

    private String textIn(Path root, String... arguments) {
        final Result result = runIn(root, arguments);
        if (result.exit() != 0) {
            throw failed(arguments, result);
        }
        return result.text();
    }

    /**
     * Runs git that reaches a mirror, through the host's own ssh configuration when it has one.
     *
     * @param arguments A command, its options, {@code --}, the mirror's address and what follows
     *     it.
     */
    private String reach(List<String> place, @Nullable Path sshConfig, String... arguments) {
        final int end = List.of(arguments).indexOf("--");
        if (end < 0 || end + 1 >= arguments.length) {
            throw new CacheException("git " + String.join(" ", arguments) + " names no address");
        }
        final List<String> command = new ArrayList<>(List.of(arguments).subList(0, end));
        command.addAll(trusting(arguments[end + 1]));
        command.addAll(List.of(arguments).subList(end, arguments.length));
        try {
            final Result result = run(place, null, sshConfig, command.toArray(String[]::new));
            if (result.exit() != 0) {
                throw failed(arguments, result);
            }
            return result.text();
        } catch (CacheException ex) {
            // A cancelled git got nothing either, but says nothing of the mirror.
            if (Thread.currentThread().isInterrupted()) {
                throw ex;
            }
            throw new UnfetchedException(ex);
        }
    }

    /**
     * Says how git reads a mirror on a path while trusting that one repository, which belongs to
     * somebody else when it is a WSL distribution's: its Linux account is a stranger to Windows'
     * git, which then refuses it as of dubious ownership. The trust is given on the command line of
     * the {@code upload-pack} that opens the mirror, because a local fetch or {@code ls-remote}
     * starts it with the configuration of its own environment and command line removed.
     *
     * @param url The mirror's address.
     * @return For a path on this computer or a Windows share ({@code /}, {@code //} or a drive
     *     letter), {@code --upload-pack} and the command that trusts that path alone, in each form
     *     git may compare it in; nothing for anything else, an {@code ssh://} address among them,
     *     whose far side opens the mirror as its owner.
     * @throws CacheException If the path holds a {@code '}, which the shell that starts {@code
     *     upload-pack} would read as the end of a word, a line break, or ends in {@code *}, which
     *     git reads as every repository below.
     */
    static List<String> trusting(String url) {
        if (url.contains("://") || !PATH.matcher(url).matches()) {
            return List.of();
        }
        if (url.contains("'") || url.contains("\n") || url.contains("\r") || url.endsWith("*")) {
            throw new CacheException("The mirror's path cannot be trusted alone: " + url);
        }
        final String slashed = url.replace('\\', '/');
        final Set<String> forms = new LinkedHashSet<>(List.of(url, slashed));
        if (slashed.startsWith("/")) {
            // Git for Windows may read a configured path that begins with / against its own
            // installation, and writes it after %(prefix)/ when it asks for an exception.
            forms.add("%(prefix)/" + slashed);
        }
        final StringBuilder uploadPack = new StringBuilder("git");
        for (final String form : forms) {
            uploadPack.append(" -c 'safe.directory=").append(form).append('\'');
        }
        return List.of("--upload-pack", uploadPack.append(" upload-pack").toString());
    }

    private Result runIn(Path root, String... arguments) {
        return run(List.of("-C", root.toString()), null, arguments);
    }

    private Result run(@Nullable Path repository, byte @Nullable [] input, String... arguments) {
        return run(
                repository == null ? List.of() : List.of("--git-dir", repository.toString()),
                input,
                arguments);
    }

    private Result run(List<String> place, byte @Nullable [] input, String... arguments) {
        return run(place, input, null, arguments);
    }

    private Result run(
            List<String> place,
            byte @Nullable [] input,
            @Nullable Path sshConfig,
            String... arguments) {
        final List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(place);
        command.addAll(List.of(arguments));
        final ProcessBuilder builder = new ProcessBuilder(command);
        // No prompt can be answered from here: a fetch that would ask fails and says so.
        builder.environment().put("GIT_TERMINAL_PROMPT", "0");
        builder.environment().putAll(environment);
        if (sshConfig != null) {
            // GIT_SSH_COMMAND outranks GIT_SSH and core.sshCommand, so no ssh of the person's,
            // and none of their hosts or known keys, can take the host's place.
            builder.environment().remove("GIT_SSH");
            builder.environment()
                    .put("GIT_SSH_COMMAND", sshWithoutPrompt + " -F " + quoted(sshConfig));
            // The person's variant, such as Plink's, would make git give OpenSSH options it reads
            // as others.
            builder.environment().put("GIT_SSH_VARIANT", "ssh");
        }
        // A remote fetched by its name may be reached over ssh too, which its name does not say.
        if ((List.of(arguments).contains("fetch")
                        || List.of(arguments).stream()
                                .anyMatch(argument -> argument.startsWith("ssh://")))
                && !builder.environment().containsKey("GIT_SSH_COMMAND")
                && !builder.environment().containsKey("GIT_SSH")
                && run(place, null, "config", "--get", "core.sshCommand").exit() != 0) {
            // A host key to accept or a passphrase to type would wait at the IDE's terminal for
            // good; the person's own ssh, if they named one, is theirs to set up.
            builder.environment().put("GIT_SSH_COMMAND", sshWithoutPrompt);
        }
        return git.run(builder, input, arguments);
    }

    // git runs ssh in the person's repository for fetchInto, where a relative path would name a
    // file of theirs.
    private static void absolute(@Nullable Path sshConfig) {
        if (sshConfig != null && !sshConfig.isAbsolute()) {
            throw new CacheException(
                    "The ssh configuration '" + sshConfig + "' is no absolute path");
        }
    }

    private static String quoted(Path path) {
        // git hands the command to a shell, as it does the ssh above.
        return "'" + path.toString().replace('\\', '/').replace("'", "'\\''") + "'";
    }

    private static int indexOf(byte[] bytes, byte wanted, int from) {
        for (int at = from; at < bytes.length; at++) {
            if (bytes[at] == wanted) {
                return at;
            }
        }
        return -1;
    }

    private static String slug(String name) {
        return name.replaceAll("[^A-Za-z0-9_-]", "-");
    }
}

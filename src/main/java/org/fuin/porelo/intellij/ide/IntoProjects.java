package org.fuin.porelo.intellij.ide;

import com.intellij.ide.impl.ProjectUtil;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.vcs.AbstractVcs;
import com.intellij.openapi.vcs.ProjectLevelVcsManager;
import com.intellij.openapi.vcs.VcsRoot;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.vcs.log.impl.HashImpl;
import com.intellij.vcs.log.impl.VcsProjectLog;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.gate.WorkTarget;
import org.fuin.porelo.intellij.usecase.IntoRepository;
import org.jspecify.annotations.Nullable;

/**
 * A waiting push offered in the open projects that hold its repository: fetched there as {@code
 * refs/remotes/porelo/<push>} when the person chooses it, and that ref deleted and the project's
 * remote fetched once the push is decided.
 *
 * <p>The one thing the plugin writes into a repository of the person's is that ref; never a branch,
 * the index or the working tree.
 */
final class IntoProjects {

    private static final Logger LOG = Logger.getInstance(IntoProjects.class);

    /** What IntelliJ's git plugin calls itself, so roots are found without depending on it. */
    private static final String GIT = "Git";

    private IntoProjects() {}

    /**
     * An open project's git root that holds a push's repository.
     *
     * @param project The project.
     * @param match The root, and the remote that names the forge there.
     */
    record Target(Project project, OpenProjects.Match match) {

        /**
         * Returns what the offer says.
         *
         * @return {@code Open in <project>}.
         */
        String label() {
            return "Open in " + project.getName();
        }
    }

    /**
     * Returns the open projects that hold the push's repository. Runs git in every git root of
     * every open project, so never on the UI thread.
     *
     * @param entry The push.
     * @return One target for each root that holds it; none for work that goes into a checkout on
     *     another machine, to its sources, or where the daemon names no target.
     */
    static List<Target> holding(Waiting.Entry entry) {
        final List<Target> targets = new ArrayList<>();
        final @Nullable WorkTarget goes = entry.push().target();
        final @Nullable String checkout = entry.checkout(path -> Files.isDirectory(Path.of(path)));
        // Only a forge is looked for among the remotes: a checkout's path on another machine could
        // be a clone's address here.
        final String forge =
                goes != null && goes.kind() == WorkTarget.Kind.FORGE ? goes.address() : "";
        if (checkout == null && forge.isBlank()) {
            return targets;
        }
        for (final Project project : ProjectManager.getInstance().getOpenProjects()) {
            if (project.isDisposed()) {
                continue;
            }
            final List<OpenProjects.Root> roots = new ArrayList<>();
            for (final VcsRoot root :
                    ProjectLevelVcsManager.getInstance(project).getAllVcsRoots()) {
                final AbstractVcs vcs = root.getVcs();
                if (vcs == null || !GIT.equals(vcs.getName())) {
                    continue;
                }
                try {
                    final Path path = root.getPath().toNioPath();
                    roots.add(
                            new OpenProjects.Root(
                                    project.getName(), path, PoreloWatch.get().remotes(path)));
                } catch (RuntimeException ex) {
                    // A root git cannot read, or one not on this computer's disk, offers nothing.
                    LOG.info("Cannot read the remotes of " + root.getPath(), ex);
                }
            }
            (checkout != null
                            ? OpenProjects.checkout(Path.of(checkout), roots)
                            : OpenProjects.holding(forge, roots))
                    .forEach(match -> targets.add(new Target(project, match)));
        }
        return targets;
    }

    /**
     * Brings the project's window forward and fetches the push there in the background, then says
     * where it is, with a way to show it in the Git log.
     *
     * @param target Where.
     * @param entry The push.
     */
    static void open(Target target, Waiting.Entry entry) {
        final Project project = target.project();
        ProjectUtil.focusProjectWindow(project, true);
        final String ref = "porelo/" + entry.push().name();
        ProgressManager.getInstance()
                .run(
                        new Task.Backgroundable(
                                project, "Fetching " + entry.push().name() + " as " + ref, true) {
                            @Override
                            public void run(ProgressIndicator indicator) {
                                final Path root = target.match().root();
                                try {
                                    // Cancel interrupts the fetch, which ends its git and ssh and
                                    // leaves no ref of the push.
                                    Cancellable.run(
                                            indicator,
                                            () -> {
                                                PoreloWatch.get()
                                                        .calls()
                                                        .fetch(
                                                                entry.machine(),
                                                                "Fetching "
                                                                        + entry.push().name()
                                                                        + " from "
                                                                        + entry.machine().name(),
                                                                () -> {
                                                                    repository().fetch(entry, root);
                                                                    return root;
                                                                });
                                                return root;
                                            });
                                } catch (ProcessCanceledException ex) {
                                    throw ex;
                                } catch (RuntimeException ex) {
                                    tell(
                                            project,
                                            Notices.cannotFetch(
                                                    entry.push().name(),
                                                    project.getName(),
                                                    Failures.LOG.failed(
                                                            "Fetching "
                                                                    + entry.push().name()
                                                                    + " of "
                                                                    + entry.machine().name()
                                                                    + " into "
                                                                    + project.getName(),
                                                            ex)),
                                            NotificationType.WARNING,
                                            null);
                                    return;
                                }
                                // git wrote the ref behind the IDE's back; the log reads it once
                                // the IDE has seen it.
                                final VirtualFile file =
                                        LocalFileSystem.getInstance()
                                                .refreshAndFindFileByNioFile(root);
                                tell(
                                        project,
                                        Notices.escaped(entry.push().name())
                                                + " is in "
                                                + Notices.escaped(project.getName())
                                                + " as "
                                                + Notices.escaped("refs/remotes/" + ref)
                                                + "; nothing checked out changed",
                                        NotificationType.INFORMATION,
                                        file == null
                                                ? null
                                                : NotificationAction.createSimpleExpiring(
                                                        "Show in Git Log",
                                                        () ->
                                                                VcsProjectLog.getInstance(project)
                                                                        .showRevisionInMainLog(
                                                                                file,
                                                                                HashImpl.build(
                                                                                        entry.push()
                                                                                                .commit()))));
                            }
                        });
    }

    /**
     * Once a push is decided, deletes its ref where it was fetched and, after an approval, fetches
     * the remote that names the forge in each open project, so the forwarded commit is there
     * without a fetch of the person's; a checkout it went into is only read again. Runs git, so
     * never on the UI thread; a failure is a warning in git's words, and the decision stands.
     *
     * @param project The window that decided, where warnings are said.
     * @param entry The push.
     * @param approved Whether it was approved.
     */
    static void decided(Project project, Waiting.Entry entry, boolean approved) {
        final List<Target> targets = holding(entry);
        final List<IntoRepository.Root> roots = new ArrayList<>();
        for (final Target target : targets) {
            roots.add(new IntoRepository.Root(target.match().root(), target.match().remote()));
        }
        final List<IntoRepository.Failed> failed = repository().decided(entry, roots, approved);
        for (int at = 0; at < targets.size(); at++) {
            final Target target = targets.get(at);
            final Path root = target.match().root();
            for (final IntoRepository.Failed one : failed) {
                // The root given, not an equal one: two projects may hold the same root.
                if (one.root() == roots.get(at)) {
                    tell(
                            project,
                            "Cannot update "
                                    + Notices.escaped(target.project().getName())
                                    + " after the decision: "
                                    + Notices.escaped(one.words()),
                            NotificationType.WARNING,
                            null);
                }
            }
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root);
            try {
                seen(PoreloWatch.get().gitDirectory(root));
            } catch (RuntimeException ex) {
                LOG.info("Cannot read the branches of " + root + " again", ex);
            }
        }
    }

    /**
     * Reads a repository's git directory again, so the IDE's git view shows a branch that came into
     * it from outside: the IDE learns of one by its file, and reading the root again reads nothing
     * below it.
     *
     * @param directory The git directory.
     */
    static void seen(Path directory) {
        final VirtualFile file =
                LocalFileSystem.getInstance().refreshAndFindFileByNioFile(directory);
        if (file != null) {
            VfsUtil.markDirtyAndRefresh(false, true, false, file);
        }
    }

    private static IntoRepository repository() {
        return new IntoRepository(PoreloWatch.get().caches(), Failures.LOG);
    }

    private static void tell(
            Project project,
            String text,
            NotificationType type,
            @Nullable NotificationAction action) {
        final var notification =
                NotificationGroupManager.getInstance()
                        .getNotificationGroup(PoreloWatch.NOTIFICATIONS)
                        .createNotification(text, type);
        if (action != null) {
            notification.addAction(action);
        }
        notification.notify(project);
    }
}

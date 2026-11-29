package org.fuin.porelo.intellij.ide;

import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import java.util.List;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.usecase.ReadReview;

/**
 * Opens a waiting push as an editor tab: the tree of the files it changes on the left, IntelliJ's
 * diff of the one selected on the right, against where it and its branch last met, with Approve and
 * Reject above.
 *
 * <p>The files are read from the plugin's own bare cache; nothing is checked out and nothing of the
 * person's is written to.
 */
final class ReviewTab {

    private ReviewTab() {}

    /**
     * Reads the push in the background and opens it in the project's editor.
     *
     * @param project The window to open it in.
     * @param entry The push.
     */
    static void open(Project project, Waiting.Entry entry) {
        // A review already open is shown again, and one being read is not read twice, as a
        // double-click would.
        final String key = key(entry);
        for (final var open : FileEditorManager.getInstance(project).getOpenFiles()) {
            if (open instanceof ReviewFile review && key(review.entry()).equals(key)) {
                FileEditorManager.getInstance(project).openFile(open, true);
                return;
            }
        }
        if (!READING.add(key)) {
            return;
        }
        ProgressManager.getInstance()
                .run(
                        new Task.Backgroundable(project, "Reading " + entry.push().name(), true) {
                            @Override
                            public void run(ProgressIndicator indicator) {
                                final Shown read;
                                try {
                                    read = readCancellable(entry, indicator);
                                } catch (ProcessCanceledException ex) {
                                    READING.remove(key);
                                    throw ex;
                                } catch (RuntimeException ex) {
                                    READING.remove(key);
                                    NotificationGroupManager.getInstance()
                                            .getNotificationGroup(PoreloWatch.NOTIFICATIONS)
                                            .createNotification(
                                                    "Cannot read "
                                                            + entry.push().name()
                                                            + ": "
                                                            + ex.getMessage(),
                                                    NotificationType.ERROR)
                                            .notify(project);
                                    return;
                                }
                                READING.remove(key);
                                ApplicationManager.getApplication()
                                        .invokeLater(
                                                () ->
                                                        FileEditorManager.getInstance(project)
                                                                .openFile(
                                                                        new ReviewFile(
                                                                                entry,
                                                                                read.read(),
                                                                                read.into()),
                                                                        true),
                                                project.getDisposed());
                            }
                        });
    }

    /**
     * What a review shows, read off the UI thread.
     *
     * @param read What the push's review holds.
     * @param into The open projects that hold the push's repository, where it can be opened.
     */
    record Shown(ReadReview.Read read, List<IntoProjects.Target> into) {

        /**
         * Copies the list.
         *
         * @param read What was read.
         * @param into Where it can be opened.
         */
        Shown {
            into = List.copyOf(into);
        }
    }

    private static final java.util.Set<String> READING =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static String key(Waiting.Entry entry) {
        return String.join(
                "\u0000",
                entry.machine().name(),
                entry.project(),
                entry.repository(),
                entry.push().name(),
                entry.push().commit());
    }

    // The read runs on a thread of its own, so Cancel interrupts it, which ends its git and ssh.
    private static Shown readCancellable(Waiting.Entry entry, ProgressIndicator indicator) {
        final java.util.concurrent.FutureTask<Shown> reading =
                new java.util.concurrent.FutureTask<>(() -> read(entry));
        Thread.ofVirtual().start(reading);
        while (true) {
            try {
                indicator.checkCanceled();
                return reading.get(100, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (ProcessCanceledException ex) {
                reading.cancel(true);
                throw ex;
            } catch (java.util.concurrent.TimeoutException ex) {
                // Still reading; Cancel is looked at again.
            } catch (InterruptedException ex) {
                reading.cancel(true);
                Thread.currentThread().interrupt();
                throw new ProcessCanceledException(ex);
            } catch (java.util.concurrent.ExecutionException ex) {
                if (ex.getCause() instanceof RuntimeException failed) {
                    throw failed;
                }
                throw new IllegalStateException(ex.getCause());
            }
        }
    }

    private static Shown read(Waiting.Entry entry) {
        final PoreloWatch watch = PoreloWatch.get();
        final ReadReview.Read read;
        try {
            read = new ReadReview(watch::gate, watch.caches()).read(entry);
        } catch (ReadReview.MovedWhileRead moved) {
            // What is shown, fetched and approved is one commit, so the moved push is listed anew.
            watch.readNow();
            throw moved;
        }
        return new Shown(read, IntoProjects.holding(entry));
    }
}

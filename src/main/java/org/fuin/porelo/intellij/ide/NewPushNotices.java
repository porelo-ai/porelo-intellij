package org.fuin.porelo.intellij.ide;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import java.util.List;
import org.fuin.porelo.intellij.gate.Waiting;

/** The notices of pushes that came to wait, with their Review and Open in actions. */
final class NewPushNotices {

    private NewPushNotices() {}

    /**
     * Tells how many pushes wait on a machine, the first time it answers.
     *
     * @param machine The machine's name.
     * @param waiting How many wait there.
     */
    static void first(String machine, int waiting) {
        if (waiting > 0) {
            PoreloWatch.notification(
                            waiting == 1
                                    ? "One push waits for review"
                                    : waiting + " pushes wait for review",
                            Notices.escaped("On " + machine))
                    .notify(null);
        }
    }

    /**
     * Tells of each push that is new, with its Review action and an Open in action for each open
     * project that holds its repository. Runs git in those projects, so never on the UI thread.
     *
     * @param fresh The pushes.
     */
    static void tell(List<Waiting.Entry> fresh) {
        for (final Waiting.Entry entry : fresh) {
            // One that cannot be told must not take the others with it.
            try {
                tell(entry);
            } catch (RuntimeException ex) {
                PoreloWatch.LOG.warn("Cannot tell of " + entry.push().name(), ex);
            }
        }
    }

    private static void tell(Waiting.Entry entry) {
        final Notification notification =
                PoreloWatch.notification(Notices.title(entry), Notices.content(entry));
        notification.addAction(
                NotificationAction.create(
                        "Review",
                        (event, shown) -> {
                            // A review opens in a project's window; from the welcome screen the
                            // tool window is a project away.
                            if (event.getProject() != null) {
                                ReviewTab.open(event.getProject(), entry);
                                shown.expire();
                            }
                        }));
        for (final IntoProjects.Target target : IntoProjects.holding(entry)) {
            notification.addAction(
                    NotificationAction.create(
                            target.label(), (event, shown) -> IntoProjects.open(target, entry)));
        }
        notification.notify(null);
    }
}

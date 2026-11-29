package org.fuin.porelo.intellij.ide;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import org.fuin.porelo.intellij.gate.Waiting;

/** The notices of pushes that came to wait, with their Review and Open in actions. */
final class NewPushNotices {

    private NewPushNotices() {}

    /**
     * Tells of what waits: on the first read, how many pushes wait; after that, each push new since
     * what was seen, with its Review action and an Open in action for each open project that holds
     * its repository. Runs git in those projects, so never on the UI thread.
     *
     * @param before What the watch showed before this read.
     * @param now What it shows now.
     * @param seen What has been announced so far.
     */
    static void tell(Snapshot before, Snapshot now, Waiting seen) {
        if (before.at() == null) {
            final int waiting = now.waiting().pushes().size();
            if (waiting > 0) {
                PoreloWatch.notification(
                                waiting == 1
                                        ? "One push waits for review"
                                        : waiting + " pushes wait for review",
                                "")
                        .notify(null);
            }
            return;
        }
        for (final Waiting.Entry entry : now.waiting().newSince(seen)) {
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
                                target.label(),
                                (event, shown) -> IntoProjects.open(target, entry)));
            }
            notification.notify(null);
        }
    }
}

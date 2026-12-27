package org.fuin.porelo.intellij.ide;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.JBUI;
import java.awt.BorderLayout;
import java.awt.Dimension;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import org.fuin.porelo.intellij.ui.UiNames;
import org.jspecify.annotations.Nullable;

/**
 * The questions before a decision on a push: the branch to approve onto, or whether to approve
 * where that is settled, the reason to reject, and whether to approve a push whose threads could
 * not be read. IntelliJ's own message dialogs name neither their field nor their buttons, so an
 * end-to-end test could only find them by their words; these carry fixed names. The question is a
 * plain text area, never read as HTML, as it holds an agent's subject and the daemon's words.
 */
final class Ask extends DialogWrapper {

    /** One of the questions, with the names of its parts. */
    enum Kind {
        /** The branch to approve onto. */
        APPROVE(
                "Approve",
                UiNames.APPROVE_QUESTION,
                UiNames.APPROVE_BRANCH,
                UiNames.APPROVE_OK,
                UiNames.APPROVE_CANCEL),
        /** Whether to approve, where the branch is settled and only said. */
        APPROVE_NO_BRANCH(
                "Approve",
                UiNames.APPROVE_NO_BRANCH_QUESTION,
                null,
                UiNames.APPROVE_NO_BRANCH_OK,
                UiNames.APPROVE_NO_BRANCH_CANCEL),
        /** The reason to reject. */
        REJECT(
                "Reject",
                UiNames.REJECT_QUESTION,
                UiNames.REJECT_REASON,
                UiNames.REJECT_OK,
                UiNames.REJECT_CANCEL),
        /** Whether to approve a push whose threads could not be read. */
        APPROVE_UNREAD(
                "Approve Unread Threads",
                UiNames.APPROVE_UNREAD_QUESTION,
                null,
                UiNames.APPROVE_UNREAD_YES,
                UiNames.APPROVE_UNREAD_NO);

        private final String title;

        private final UiNames question;

        private final @Nullable UiNames field;

        private final UiNames ok;

        private final UiNames cancel;

        Kind(String title, UiNames question, @Nullable UiNames field, UiNames ok, UiNames cancel) {
            this.title = title;
            this.question = question;
            this.field = field;
            this.ok = ok;
            this.cancel = cancel;
        }
    }

    /** The question before approving a push whose threads could not be read. */
    static final String UNREAD =
            "The threads of this push could not be read, so a comment on it may stand unseen."
                    + " Approve it anyway?";

    /** How wide the question is, in unscaled pixels, before it breaks into lines. */
    private static final int WIDTH = 480;

    private final Kind kind;

    private final String question;

    private final @Nullable JBTextField field;

    private Ask(@Nullable Project project, Kind kind, String question, String offered) {
        super(project, true);
        this.kind = kind;
        this.question = question;
        final @Nullable UiNames named = kind.field;
        if (named == null) {
            field = null;
            if (kind == Kind.APPROVE_UNREAD) {
                setOKButtonText("Yes");
                setCancelButtonText("No");
            } else {
                setOKButtonText("Approve");
            }
        } else {
            field = named.on(new JBTextField(offered));
            field.getAccessibleContext()
                    .setAccessibleName(kind == Kind.APPROVE ? "Branch" : "Reason");
            field.selectAll();
        }
        setTitle(kind.title);
        init();
        // The buttons exist once init() made the dialog's south panel.
        name(okButton(), kind.ok);
        name(cancelButton(), kind.cancel);
    }

    /**
     * Returns the button that answers: OK, or Yes.
     *
     * @return It, once init() made it.
     */
    @Nullable JButton okButton() {
        return getButton(getOKAction());
    }

    /**
     * Returns the button that ends the question without deciding: Cancel, or No.
     *
     * @return It, once init() made it.
     */
    @Nullable JButton cancelButton() {
        return getButton(getCancelAction());
    }

    private static void name(@Nullable JButton button, UiNames name) {
        if (button != null) {
            name.on(button);
        }
    }

    /**
     * Makes a question without showing it.
     *
     * @param project The project whose window asks.
     * @param kind Which question.
     * @param question Its words, shown as text.
     * @param offered What the field holds at first; ignored where there is no field.
     * @return The dialog, not shown.
     */
    static Ask of(@Nullable Project project, Kind kind, String question, String offered) {
        return new Ask(project, kind, question, offered);
    }

    /**
     * Asks for the branch to approve onto.
     *
     * @param project The project whose window asks.
     * @param question The question.
     * @param offered The branch offered.
     * @return The branch as typed, or {@code null} when the person cancelled.
     */
    static @Nullable String branch(Project project, String question, String offered) {
        return of(project, Kind.APPROVE, question, offered).answer();
    }

    /**
     * Asks whether to approve where the question already says the branch.
     *
     * @param project The project whose window asks.
     * @param question The question.
     * @return Whether the person approved.
     */
    static boolean approve(Project project, String question) {
        return of(project, Kind.APPROVE_NO_BRANCH, question, "").showAndGet();
    }

    /**
     * Asks for the reason to reject.
     *
     * @param project The project whose window asks.
     * @param question The question.
     * @return The reason as typed, or {@code null} when the person cancelled.
     */
    static @Nullable String reason(Project project, String question) {
        return of(project, Kind.REJECT, question, "").answer();
    }

    /**
     * Asks whether to approve a push whose threads could not be read.
     *
     * @param project The project whose window asks.
     * @return Whether the person said yes.
     */
    static boolean approveUnread(Project project) {
        return of(project, Kind.APPROVE_UNREAD, UNREAD, "").showAndGet();
    }

    private @Nullable String answer() {
        final @Nullable JBTextField typed = field;
        return showAndGet() && typed != null ? typed.getText() : null;
    }

    @Override
    protected JComponent createCenterPanel() {
        final JPanel panel = new JPanel(new BorderLayout(JBUI.scale(12), JBUI.scale(8)));
        if (kind == Kind.APPROVE_UNREAD) {
            final JBLabel icon = new JBLabel(Messages.getWarningIcon());
            icon.setVerticalAlignment(SwingConstants.TOP);
            panel.add(icon, BorderLayout.WEST);
        }
        // A text area, never a label: Swing reads a label's text that starts with <html> as HTML.
        final JBTextArea words = kind.question.on(new JBTextArea(question));
        words.setEditable(false);
        words.setOpaque(false);
        words.setFocusable(false);
        words.setBorder(JBUI.Borders.empty());
        // A subject or the daemon's words may be long: they break between words at a width of
        // their own, as IntelliJ's message dialogs do, and the area is as high as its lines.
        words.setLineWrap(true);
        words.setWrapStyleWord(true);
        final int width = JBUI.scale(WIDTH);
        words.setSize(width, Short.MAX_VALUE);
        words.setPreferredSize(new Dimension(width, words.getPreferredSize().height));
        panel.add(words, BorderLayout.CENTER);
        final @Nullable JBTextField typed = field;
        if (typed != null) {
            panel.add(typed, BorderLayout.SOUTH);
        }
        return panel;
    }

    @Override
    public @Nullable JComponent getPreferredFocusedComponent() {
        return field;
    }
}

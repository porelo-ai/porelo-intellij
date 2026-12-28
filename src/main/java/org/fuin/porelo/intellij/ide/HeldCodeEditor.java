package org.fuin.porelo.intellij.ide;

import com.intellij.diff.DiffContentFactory;
import com.intellij.diff.DiffManager;
import com.intellij.diff.DiffRequestPanel;
import com.intellij.diff.contents.DiffContent;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.UserDataHolderBase;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.JBColor;
import com.intellij.ui.SimpleColoredComponent;
import com.intellij.util.ui.JBFont;
import com.intellij.util.ui.JBUI;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.beans.PropertyChangeListener;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTextPane;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import org.fuin.porelo.intellij.gate.HeldFile;
import org.fuin.porelo.intellij.review.Marks;
import org.fuin.porelo.intellij.ui.UiNames;
import org.jspecify.annotations.Nullable;

/**
 * The code a held comment refers to, as IntelliJ compares two versions of a file: the one before on
 * the left, the one the comment was written for on the right. Where there is no code it says why.
 * The comment itself and its decisions stay in the list's tab.
 */
final class HeldCodeEditor extends UserDataHolderBase implements FileEditor {

    private static final String CODE = "code";

    private static final String WORDS = "words";

    private final Project project;

    private final HeldCodeFile file;

    private final JPanel component = new JPanel(new BorderLayout());

    private final CardLayout cards = new CardLayout();

    private final JPanel body = new JPanel(cards);

    // Plain components alone, never HTML: a path or a reason may come from what a task wrote.
    private final SimpleColoredComponent header =
            UiNames.HELD_CODE_FILE.on(new SimpleColoredComponent());

    private final JTextPane words = UiNames.HELD_CODE_STATE.on(new JTextPane());

    private final DiffRequestPanel diff;

    private final Runnable unfollow;

    HeldCodeEditor(Project project, HeldCodeFile file) {
        this.project = project;
        this.file = file;
        UiNames.HELD_CODE.on(component);
        diff = DiffManager.getInstance().createRequestPanel(project, this, null);
        UiNames.HELD_CODE_DIFF.on(diff.getComponent());
        header.getAccessibleContext().setAccessibleName("File of the held comment");
        header.setIpad(JBUI.emptyInsets());
        header.setMyBorder(null);
        header.setBorder(
                JBUI.Borders.compound(
                        JBUI.Borders.customLineBottom(JBColor.border()),
                        JBUI.Borders.empty(8, 12)));
        words.getAccessibleContext().setAccessibleName("Held comment's code");
        words.setEditable(false);
        words.setOpaque(false);
        final SimpleAttributeSet centered = new SimpleAttributeSet();
        StyleConstants.setAlignment(centered, StyleConstants.ALIGN_CENTER);
        // A text pane draws in its document's look, not in its own font and color.
        StyleConstants.setFontFamily(centered, JBFont.label().getFamily());
        StyleConstants.setFontSize(centered, JBFont.label().getSize());
        StyleConstants.setForeground(centered, JBColor.GRAY);
        words.setParagraphAttributes(centered, true);
        final JPanel said = new JPanel(new GridBagLayout());
        final GridBagConstraints wide = new GridBagConstraints();
        wide.weightx = 1;
        wide.fill = GridBagConstraints.HORIZONTAL;
        wide.insets = JBUI.insets(0, 24);
        said.add(words, wide);
        body.add(diff.getComponent(), CODE);
        body.add(said, WORDS);
        component.add(header, BorderLayout.NORTH);
        component.add(body, BorderLayout.CENTER);
        unfollow = file.code().follow(this::show);
    }

    private void show(HeldCode.Shown shown) {
        header.clear();
        switch (shown) {
            case HeldCode.Shown.Words why -> {
                header.setVisible(why.about() != null);
                if (why.about() != null) {
                    header.append("Held item " + why.about());
                }
                // Taken away, not only hidden, so no code of another comment is left behind it.
                diff.setRequest(null);
                words.setText(why.said());
                cards.show(body, WORDS);
            }
            case HeldCode.Shown.Code code -> {
                final String path = code.of().path();
                header.append(
                        path.substring(path.lastIndexOf('/') + 1)
                                + "   "
                                + path
                                + "   as the task read it");
                header.setVisible(true);
                final HeldFile both = code.file();
                final @Nullable String base = both.base();
                final SimpleDiffRequest request =
                        new SimpleDiffRequest(
                                path,
                                content(both.before(), path),
                                content(both.after(), path),
                                base == null ? "Before" : "Before: " + shortId(base),
                                "Reviewed commit " + shortId(both.commit()));
                request.putUserData(Marks.KEY, file.code().marks());
                diff.setRequest(request);
                cards.show(body, CODE);
            }
        }
    }

    private DiffContent content(HeldFile.@Nullable Content side, String path) {
        return switch (side) {
            case null -> ReviewEditor.content(project, null, path);
            case HeldFile.Content.Whole whole -> ReviewEditor.content(project, whole.bytes(), path);
            // Said in the pane itself: an empty one would read as a new or a removed file.
            case HeldFile.Content.Withheld withheld ->
                    DiffContentFactory.getInstance()
                            .create("Not shown: " + HeldCode.why(withheld) + ".");
        };
    }

    private static String shortId(String commit) {
        return commit.substring(0, Math.min(8, commit.length()));
    }

    @Override
    public JComponent getComponent() {
        return component;
    }

    @Override
    public JComponent getPreferredFocusedComponent() {
        return component;
    }

    @Override
    public String getName() {
        return "Held Comment";
    }

    @Override
    public void setState(FileEditorState state) {
        // Nothing to restore: the code is read again when a comment is chosen.
    }

    @Override
    public boolean isModified() {
        return false;
    }

    @Override
    public boolean isValid() {
        return true;
    }

    @Override
    public void addPropertyChangeListener(PropertyChangeListener listener) {
        // Nothing here changes in a way another component listens for.
    }

    @Override
    public void removePropertyChangeListener(PropertyChangeListener listener) {
        // Nothing was added.
    }

    @Override
    public VirtualFile getFile() {
        return file;
    }

    @Override
    public void dispose() {
        unfollow.run();
    }
}

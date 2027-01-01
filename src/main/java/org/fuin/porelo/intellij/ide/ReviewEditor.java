package org.fuin.porelo.intellij.ide;

import com.intellij.diff.DiffContentFactory;
import com.intellij.diff.DiffManager;
import com.intellij.diff.DiffRequestPanel;
import com.intellij.diff.contents.DiffContent;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileEditorState;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.UserDataHolderBase;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.changes.ByteBackedContentRevision;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ui.ChangeNodeDecorator;
import com.intellij.openapi.vcs.changes.ui.ChangesBrowserNodeRenderer;
import com.intellij.openapi.vcs.changes.ui.ChangesTree;
import com.intellij.openapi.vcs.changes.ui.SimpleAsyncChangesBrowser;
import com.intellij.openapi.vcs.changes.ui.VcsTreeModelData;
import com.intellij.openapi.vcs.history.VcsRevisionNumber;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.EditorNotificationPanel;
import com.intellij.ui.JBSplitter;
import com.intellij.ui.SimpleColoredComponent;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.JBUI;
import com.intellij.vcsUtil.VcsUtil;
import java.awt.BorderLayout;
import java.beans.PropertyChangeListener;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.JComponent;
import javax.swing.JPanel;
import org.fuin.porelo.intellij.cache.Changes;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.review.ReviewContext;
import org.fuin.porelo.intellij.review.ThreadView;
import org.fuin.porelo.intellij.review.Threads;
import org.fuin.porelo.intellij.ui.NamedButtons;
import org.fuin.porelo.intellij.ui.UiNames;
import org.fuin.porelo.intellij.usecase.ReadReview;
import org.jspecify.annotations.Nullable;

/**
 * A review as IntelliJ shows a comparison with a branch: the tree of the changed files on the left,
 * the far-reaching ones marked; the diff of the selected file on the right; Approve, Reject and
 * what the push is, above.
 */
final class ReviewEditor extends UserDataHolderBase implements FileEditor {

    private static final com.intellij.openapi.diagnostic.Logger LOG =
            com.intellij.openapi.diagnostic.Logger.getInstance(ReviewEditor.class);

    private final Project project;

    private final ReviewFile file;

    private final JPanel component = new JPanel(new BorderLayout());

    private final SimpleAsyncChangesBrowser tree;

    private final DiffRequestPanel diff;

    private final Map<Change, ReadReview.Side> sides = new IdentityHashMap<>();

    private final ReviewThreads threads;

    /** Says, once the watch knows, that the push moved to another commit; hidden until then. */
    private final EditorNotificationPanel moved =
            new EditorNotificationPanel(EditorNotificationPanel.Status.Warning);

    /** Says, once the watch knows, that the push was decided elsewhere; hidden until then. */
    private final EditorNotificationPanel gone =
            new EditorNotificationPanel(EditorNotificationPanel.Status.Warning);

    /** The push as it waits now, which reading it again opens; set on the UI thread. */
    private volatile Waiting.Entry latest;

    /** Whether the push waits at the commit shown; set on the UI thread, read by the toolbar. */
    private volatile boolean decidable = true;

    /** Whether the push still waits at all, so it can be read again; as {@link #decidable}. */
    private volatile boolean readable = true;

    private volatile boolean disposed;

    private @Nullable ActionToolbar bar;

    ReviewEditor(Project project, ReviewFile file) {
        this.project = project;
        this.file = file;
        final Waiting.Entry entry = file.entry();
        latest = entry;
        final ReadReview.Read read = file.read();
        threads = new ReviewThreads(read.threads());
        final List<Change> changes = new ArrayList<>();
        @Nullable Change first = null;
        for (final ReadReview.Side side : read.files()) {
            final Change change = change(entry, read, side);
            sides.put(change, side);
            changes.add(change);
            if (first == null) {
                first = change;
            }
        }
        UiNames.REVIEW.on(component);
        UiNames.REVIEW_MOVED.on(moved);
        UiNames.REVIEW_GONE.on(gone);
        tree = new SimpleAsyncChangesBrowser(project, false, false);
        UiNames.REVIEW_FILES
                .on(tree.getViewer())
                .getAccessibleContext()
                .setAccessibleName("Changed files");
        if (first != null) {
            tree.getViewer().setTreeStateStrategy(new SelectedOrFirst(first));
        }
        tree.setChangeNodeDecorator(new FarReaching());
        tree.setChangesToDisplay(changes);
        diff = DiffManager.getInstance().createRequestPanel(project, this, null);
        UiNames.REVIEW_DIFF.on(diff.getComponent());
        tree.getViewer().addSelectionListener(this::showSelected, this);
        final JBSplitter split = new JBSplitter(false, "porelo.review.split", 0.3f);
        split.setFirstComponent(tree);
        split.setSecondComponent(diff.getComponent());
        UiNames.REVIEW_MOVED_READ_AGAIN.on(moved.createActionLabel("Read Again", this::readAgain));
        moved.setVisible(false);
        // Nothing of it is left to read.
        gone.setText("This push no longer waits: it was decided elsewhere.");
        UiNames.REVIEW_GONE_CLOSE.on(
                gone.createActionLabel("Close", () -> closeEvery(project, entry)));
        gone.setVisible(false);
        final JPanel lines = new JPanel(new BorderLayout());
        lines.add(moved, BorderLayout.NORTH);
        lines.add(gone, BorderLayout.SOUTH);
        final JPanel top = new JPanel(new BorderLayout());
        top.add(lines, BorderLayout.NORTH);
        top.add(header(entry, read), BorderLayout.CENTER);
        component.add(top, BorderLayout.NORTH);
        component.add(split, BorderLayout.CENTER);
        showSelected();
        final PoreloWatch watch = PoreloWatch.get();
        // What stands when it is marked: a snapshot told earlier may be older by then.
        final Consumer<Snapshot> follow =
                told ->
                        ApplicationManager.getApplication()
                                .invokeLater(
                                        () -> mark(watch.last().now(entry)), ignored -> disposed);
        watch.listen(follow, this);
        // What the watch read while the review was read, or before a split of a marked tab: marked
        // here,
        // on the UI thread the editor is made on, so a newer read's mark always comes after it.
        mark(watch.last().now(entry));
    }

    /**
     * Marks the review while its push waits at another commit or no longer waits, as the daemon
     * would refuse a decision on what is shown then, and lifts the mark once it waits at the commit
     * shown again. What is not known changes nothing.
     */
    private void mark(Waiting.Now now) {
        switch (now) {
            case Waiting.Now.Moved to -> {
                latest = to.entry();
                moved.setText(
                        "This push moved to "
                                + shortId(to.entry().push().commit())
                                + " after it was opened; what is shown no longer waits.");
                moved.setVisible(true);
                gone.setVisible(false);
                decidable = false;
                readable = true;
            }
            case Waiting.Now.Gone ignored -> {
                moved.setVisible(false);
                gone.setVisible(true);
                decidable = false;
                readable = false;
            }
            case Waiting.Now.Same ignored -> {
                latest = file.entry();
                moved.setVisible(false);
                gone.setVisible(false);
                decidable = true;
                readable = true;
            }
            case Waiting.Now.Unknown ignored -> {
                return;
            }
        }
        if (bar != null) {
            bar.updateActionsAsync();
        }
    }

    /** Reads the push anew at the commit it waits at now, which may not be the one shown. */
    private void readAgain() {
        closeEvery(project, file.entry());
        ReviewTab.open(project, latest);
    }

    private JComponent header(Waiting.Entry entry, ReadReview.Read read) {
        final DefaultActionGroup actions = new DefaultActionGroup();
        actions.add(
                decision(
                        UiNames.REVIEW_APPROVE,
                        "Approve",
                        "Approve exactly " + shortId(entry.push().commit()) + ", the commit shown",
                        AllIcons.Actions.Checked,
                        () -> {
                            if (approvesUnread(read)) {
                                Decisions.approve(project, entry, this::close);
                            }
                        }));
        actions.add(
                decision(
                        UiNames.REVIEW_REJECT,
                        "Reject",
                        "Drop this push and tell its task why",
                        AllIcons.Actions.Cancel,
                        () -> Decisions.reject(project, entry, this::close)));
        for (final IntoProjects.Target target : file.into()) {
            actions.add(
                    new Act(
                            UiNames.REVIEW_FETCH_INTO,
                            target.label(),
                            "Fetch this push into "
                                    + target.project().getName()
                                    + " as porelo/"
                                    + entry.push().name()
                                    + ", leaving what is checked out as it is",
                            AllIcons.Actions.Download,
                            () -> IntoProjects.open(target, entry)));
        }
        actions.add(
                new Act(
                        UiNames.REVIEW_READ_AGAIN,
                        "Read Again",
                        "Read this push again from its machine",
                        AllIcons.Actions.Refresh,
                        this::readAgain,
                        () -> readable));
        final ActionToolbar bar =
                ActionManager.getInstance().createActionToolbar("PoreloReview", actions, true);
        bar.setTargetComponent(component);
        this.bar = bar;
        final JBLabel what =
                new JBLabel(about(entry, against(read.changes()), read.review().asked()));
        UiNames.REVIEW_HEADER.on(what);
        what.setBorder(JBUI.Borders.empty(4, 8));
        final JPanel header = new JPanel(new BorderLayout());
        header.add(bar.getComponent(), BorderLayout.WEST);
        header.add(what, BorderLayout.CENTER);
        final @Nullable JComponent notAtALine = threadsNotAtALine(read);
        if (notAtALine != null) {
            header.add(notAtALine, BorderLayout.SOUTH);
        }
        header.setBorder(JBUI.Borders.customLineBottom(JBUI.CurrentTheme.ToolWindow.borderColor()));
        return header;
    }

    /**
     * Returns what the header says of the push, in IntelliJ's markup, every outside part of it as
     * text.
     *
     * @param entry The push.
     * @param against What it is compared with.
     * @param asked What its task was asked; {@code null} when the task is gone.
     * @return The markup.
     */
    static String about(Waiting.Entry entry, String against, @Nullable String asked) {
        return "<html><b>"
                + Notices.escaped(entry.push().subject())
                + "</b> &nbsp; "
                + Notices.escaped(entry.push().name())
                + " "
                + Notices.escaped(shortId(entry.push().commit()))
                + " against "
                + Notices.escaped(against)
                + " &nbsp;·&nbsp; "
                + Notices.escaped(entry.project() + " / " + entry.repository())
                + " on "
                + Notices.escaped(entry.machine().name())
                + ", waiting "
                + Notices.escaped(entry.push().waiting())
                + ProtectionMark.line(entry.push().protection())
                + (asked == null
                        ? "<br>Its task is gone from the machine."
                        : asked.isEmpty() ? "" : "<br>Asked: " + Notices.escaped(asked))
                + "</html>";
    }

    /**
     * Asks before approving a push whose threads could not be read, as a comment on it may stand
     * unseen; one whose threads were read is approved without asking.
     */
    private boolean approvesUnread(ReadReview.Read read) {
        return read.unread() == null || Ask.approveUnread(project);
    }

    /**
     * Says why the threads could not be read, and shows each thread that stands at no line of the
     * diff with why: none is only counted. Plain text areas alone, as a path or a reason may come
     * from what a task wrote.
     */
    private static @Nullable JComponent threadsNotAtALine(ReadReview.Read read) {
        final @Nullable String unread = read.unread();
        final List<ReadReview.Discussion> panel = read.threads().panel();
        if (unread == null && panel.isEmpty()) {
            return null;
        }
        final JPanel list = new JPanel();
        list.setLayout(new javax.swing.BoxLayout(list, javax.swing.BoxLayout.Y_AXIS));
        if (unread != null) {
            final var said =
                    ThreadView.area(
                            "The threads of this push could not be read, so a comment on it may"
                                    + " stand unseen: "
                                    + unread);
            said.setForeground(com.intellij.ui.JBColor.RED);
            list.add(UiNames.REVIEW_UNREAD.on(said));
        }
        if (!panel.isEmpty()) {
            final JPanel unplaced = UiNames.REVIEW_UNPLACED.on(new JPanel());
            unplaced.setLayout(new javax.swing.BoxLayout(unplaced, javax.swing.BoxLayout.Y_AXIS));
            unplaced.setOpaque(false);
            final var title = ThreadView.area("Threads not at a line: " + panel.size());
            title.setFont(title.getFont().deriveFont(java.awt.Font.BOLD));
            unplaced.add(title);
            for (final ReadReview.Discussion discussion : panel) {
                unplaced.add(ThreadView.area(String.valueOf(discussion.unplaced())));
                final JComponent notes = ThreadView.of(ReviewThreads.said(discussion.notes()));
                notes.setBorder(JBUI.Borders.emptyLeft(16));
                unplaced.add(notes);
            }
            list.add(unplaced);
        }
        list.setBorder(JBUI.Borders.empty(4, 8));
        final var scroll = new com.intellij.ui.components.JBScrollPane(list);
        scroll.setPreferredSize(
                new java.awt.Dimension(0, Math.min(list.getPreferredSize().height + 8, 200)));
        return scroll;
    }

    /** What the push is compared with, in words. */
    private static String against(Changes changes) {
        if (changes.base().equals(Changes.EMPTY_TREE)) {
            return "an empty repository";
        }
        final String branch = changes.branch();
        return (branch == null ? "" : branch + " ") + shortId(changes.base());
    }

    private void showSelected() {
        final List<Change> selected = tree.getSelectedChanges();
        final ReadReview.Side side = selected.isEmpty() ? null : sides.get(selected.getFirst());
        if (side == null) {
            diff.setRequest(null);
            return;
        }
        final String path = side.change().path();
        final ReadReview.Read read = file.read();
        final SimpleDiffRequest request =
                new SimpleDiffRequest(
                        path,
                        content(project, side.base(), path),
                        content(project, side.pushed(), path),
                        against(read.changes()),
                        file.entry().push().name() + " " + shortId(read.changes().commit()));
        request.putUserData(Threads.KEY, threads);
        request.putUserData(
                ReviewContext.KEY,
                new ReviewContext(
                        file.entry().project(),
                        file.entry().repository(),
                        read.changes().base(),
                        read.changes().commit(),
                        path));
        diff.setRequest(request);
    }

    /**
     * Returns a file's bytes as the diff viewer shows them, in the encoding the IDE finds.
     *
     * @param project The project of the window.
     * @param bytes The file, or {@code null} for a side that has none.
     * @param path Its path, whose name says what it is.
     * @return The content.
     */
    static DiffContent content(Project project, byte @Nullable [] bytes, String path) {
        if (bytes == null) {
            return DiffContentFactory.getInstance().createEmpty();
        }
        final String name = path.substring(path.lastIndexOf('/') + 1);
        try {
            return DiffContentFactory.getInstance()
                    .createFromBytes(
                            project,
                            bytes,
                            FileTypeManager.getInstance().getFileTypeByFileName(name),
                            name);
        } catch (java.io.IOException ex) {
            return DiffContentFactory.getInstance()
                    .create("Cannot show " + path + ": " + ex.getMessage());
        }
    }

    private static Change change(Waiting.Entry entry, ReadReview.Read read, ReadReview.Side side) {
        // Under the repository's name, so the tree's root says whose files these are.
        final FilePath path =
                VcsUtil.getFilePath("/" + entry.repository() + "/" + side.change().path(), false);
        return new Change(
                side.base() == null ? null : new Revision(path, side.base(), read.changes().base()),
                side.pushed() == null
                        ? null
                        : new Revision(path, side.pushed(), read.changes().commit()));
    }

    private void close() {
        closeEvery(project, file.entry());
        PoreloWatch.get().readNow();
    }

    /**
     * Closes every review of a push that is open in a project's window: the one a decision was
     * taken in, and any other of the same push, which shows something that waits no more.
     *
     * @param project The project.
     * @param entry The push.
     */
    static void closeEvery(Project project, Waiting.Entry entry) {
        final FileEditorManager editors = FileEditorManager.getInstance(project);
        final List<VirtualFile> open = List.of(editors.getOpenFiles());
        final List<VirtualFile> reviews =
                open.stream()
                        .filter(
                                candidate ->
                                        candidate instanceof ReviewFile review
                                                && review.entry()
                                                        .machine()
                                                        .name()
                                                        .equals(entry.machine().name())
                                                && review.entry().project().equals(entry.project())
                                                && review.entry()
                                                        .repository()
                                                        .equals(entry.repository())
                                                && review.entry()
                                                        .push()
                                                        .name()
                                                        .equals(entry.push().name()))
                        .toList();
        if (reviews.isEmpty()) {
            LOG.warn("No open review of " + entry.push().name() + " to close among " + open);
        }
        reviews.forEach(editors::closeFile);
    }

    private static String shortId(String commit) {
        return commit.length() > 12 ? commit.substring(0, 12) : commit;
    }

    @Override
    public JComponent getComponent() {
        return component;
    }

    @Override
    public @Nullable JComponent getPreferredFocusedComponent() {
        return tree.getViewer();
    }

    @Override
    public String getName() {
        return "Review";
    }

    @Override
    public void setState(FileEditorState state) {
        // A review has no state to restore: it is read again from its machine.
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
        disposed = true;
        // The diff panel and the tree's listener were registered with this editor, and go with it.
        tree.getViewer().shutdown();
    }

    /**
     * Keeps the selected files when the tree, which is built in the background, is built anew, and
     * selects the first file - the most far-reaching - while none is.
     *
     * <p>It goes with every build of the tree rather than waiting for one asked for: of two asked
     * for right after each other the later can be dropped, and what waits for that one never runs.
     *
     * @param first The first file.
     */
    private record SelectedOrFirst(Change first)
            implements ChangesTree.TreeStateStrategy<List<Change>> {

        @Override
        public List<Change> saveState(ChangesTree files) {
            return VcsTreeModelData.selected(files).userObjects(Change.class);
        }

        @Override
        public void restoreState(ChangesTree files, List<Change> selected, boolean scroll) {
            files.resetTreeState();
            files.setSelectedChanges(selected.isEmpty() ? List.of(first) : selected);
        }
    }

    /** Marks a far-reaching file in the tree with why it reaches far. */
    private final class FarReaching implements ChangeNodeDecorator {

        @Override
        public void decorate(Change change, SimpleColoredComponent component, boolean flatten) {
            final ReadReview.Side side = sides.get(change);
            if (side != null && side.farReaching() && side.ranked() != null) {
                component.append(
                        "  ⚠ " + side.ranked().reason(), SimpleTextAttributes.ERROR_ATTRIBUTES);
            }
        }

        @Override
        public void preDecorate(
                Change change, ChangesBrowserNodeRenderer renderer, boolean flatten) {
            // Only the text after the name is the plugin's.
        }
    }

    /** One side of a file, from the cache. */
    private record Revision(FilePath path, byte[] bytes, String commit)
            implements ByteBackedContentRevision {

        @Override
        public byte[] getContentAsBytes() {
            return bytes;
        }

        @Override
        public String getContent() {
            return new String(bytes, StandardCharsets.UTF_8);
        }

        @Override
        public FilePath getFile() {
            return path;
        }

        @Override
        public VcsRevisionNumber getRevisionNumber() {
            return new Commit(commit);
        }
    }

    /** A commit id as the change tree shows it. */
    private record Commit(String id) implements VcsRevisionNumber {

        @Override
        public String asString() {
            return id;
        }

        @Override
        public int compareTo(VcsRevisionNumber other) {
            return id.compareTo(other.asString());
        }
    }

    /**
     * Makes one of the two decisions: read beside its icon, where the other actions keep theirs as
     * tooltips, and enabled only while what is shown still waits.
     */
    private Act decision(
            UiNames name, String text, String description, javax.swing.Icon icon, Runnable run) {
        final Act act = new Act(name, text, description, icon, run, () -> decidable);
        act.getTemplatePresentation().putClientProperty(ActionUtil.SHOW_TEXT_IN_TOOLBAR, true);
        return act;
    }

    /** One toolbar button of the review. */
    private static final class Act extends NamedButtons.Action {

        private final Runnable run;

        private final BooleanSupplier enabled;

        Act(UiNames name, String text, String description, javax.swing.Icon icon, Runnable run) {
            this(name, text, description, icon, run, () -> true);
        }

        Act(
                UiNames name,
                String text,
                String description,
                javax.swing.Icon icon,
                Runnable run,
                BooleanSupplier enabled) {
            super(name, text, description, icon);
            this.run = run;
            this.enabled = enabled;
        }

        @Override
        public void actionPerformed(AnActionEvent event) {
            run.run();
        }

        @Override
        public void update(AnActionEvent event) {
            event.getPresentation().setEnabled(enabled.getAsBoolean());
        }

        @Override
        public ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.BGT;
        }
    }
}

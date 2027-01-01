package org.fuin.porelo.intellij.ide;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.SimpleToolWindowPanel;
import com.intellij.ui.ColoredTreeCellRenderer;
import com.intellij.ui.JBSplitter;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.treeStructure.Tree;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.tree.TreeUtil;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreeNode;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;
import org.fuin.porelo.intellij.gate.HeldItem;
import org.fuin.porelo.intellij.gate.Protection;
import org.fuin.porelo.intellij.ui.NamedButtons;
import org.fuin.porelo.intellij.ui.UiNames;
import org.jspecify.annotations.Nullable;

/**
 * The tool window's tab of held items: every machine's tasks with the items they hold for the owner
 * account's decision. The item chosen is shown with its exact text as plain text and decided alone,
 * released or refused when it goes out, passed or dismissed when it came in; the text of one that
 * goes out may be changed first. Nothing here starts a run.
 */
final class HeldPanel extends SimpleToolWindowPanel {

    private static final long serialVersionUID = 1L;

    /** The tab's title. */
    static final String TAB = "Held";

    private final DefaultMutableTreeNode root = new DefaultMutableTreeNode();

    private final DefaultTreeModel model = new DefaultTreeModel(root);

    private final Tree tree = new Tree(model);

    // Plain text areas, never HTML: an item's text is shown exactly, never as markup or links.
    private final JBTextArea facts = plain();

    private final JBTextArea text = plain();

    private final JBTextArea state = plain();

    private final JBTextArea replaces = plain();

    private final JBTextArea suggestion = plain();

    private final JPanel proposed = new JPanel(new BorderLayout());

    private final JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT));

    private transient @Nullable Chosen chosen;

    /** The code the chosen item refers to, in the editor area. */
    private final transient HeldCode code;

    private transient boolean deciding;

    /** The item whose text the person is changing; {@code null} while none is. */
    private transient @Nullable HeldEdit editing;

    /** Whether the changed text is on its way to the daemon. */
    private transient boolean saving;

    /** What the last decision came to, kept above the machines' warnings until the next one. */
    private transient @Nullable String decided;

    /** Set while the tree is rebuilt, whose selection events are not the person's choice. */
    private transient boolean rebuilding;

    /**
     * One item as the tree holds it.
     *
     * @param machine The machine that holds it.
     * @param item The item as read.
     */
    record Chosen(String machine, HeldItem item) {}

    /**
     * One task as the tree holds it.
     *
     * @param task The task's name.
     * @param count How many items it holds.
     * @param protection Which protection it lacks, or {@code null} where nothing is said of it.
     */
    private record TaskNode(String task, int count, @Nullable Protection protection) {}

    /**
     * One machine as the tree holds it.
     *
     * @param machine The machine's name.
     * @param count How many items its tasks hold.
     */
    private record MachineNode(String machine, int count) {}

    HeldPanel(Project project, Disposable parent) {
        this(
                project,
                (machine, item) -> PoreloWatch.get().heldFile(machine, item),
                // The keyboard stays in the list, which the person goes through.
                file -> FileEditorManager.getInstance(project).openFile(file, false));
        final PoreloWatch watch = PoreloWatch.get();
        // Each change shows what stands last, so two reads that finish out of order show the newer.
        watch.listenHeld(
                ignored ->
                        ApplicationManager.getApplication()
                                .invokeLater(() -> show(PoreloWatch.get().held())),
                parent);
        show(watch.held());
        watch.start();
    }

    // For the tests, which have no daemon to read a file from and whose IDE opens no editor tabs.
    // The watch is not followed: its answer would replace what a test shows at any moment.
    HeldPanel(Project project, HeldCode.Reader reader, Consumer<HeldCodeFile> open) {
        super(true, true);
        final HeldCodeFile file = new HeldCodeFile();
        code =
                new HeldCode(
                        reader,
                        ApplicationManager.getApplication()::executeOnPooledThread,
                        then ->
                                ApplicationManager.getApplication()
                                        .invokeLater(
                                                then, ModalityState.any(), project.getDisposed()),
                        () -> open.accept(file),
                        this::pick);
        file.shows(code);
        UiNames.HELD.on(this);
        UiNames.HELD_TREE.on(tree).getAccessibleContext().setAccessibleName("Held items");
        UiNames.HELD_FACTS.on(facts).getAccessibleContext().setAccessibleName("Held item facts");
        UiNames.HELD_TEXT.on(text).getAccessibleContext().setAccessibleName("Held item text");
        UiNames.HELD_REPLACES
                .on(replaces)
                .getAccessibleContext()
                .setAccessibleName("What the proposed text replaces");
        UiNames.HELD_SUGGESTION
                .on(suggestion)
                .getAccessibleContext()
                .setAccessibleName("Proposed text");
        UiNames.HELD_STATE.on(state).getAccessibleContext().setAccessibleName("Held items state");
        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        tree.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
        tree.getEmptyText().setText("No item is held for your decision");
        tree.setCellRenderer(new Renderer());
        tree.addTreeSelectionListener(
                event -> {
                    // The list is off while a text is changed, so no choice throws it away.
                    if (!rebuilding && editing == null) {
                        final @Nullable Chosen one = chosenAt(tree.getSelectionPath());
                        choose(one);
                        if (one == null) {
                            code.chooseNone();
                        } else {
                            code.choose(one.machine(), one.item());
                        }
                    }
                });
        // A click on the row that is chosen already is no new selection.
        tree.addMouseListener(
                new MouseAdapter() {
                    @Override
                    public void mouseClicked(MouseEvent event) {
                        final @Nullable TreePath at =
                                TreeUtil.getPathForLocation(tree, event.getX(), event.getY());
                        if (tree.isEnabled()
                                && SwingUtilities.isLeftMouseButton(event)
                                && at != null
                                && at.equals(tree.getSelectionPath())) {
                            code.openAgain();
                        }
                    }
                });
        facts.setFont(JBUI.Fonts.label());
        text.setFont(JBUI.Fonts.create(java.awt.Font.MONOSPACED, JBUI.Fonts.label().getSize()));
        text.setOpaque(true);
        text.setBorder(JBUI.Borders.empty(6, 8));
        suggestion.setFont(text.getFont());
        suggestion.setOpaque(true);
        proposed.add(replaces, BorderLayout.NORTH);
        proposed.add(new JBScrollPane(suggestion), BorderLayout.CENTER);
        final JPanel below = new JPanel(new BorderLayout());
        below.add(proposed, BorderLayout.CENTER);
        below.add(buttons, BorderLayout.SOUTH);
        final JPanel detail = new JPanel(new BorderLayout());
        detail.add(facts, BorderLayout.NORTH);
        detail.add(new JBScrollPane(text), BorderLayout.CENTER);
        detail.add(below, BorderLayout.SOUTH);
        final JBSplitter split = new JBSplitter(true, 0.4f);
        split.setFirstComponent(new JBScrollPane(tree));
        split.setSecondComponent(detail);
        final JPanel content = new JPanel(new BorderLayout());
        content.add(split, BorderLayout.CENTER);
        content.add(state, BorderLayout.SOUTH);
        setContent(content);
        setToolbar(toolbar());
        choose(null);
    }

    /**
     * Shows the tab in a project's tool window.
     *
     * @param project The project whose window shows it.
     */
    static void show(Project project) {
        PoreloTabs.show(project, HeldPanel.class);
    }

    private JComponent toolbar() {
        final DefaultActionGroup actions = new DefaultActionGroup();
        actions.add(
                new NamedButtons.Action(
                        UiNames.HELD_READ_AGAIN,
                        "Read Again",
                        "Ask every machine again what its tasks hold",
                        AllIcons.Actions.Refresh) {
                    @Override
                    public void actionPerformed(AnActionEvent event) {
                        PoreloWatch.get().readHeldAgain();
                    }

                    @Override
                    public ActionUpdateThread getActionUpdateThread() {
                        return ActionUpdateThread.BGT;
                    }
                });
        final var bar =
                ActionManager.getInstance().createActionToolbar("PoreloHeld", actions, true);
        bar.setTargetComponent(tree);
        return bar.getComponent();
    }

    // Package-private for the test that builds the tab with an item shown.
    void show(Held held) {
        final @Nullable HeldEdit edit = editing;
        @Nullable Chosen before = chosen;
        if (edit != null) {
            before = null;
            // A save under way says itself what came of it.
            switch (edit.after(held)) {
                case HeldEdit.GoesOn goesOn -> {
                    final @Nullable HeldItem listed = goesOn.listed();
                    before = listed == null ? null : new Chosen(edit.machine(), listed);
                }
                case HeldEdit.Ended ended -> {
                    if (!saving) {
                        decided = ended.words();
                        editing = null;
                        choose(null);
                    }
                }
            }
        }
        rebuilding = true;
        root.removeAllChildren();
        @Nullable TreePath again = null;
        @Nullable Chosen kept = null;
        for (final Map.Entry<String, List<HeldItem>> machine : held.items().entrySet()) {
            if (machine.getValue().isEmpty()) {
                continue;
            }
            final DefaultMutableTreeNode machineNode =
                    new DefaultMutableTreeNode(
                            new MachineNode(machine.getKey(), machine.getValue().size()));
            for (final Map.Entry<String, List<HeldItem>> task :
                    Held.byTask(machine.getValue()).entrySet()) {
                final DefaultMutableTreeNode taskNode =
                        new DefaultMutableTreeNode(
                                new TaskNode(
                                        task.getKey(),
                                        task.getValue().size(),
                                        held.protection(machine.getKey(), task.getKey())));
                for (final HeldItem item : task.getValue()) {
                    final Chosen one = new Chosen(machine.getKey(), item);
                    final DefaultMutableTreeNode itemNode = new DefaultMutableTreeNode(one);
                    taskNode.add(itemNode);
                    if (before != null && same(before, one)) {
                        again = new TreePath(itemNode.getPath());
                        kept = one;
                    }
                }
                machineNode.add(taskNode);
            }
            root.add(machineNode);
        }
        try {
            model.reload();
            TreeUtil.expandAll(tree);
            if (again != null) {
                tree.setSelectionPath(again);
            } else {
                tree.clearSelection();
            }
        } finally {
            rebuilding = false;
        }
        // The item still shown keeps its text's scroll position; another is shown from its start.
        // A text being changed stays as typed, for the item as it was shown when that began.
        if (editing != null) {
            tree.setEnabled(false);
        } else if (kept == null) {
            choose(null);
        } else if (chosen != null && kept.item().equals(chosen.item())) {
            chosen = kept;
        } else {
            // The same text, but not the same decisions, such as after a failed release.
            choose(kept);
        }
        final @Nullable Chosen now = chosen;
        code.listed(held, now == null ? null : now.item());
        final List<String> said = new ArrayList<>();
        if (decided != null) {
            said.add(decided);
        }
        held.cannotRead()
                .forEach(
                        (machine, tasks) ->
                                tasks.forEach(
                                        task ->
                                                said.add(
                                                        "⚠ The holds of "
                                                                + task
                                                                + " on "
                                                                + machine
                                                                + " cannot be read; its items are"
                                                                + " not listed")));
        held.unreadable().values().forEach(silent -> said.add(Held.said(silent)));
        state.setText(String.join("\n", said));
        state.setVisible(!said.isEmpty());
    }

    // The same item as before, unchanged: a changed digest is a new text and is chosen anew.
    private static boolean same(Chosen before, Chosen now) {
        return before.machine().equals(now.machine())
                && before.item().task().equals(now.item().task())
                && before.item().id().equals(now.item().id())
                && before.item().digest().equals(now.item().digest());
    }

    /** Selects an item in the list, as a click on its mark beside the code asks for. */
    private void pick(String machine, HeldItem item) {
        // The list is off while a text is changed, and so are the marks.
        if (editing != null) {
            return;
        }
        final Chosen wanted = new Chosen(machine, item);
        // Through the nodes, not the rows: a folded task has no rows for its items.
        for (final TreeNode node : Collections.list(root.depthFirstEnumeration())) {
            final TreePath path = new TreePath(model.getPathToRoot(node));
            final @Nullable Chosen one = chosenAt(path);
            if (one != null && same(wanted, one)) {
                tree.setSelectionPath(path);
                tree.scrollPathToVisible(path);
                return;
            }
        }
    }

    private static @Nullable Chosen chosenAt(@Nullable TreePath path) {
        return path != null
                        && path.getLastPathComponent() instanceof DefaultMutableTreeNode node
                        && node.getUserObject() instanceof Chosen one
                ? one
                : null;
    }

    private void choose(@Nullable Chosen one) {
        chosen = one;
        editing = null;
        text.setEditable(false);
        tree.setEnabled(true);
        buttons.removeAll();
        if (one == null) {
            facts.setText("Choose an item to read it and decide it.");
            text.setText("");
            proposed.setVisible(false);
        } else {
            facts.setText(String.join("\n", Held.facts(one.machine(), one.item())));
            text.setText(one.item().text());
            text.setCaretPosition(0);
            // A release sends the replacement too, so it is shown whole beside the text.
            final @Nullable String heading = Held.replaces(one.item());
            final @Nullable String replacement = one.item().suggestion();
            proposed.setVisible(heading != null && replacement != null);
            replaces.setText(heading == null ? "" : heading);
            suggestion.setText(replacement == null ? "" : replacement);
            suggestion.setCaretPosition(0);
            for (final HeldItem.Decision decision : one.item().decisions()) {
                final JButton button = name(decision).on(new JButton(decision.label()));
                button.setEnabled(!deciding);
                button.addActionListener(event -> decide(one, decision));
                buttons.add(button);
            }
            if (one.item().editable()) {
                final JButton button = UiNames.HELD_EDIT.on(new JButton("Edit"));
                button.setEnabled(!deciding);
                button.addActionListener(event -> edit(one));
                buttons.add(button);
            }
        }
        buttons.revalidate();
        buttons.repaint();
    }

    // Only the text is changed; nothing is decided until it is saved or given up, as a release
    // would send the text held now.
    private void edit(Chosen one) {
        final HeldEdit edit = new HeldEdit(one.machine(), one.item());
        editing = edit;
        tree.setEnabled(false);
        for (final java.awt.Component button : buttons.getComponents()) {
            button.setEnabled(false);
        }
        final JButton save = UiNames.HELD_SAVE.on(new JButton("Save"));
        final JButton cancel = UiNames.HELD_CANCEL.on(new JButton("Cancel"));
        save.addActionListener(event -> save(edit, save, cancel));
        cancel.addActionListener(
                event -> {
                    // What is listed now, which may have changed meanwhile.
                    decided = null;
                    choose(chosenAt(tree.getSelectionPath()));
                    show(PoreloWatch.get().held());
                });
        buttons.add(save);
        buttons.add(cancel);
        buttons.revalidate();
        buttons.repaint();
        text.setEditable(true);
        text.requestFocusInWindow();
    }

    private void save(HeldEdit edit, JButton save, JButton cancel) {
        final String typed = text.getText();
        saving = true;
        decided = null;
        text.setEditable(false);
        save.setEnabled(false);
        cancel.setEnabled(false);
        state.setText("Saving item " + edit.item().id() + "...");
        state.setVisible(true);
        ApplicationManager.getApplication()
                .executeOnPooledThread(
                        () -> {
                            @Nullable HeldItem changed = null;
                            String said;
                            try {
                                changed =
                                        PoreloWatch.get().edit(edit.machine(), edit.item(), typed);
                                said = HeldEdit.saved(changed);
                            } catch (RuntimeException ex) {
                                said =
                                        Failures.LOG.failed(
                                                "Changing item "
                                                        + edit.item().id()
                                                        + " on "
                                                        + edit.machine(),
                                                ex);
                            }
                            final @Nullable HeldItem now = changed;
                            final String words = said;
                            ApplicationManager.getApplication()
                                    .invokeLater(
                                            () -> {
                                                saving = false;
                                                decided = words;
                                                if (now != null) {
                                                    choose(new Chosen(edit.machine(), now));
                                                } else {
                                                    // The typed text stays, to be mended.
                                                    text.setEditable(true);
                                                    save.setEnabled(true);
                                                    cancel.setEnabled(true);
                                                }
                                                show(PoreloWatch.get().held());
                                            },
                                            ModalityState.any());
                        });
    }

    private void decide(Chosen one, HeldItem.Decision decision) {
        deciding = true;
        decided = null;
        choose(one);
        state.setText(decision.label() + " item " + one.item().id() + "...");
        state.setVisible(true);
        ApplicationManager.getApplication()
                .executeOnPooledThread(
                        () -> {
                            String said;
                            try {
                                PoreloWatch.get().decide(one.machine(), one.item(), decision);
                                said = Arrival.decided(one.item(), decision);
                            } catch (RuntimeException ex) {
                                // The daemon's refusal is said in its words; nothing was decided.
                                said =
                                        Failures.LOG.failed(
                                                decision.label()
                                                        + " of item "
                                                        + one.item().id()
                                                        + " on "
                                                        + one.machine(),
                                                ex);
                            }
                            final String words = said;
                            ApplicationManager.getApplication()
                                    .invokeLater(
                                            () -> {
                                                deciding = false;
                                                decided = words;
                                                choose(chosen);
                                                show(PoreloWatch.get().held());
                                            },
                                            ModalityState.any());
                        });
    }

    private static UiNames name(HeldItem.Decision decision) {
        return switch (decision) {
            case RELEASE -> UiNames.HELD_RELEASE;
            case REFUSE -> UiNames.HELD_REFUSE;
            case PASS -> UiNames.HELD_PASS;
            case DISMISS -> UiNames.HELD_DISMISS;
        };
    }

    private static JBTextArea plain() {
        final JBTextArea area = new JBTextArea();
        area.setEditable(false);
        area.setOpaque(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setBorder(JBUI.Borders.empty(6, 8));
        return area;
    }

    /** A machine and a task as their name and count, an item as its direction and start. */
    private static final class Renderer extends ColoredTreeCellRenderer {

        private static final long serialVersionUID = 1L;

        @Override
        public void customizeCellRenderer(
                JTree tree,
                Object value,
                boolean selected,
                boolean expanded,
                boolean leaf,
                int row,
                boolean hasFocus) {
            // One renderer draws every row, and a row without a tooltip kept the last one's.
            setToolTipText(null);
            if (!(value instanceof DefaultMutableTreeNode node)) {
                return;
            }
            if (node.getUserObject() instanceof MachineNode machine) {
                setIcon(AllIcons.Nodes.Folder);
                append(machine.machine(), SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES);
                append("  " + machine.count(), SimpleTextAttributes.GRAYED_ATTRIBUTES);
            } else if (node.getUserObject() instanceof TaskNode task) {
                setIcon(AllIcons.Nodes.Module);
                append(task.task(), SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES);
                final Protection protection = task.protection();
                final String lacking = protection == null ? null : protection.words();
                if (lacking != null) {
                    append("  ");
                    append(ProtectionMark.IN_A_ROW, ProtectionMark.ATTRIBUTES);
                    setToolTipText(Notices.tooltip(List.of(lacking)));
                }
                append("  " + task.count(), SimpleTextAttributes.GRAYED_ATTRIBUTES);
            } else if (node.getUserObject() instanceof Chosen one) {
                final HeldItem item = one.item();
                setIcon(
                        item.direction() == HeldItem.Direction.OUTGOING
                                ? AllIcons.Actions.Upload
                                : AllIcons.Actions.Download);
                append(Held.row(item), SimpleTextAttributes.REGULAR_ATTRIBUTES);
                final String mark = Held.mark(item);
                if (mark != null) {
                    append("  " + mark, SimpleTextAttributes.ERROR_ATTRIBUTES);
                }
                final String arrival = Arrival.mark(item);
                if (arrival != null) {
                    append("  " + arrival, SimpleTextAttributes.ERROR_ATTRIBUTES);
                }
                final String first = Held.firstLine(item.text());
                if (!first.isEmpty()) {
                    append("  " + first, SimpleTextAttributes.REGULAR_ATTRIBUTES);
                }
                append("  " + item.at(), SimpleTextAttributes.GRAYED_ATTRIBUTES);
            }
        }
    }
}

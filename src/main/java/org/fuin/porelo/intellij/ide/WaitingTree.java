package org.fuin.porelo.intellij.ide;

import com.intellij.icons.AllIcons;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.SimpleToolWindowPanel;
import com.intellij.ui.ColoredTreeCellRenderer;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.treeStructure.Tree;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.tree.TreeUtil;
import java.awt.BorderLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTree;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.ui.NamedButtons;
import org.fuin.porelo.intellij.ui.UiNames;
import org.jspecify.annotations.Nullable;

/**
 * The tool window's content: the projects and repositories where something waits, each with its
 * pushes; a click opens a push for review. The machines that did not answer are said below the
 * list.
 */
final class WaitingTree extends SimpleToolWindowPanel {

    private static final long serialVersionUID = 1L;

    private final transient Project project;

    private final DefaultMutableTreeNode root = new DefaultMutableTreeNode();

    private final DefaultTreeModel model = new DefaultTreeModel(root);

    private final Tree tree = new Tree(model);

    // Not an HTML label: Swing's HTML breaks a line only between words, so ssh's row of '@', a
    // path or a key wider than the tool window would be cut at its edge; this breaks inside them.
    private final JBTextArea state = new JBTextArea();

    private transient Snapshot shown = Snapshot.NONE;

    /** Where the choice to group by machine is kept, across windows and restarts. */
    private static final String BY_MACHINE = "org.fuin.porelo.groupByMachine";

    WaitingTree(Project project, Disposable parent) {
        this(project);
        final PoreloWatch watch = PoreloWatch.get();
        watch.listen(
                // What stands when it is shown: a snapshot told earlier may be older by then.
                ignored ->
                        ApplicationManager.getApplication().invokeLater(() -> show(watch.last())),
                parent);
        show(watch.last());
        watch.start();
    }

    // For the tests, which must not read the real machines of the computer they run on.
    WaitingTree(Project project) {
        super(true, true);
        this.project = project;
        UiNames.WAITING.on(this);
        UiNames.WAITING_TREE.on(tree);
        tree.getAccessibleContext().setAccessibleName("Waiting pushes");
        UiNames.WAITING_STATE.on(state);
        state.getAccessibleContext().setAccessibleName("Machines that did not answer");
        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        tree.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
        tree.getEmptyText().setText("Nothing waits for review");
        tree.setCellRenderer(new Renderer());
        tree.addMouseListener(
                new MouseAdapter() {
                    @Override
                    public void mouseClicked(MouseEvent event) {
                        final TreePath path = tree.getPathForLocation(event.getX(), event.getY());
                        if (path != null && push(path) != null) {
                            tree.setSelectionPath(path);
                            openSelected();
                        }
                    }
                });
        state.setEditable(false);
        state.setOpaque(false);
        state.setLineWrap(true);
        state.setWrapStyleWord(true);
        state.setBorder(JBUI.Borders.empty(6, 8));
        final JPanel content = new JPanel(new BorderLayout());
        content.add(new JBScrollPane(tree), BorderLayout.CENTER);
        content.add(state, BorderLayout.SOUTH);
        setContent(content);
        setToolbar(toolbar());
        show(Snapshot.NONE);
    }

    private JComponent toolbar() {
        final DefaultActionGroup actions = new DefaultActionGroup();
        actions.add(
                new NamedButtons.Action(
                        UiNames.WAITING_READ_AGAIN,
                        "Read Again",
                        "Ask every machine again what waits",
                        AllIcons.Actions.Refresh) {
                    @Override
                    public void actionPerformed(AnActionEvent event) {
                        PoreloWatch.get().readAgain();
                    }

                    @Override
                    public ActionUpdateThread getActionUpdateThread() {
                        return ActionUpdateThread.BGT;
                    }
                });
        actions.add(
                new NamedButtons.Toggle(
                        UiNames.WAITING_BY_MACHINE,
                        "Group by Machine",
                        "Show what waits under the machine it waits on",
                        AllIcons.Actions.GroupBy) {
                    @Override
                    public boolean isSelected(AnActionEvent event) {
                        return byMachine();
                    }

                    @Override
                    public void setSelected(AnActionEvent event, boolean selected) {
                        PropertiesComponent.getInstance().setValue(BY_MACHINE, selected);
                        show(shown);
                    }

                    @Override
                    public ActionUpdateThread getActionUpdateThread() {
                        return ActionUpdateThread.EDT;
                    }
                });
        final var bar =
                ActionManager.getInstance().createActionToolbar("PoreloWaiting", actions, true);
        bar.setTargetComponent(tree);
        return bar.getComponent();
    }

    private void openSelected() {
        final TreePath path = tree.getSelectionPath();
        final Waiting.Entry entry = path == null ? null : push(path);
        if (entry != null) {
            ReviewTab.open(project, entry);
        }
    }

    private static Waiting.@Nullable Entry push(TreePath path) {
        return path.getLastPathComponent() instanceof DefaultMutableTreeNode node
                        && node.getUserObject() instanceof Row row
                ? row.entry()
                : null;
    }

    private static boolean byMachine() {
        return PropertiesComponent.getInstance().getBoolean(BY_MACHINE, false);
    }

    // Package-private for the test that builds the tab with a machine paused.
    void show(Snapshot snapshot) {
        shown = snapshot;
        root.removeAllChildren();
        if (byMachine()) {
            for (final Waiting.MachineGroup machine : snapshot.waiting().byMachine()) {
                final DefaultMutableTreeNode node = new DefaultMutableTreeNode(machine);
                machine.groups().forEach(group -> node.add(groupNode(snapshot.waiting(), group)));
                root.add(node);
            }
        } else {
            snapshot.waiting()
                    .groups()
                    .forEach(group -> root.add(groupNode(snapshot.waiting(), group)));
        }
        model.reload();
        TreeUtil.expandAll(tree);
        final List<String> said = new ArrayList<>();
        if (snapshot.at() == null) {
            said.add("Reading what waits...");
        } else if (snapshot.unreadable() != null) {
            said.add("The machines cannot be read: " + snapshot.unreadable());
        }
        snapshot.waiting().silent().stream().map(Waiting.Silent::line).forEach(said::add);
        state.setText(String.join("\n", said));
        state.setVisible(!said.isEmpty());
    }

    private static DefaultMutableTreeNode groupNode(Waiting waiting, Waiting.Group group) {
        final DefaultMutableTreeNode node = new DefaultMutableTreeNode(group);
        group.pushes()
                .forEach(
                        entry ->
                                node.add(
                                        new DefaultMutableTreeNode(
                                                new Row(entry, waiting.stale(entry)))));
        return node;
    }

    /**
     * One push as the tree holds it.
     *
     * @param entry The push.
     * @param stale What its machine does instead of answering, or {@code null}.
     */
    private record Row(Waiting.Entry entry, @Nullable String stale) {}

    /** A group as its label and count, a push as its task, change, age and far-reaching files. */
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
            if (node.getUserObject() instanceof Waiting.MachineGroup machine) {
                setIcon(AllIcons.Nodes.Folder);
                append(machine.machine(), SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES);
                append(
                        "  "
                                + machine.groups().stream()
                                        .mapToInt(group -> group.pushes().size())
                                        .sum(),
                        SimpleTextAttributes.GRAYED_ATTRIBUTES);
            } else if (node.getUserObject() instanceof Waiting.Group group) {
                setIcon(AllIcons.Nodes.Module);
                append(group.label(), SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES);
                append("  " + group.pushes().size(), SimpleTextAttributes.GRAYED_ATTRIBUTES);
            } else if (node.getUserObject() instanceof Row push) {
                final Waiting.Entry entry = push.entry();
                setIcon(AllIcons.Vcs.Branch);
                append(entry.push().name(), SimpleTextAttributes.REGULAR_ATTRIBUTES);
                final List<String> tooltip = new ArrayList<>();
                final String lacking = entry.push().protection().words();
                // After the name, which a row is found by, and before what a narrow tree cuts off.
                if (lacking != null) {
                    append("  ");
                    append(ProtectionMark.IN_A_ROW, ProtectionMark.ATTRIBUTES);
                    tooltip.add(lacking);
                }
                append("  " + entry.push().subject(), SimpleTextAttributes.REGULAR_ATTRIBUTES);
                append("  " + entry.push().waiting(), SimpleTextAttributes.GRAYED_ATTRIBUTES);
                if (push.stale() != null) {
                    append("  " + push.stale(), SimpleTextAttributes.GRAYED_ITALIC_ATTRIBUTES);
                }
                if (entry.farReaching() > 0) {
                    append("  ⚠ " + entry.farReaching(), SimpleTextAttributes.ERROR_ATTRIBUTES);
                    tooltip.add(
                            entry.farReaching()
                                    + " far-reaching file(s): build, CI, hooks or IDE settings");
                }
                setToolTipText(Notices.tooltip(tooltip));
            }
        }
    }
}

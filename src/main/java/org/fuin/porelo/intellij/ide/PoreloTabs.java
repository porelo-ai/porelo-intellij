package org.fuin.porelo.intellij.ide;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentManager;
import javax.swing.JComponent;
import org.jspecify.annotations.Nullable;

/**
 * Opens the tool window "Porelo" at one of its tabs, chosen by the panel the tab holds, never by
 * its title, so neither a new title nor the IDE's language changes which tab is chosen. An
 * end-to-end test chooses a tab by the actions' ids, {@code Porelo.ShowWaiting} and {@code
 * Porelo.ShowHeld}.
 */
public final class PoreloTabs {

    /** The tool window's id, as plugin.xml registers it. */
    static final String TOOL_WINDOW = "Porelo";

    private PoreloTabs() {}

    /**
     * Opens the tool window in a project's window and selects the tab that holds a panel of one
     * class; nothing happens where the project has no such tool window.
     *
     * @param project The project.
     * @param panel The class of the tab's panel.
     */
    static void show(Project project, Class<? extends JComponent> panel) {
        final @Nullable ToolWindow window =
                ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW);
        if (window == null) {
            return;
        }
        // The tabs are made when the tool window first shows, so they are looked for once it does.
        window.activate(() -> select(window.getContentManager(), panel));
    }

    /**
     * Selects the tab that holds a panel of one class.
     *
     * @param tabs The tool window's tabs.
     * @param panel The class of the tab's panel.
     * @return Whether such a tab was there.
     */
    static boolean select(ContentManager tabs, Class<? extends JComponent> panel) {
        for (final Content tab : tabs.getContents()) {
            if (panel.isInstance(tab.getComponent())) {
                tabs.setSelectedContent(tab);
                return true;
            }
        }
        return false;
    }

    /** The action {@code Porelo.ShowWaiting}: the tab of waiting pushes. */
    public static final class ShowWaiting extends Show {
        /** Creates it, as the IDE does from plugin.xml. */
        public ShowWaiting() {
            super(WaitingTree.class);
        }
    }

    /** The action {@code Porelo.ShowHeld}: the tab of held items. */
    public static final class ShowHeld extends Show {
        /** Creates it, as the IDE does from plugin.xml. */
        public ShowHeld() {
            super(HeldPanel.class);
        }
    }

    /** Opens the tool window at one tab, in the project of the window it is invoked in. */
    abstract static class Show extends DumbAwareAction {

        private final Class<? extends JComponent> panel;

        Show(Class<? extends JComponent> panel) {
            this.panel = panel;
        }

        @Override
        public void actionPerformed(AnActionEvent event) {
            final @Nullable Project project = event.getProject();
            if (project != null) {
                show(project, panel);
            }
        }

        @Override
        public void update(AnActionEvent event) {
            event.getPresentation().setEnabled(event.getProject() != null);
        }

        @Override
        public ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.BGT;
        }
    }
}

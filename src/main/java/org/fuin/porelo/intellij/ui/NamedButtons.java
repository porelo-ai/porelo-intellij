package org.fuin.porelo.intellij.ui;

import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.actionSystem.ex.CustomComponentAction;
import com.intellij.openapi.actionSystem.impl.ActionButton;
import com.intellij.openapi.actionSystem.impl.ActionButtonWithText;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.DumbAwareToggleAction;
import javax.swing.Icon;
import javax.swing.JComponent;

/**
 * Toolbar actions whose button carries a fixed name. A toolbar makes its buttons itself and names
 * none of them; an action that makes its own button, as the toolbar would, names it.
 */
public final class NamedButtons {

    private NamedButtons() {}

    /**
     * Returns the button a toolbar makes for an action, named: with its text beside its icon when
     * the action asks for that, else its icon alone.
     *
     * @param action The action.
     * @param presentation Its presentation in the toolbar.
     * @param place The toolbar's place.
     * @param name The button's name.
     * @return The button.
     */
    static JComponent button(
            AnAction action, Presentation presentation, String place, UiNames name) {
        final ActionButton button =
                Boolean.TRUE.equals(presentation.getClientProperty(ActionUtil.SHOW_TEXT_IN_TOOLBAR))
                        ? new ActionButtonWithText(
                                action,
                                presentation,
                                place,
                                ActionToolbar.DEFAULT_MINIMUM_BUTTON_SIZE)
                        : new ActionButton(
                                action,
                                presentation,
                                place,
                                ActionToolbar.DEFAULT_MINIMUM_BUTTON_SIZE);
        return name.on(button);
    }

    /** An action whose toolbar button carries a fixed name. */
    public abstract static class Action extends DumbAwareAction implements CustomComponentAction {

        private final UiNames name;

        /**
         * Creates it.
         *
         * @param name Its button's name.
         * @param text Its text, which is its button's accessible name.
         * @param description What it does, its button's tooltip.
         * @param icon Its icon.
         */
        protected Action(UiNames name, String text, String description, Icon icon) {
            super(text, description, icon);
            this.name = name;
        }

        @Override
        public JComponent createCustomComponent(Presentation presentation, String place) {
            return button(this, presentation, place, name);
        }
    }

    /** A toggle action whose toolbar button carries a fixed name. */
    public abstract static class Toggle extends DumbAwareToggleAction
            implements CustomComponentAction {

        private final UiNames name;

        /**
         * Creates it.
         *
         * @param name Its button's name.
         * @param text Its text, which is its button's accessible name.
         * @param description What it does, its button's tooltip.
         * @param icon Its icon.
         */
        protected Toggle(UiNames name, String text, String description, Icon icon) {
            super(text, description, icon);
            this.name = name;
        }

        @Override
        public JComponent createCustomComponent(Presentation presentation, String place) {
            return button(this, presentation, place, name);
        }
    }
}

package org.fuin.porelo.intellij.review;

import com.intellij.collaboration.ui.codereview.editor.CodeReviewEditorGutterControlsModel;
import com.intellij.collaboration.ui.codereview.editor.CodeReviewEditorModel;
import com.intellij.diff.util.Side;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.ScrollType;
import com.intellij.openapi.editor.markup.GutterIconRenderer;
import com.intellij.openapi.editor.markup.HighlighterLayer;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.ui.JBColor;
import com.intellij.util.ui.GraphicsUtil;
import com.intellij.util.ui.JBUI;
import java.awt.Component;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import javax.swing.Icon;
import kotlin.Pair;
import kotlin.jvm.functions.Function1;
import kotlinx.coroutines.flow.MutableStateFlow;
import kotlinx.coroutines.flow.StateFlow;
import kotlinx.coroutines.flow.StateFlowKt;
import org.jspecify.annotations.Nullable;

/**
 * Draws a diff's {@link Marks} into one of its editors: one side's in a side-by-side viewer, the
 * one editor of a unified viewer. It puts nothing between the lines, so its model of the platform's
 * review editor is an empty one; the platform gives it the lines of each side in the editor.
 */
final class MarksModel implements CodeReviewEditorModel<EditorModel.Inlay> {

    /** Behind the lines pointed out, in the light and the dark theme. */
    static final JBColor POINTED = new JBColor(0xFFE9A8, 0x5A4A1E);

    private static final CodeReviewEditorGutterControlsModel.ControlsState NONE =
            new CodeReviewEditorGutterControlsModel.ControlsState() {
                @Override
                public Set<Integer> getLinesWithComments() {
                    return Set.of();
                }

                @Override
                public boolean isLineCommentable(int line) {
                    return false;
                }
            };

    private final Editor editor;

    private final Function1<? super Pair<? extends Side, Integer>, @Nullable Integer> toEditor;

    private final MutableStateFlow<Collection<EditorModel.Inlay>> inlays =
            StateFlowKt.MutableStateFlow(List.of());

    private final MutableStateFlow<CodeReviewEditorGutterControlsModel.ControlsState> controls =
            StateFlowKt.MutableStateFlow(NONE);

    private final List<RangeHighlighter> drawn = new ArrayList<>();

    private Marks.@Nullable Shown before;

    MarksModel(
            Editor editor,
            Function1<? super Pair<? extends Side, Integer>, @Nullable Integer> toEditor) {
        this.editor = editor;
        this.toEditor = toEditor;
    }

    /** Draws these in place of the ones before, and brings newly pointed out lines into view. */
    void show(Marks.Shown shown) {
        clear();
        if (editor.isDisposed()) {
            return;
        }
        for (final Marks.Mark mark : shown.marks()) {
            final @Nullable Integer line = line(mark.side(), mark.line());
            if (line != null) {
                final RangeHighlighter at =
                        editor.getMarkupModel()
                                .addLineHighlighter(line, HighlighterLayer.LAST, null);
                at.setGutterIconRenderer(new Bubble(mark));
                drawn.add(at);
            }
        }
        final Lines.@Nullable Located pointed = shown.pointed();
        if (pointed != null) {
            final TextAttributes look = new TextAttributes();
            look.setBackgroundColor(POINTED);
            @Nullable Integer first = null;
            for (int at = pointed.range().start; at < pointed.range().end; at++) {
                final @Nullable Integer line = line(pointed.side(), at);
                if (line != null) {
                    first = first == null ? line : first;
                    // Above the diff's own colors, below the person's selection.
                    drawn.add(
                            editor.getMarkupModel()
                                    .addLineHighlighter(
                                            line, HighlighterLayer.SELECTION - 1, look));
                }
            }
            if (first != null && (before == null || !pointed.equals(before.pointed()))) {
                editor.getCaretModel().moveToLogicalPosition(new LogicalPosition(first, 0));
                editor.getScrollingModel().scrollToCaret(ScrollType.CENTER);
            }
        }
        before = shown;
    }

    /** Takes away what was drawn. */
    void clear() {
        drawn.forEach(RangeHighlighter::dispose);
        drawn.clear();
    }

    private @Nullable Integer line(Side side, int line) {
        final @Nullable Integer at = toEditor.invoke(new Pair<>(side, line));
        return at == null || at < 0 || at >= editor.getDocument().getLineCount() ? null : at;
    }

    @Override
    public StateFlow<Collection<EditorModel.Inlay>> getInlays() {
        return inlays;
    }

    @Override
    public StateFlow<CodeReviewEditorGutterControlsModel.ControlsState> getGutterControlsState() {
        return controls;
    }

    @Override
    public void requestNewComment(int line) {
        // No line offers one.
    }

    @Override
    public void toggleComments(int line) {
        // Nothing stands between the lines.
    }

    /** A mark in the gutter: a bubble, with the number beside it when it stands for several. */
    static final class Bubble extends GutterIconRenderer {

        private final Marks.Mark mark;

        Bubble(Marks.Mark mark) {
            this.mark = mark;
        }

        Marks.Mark mark() {
            return mark;
        }

        @Override
        public Icon getIcon() {
            final Icon bubble = icons.CollaborationToolsIcons.Comment;
            return mark.count() == 1 ? bubble : new Counted(bubble, mark.count());
        }

        @Override
        public AnAction getClickAction() {
            return new DumbAwareAction() {
                @Override
                public void actionPerformed(AnActionEvent event) {
                    mark.clicked().run();
                }
            };
        }

        /** The hand cursor over it says that it can be clicked. */
        @Override
        public boolean isNavigateAction() {
            return true;
        }

        // Two marks are never the same one: each is drawn once and carries its own click.
        @Override
        public boolean equals(@Nullable Object other) {
            return this == other;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(this);
        }
    }

    /** An icon with a number at its right. */
    private record Counted(Icon icon, int count) implements Icon {

        private static Font font() {
            return JBUI.Fonts.label(11).asBold();
        }

        @Override
        public void paintIcon(Component on, Graphics graphics, int x, int y) {
            icon.paintIcon(on, graphics, x, y);
            final Graphics2D text = (Graphics2D) graphics.create();
            try {
                GraphicsUtil.setupAntialiasing(text);
                text.setFont(font());
                text.setColor(JBColor.foreground());
                text.drawString(
                        String.valueOf(count),
                        x + icon.getIconWidth() + JBUI.scale(2),
                        y + icon.getIconHeight() - JBUI.scale(4));
            } finally {
                text.dispose();
            }
        }

        @Override
        public int getIconWidth() {
            return icon.getIconWidth()
                    + JBUI.scale(3)
                    + new javax.swing.JLabel()
                            .getFontMetrics(font())
                            .stringWidth(String.valueOf(count));
        }

        @Override
        public int getIconHeight() {
            return icon.getIconHeight();
        }
    }
}

package org.fuin.porelo.intellij.review;

import static org.assertj.core.api.Assertions.assertThat;

import com.intellij.diff.DiffContentFactory;
import com.intellij.diff.DiffManager;
import com.intellij.diff.DiffRequestPanel;
import com.intellij.diff.DiffTool;
import com.intellij.diff.impl.DiffSettingsHolder;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.diff.tools.fragmented.UnifiedDiffTool;
import com.intellij.diff.tools.simple.SimpleDiffTool;
import com.intellij.diff.util.LineRange;
import com.intellij.diff.util.Side;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.CheckedDisposable;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.TextRange;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.FixturesKt;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * A mark or a yellow line at the wrong place has a person decide a comment by code it is not about;
 * one in another tool's diff, or left behind, would do the same there.
 */
@TestApplication
class MarksTest {

    private static final TestFixture<Project> PROJECT =
            FixturesKt.projectFixture(FixturesKt.tempPathFixture(), OpenProjectTask.build(), false);

    private static final String BASE = "one\ntwo\nthree\nfour\n";

    private static final String PUSHED = "one\n2\n3\nfour\n";

    @Test
    @DisplayName(
            "Marks and pointed out lines stand on their own side's lines, side by side and unified, change with what is shown, and leave with the diff")
    void standOnTheirOwnLines() {
        EdtTestUtil.runInEdtAndWait(
                () -> {
                    final CheckedDisposable owner = Disposer.newCheckedDisposable("marks");
                    final List<String> clicked = new ArrayList<>();
                    try {
                        for (final DiffTool tool :
                                List.of(SimpleDiffTool.INSTANCE, UnifiedDiffTool.INSTANCE)) {
                            final String view = tool.getClass().getSimpleName();
                            final int editors = tool == SimpleDiffTool.INSTANCE ? 2 : 1;
                            final Marks marks = new Marks();
                            marks.show(
                                    new Marks.Shown(
                                            List.of(
                                                    mark(Side.LEFT, 1, 1, clicked, "old"),
                                                    mark(Side.RIGHT, 1, 2, clicked, "new")),
                                            at(Side.LEFT, 1, 3)));
                            final DiffRequestPanel panel = panel(owner, tool);
                            panel.setRequest(request(marks));
                            waitFor(view + " follows", () -> marks.following() == editors);

                            assertThat(marked())
                                    .as("the marks in " + view)
                                    .containsExactlyInAnyOrder("two x1", "2 x2");
                            assertThat(pointed())
                                    .as("the lines pointed out in " + view)
                                    .containsExactlyInAnyOrder("two", "three");
                            for (final MarksModel.Bubble bubble : bubbles()) {
                                bubble.getClickAction()
                                        .actionPerformed(
                                                com.intellij.testFramework.TestActionEvent
                                                        .createTestEvent());
                            }
                            assertThat(clicked)
                                    .as("what the marks' clicks ran in " + view)
                                    .containsExactlyInAnyOrder("old", "new");
                            clicked.clear();

                            marks.show(
                                    new Marks.Shown(
                                            List.of(mark(Side.RIGHT, 2, 1, clicked, "new")), null));
                            assertThat(marked()).as("the marks left").containsExactly("3 x1");
                            assertThat(pointed()).as("no lines pointed out").isEmpty();

                            panel.setRequest(request(null));
                            waitFor(view + " let go", () -> marks.following() == 0);
                            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
                            assertThat(marked()).as("marks in another diff").isEmpty();
                            panel.setRequest(null);
                        }
                    } finally {
                        Disposer.dispose(owner);
                    }
                });
    }

    private static Marks.Mark mark(
            Side side, int line, int count, List<String> clicked, String name) {
        return new Marks.Mark(side, line, count, () -> clicked.add(name));
    }

    private static Lines.Located at(Side side, int start, int end) {
        return new Lines.Located(side, new LineRange(start, end));
    }

    private static List<MarksModel.Bubble> bubbles() {
        final List<MarksModel.Bubble> found = new ArrayList<>();
        for (final Editor editor : EditorFactory.getInstance().getAllEditors()) {
            for (final RangeHighlighter each : editor.getMarkupModel().getAllHighlighters()) {
                if (each.getGutterIconRenderer() instanceof MarksModel.Bubble bubble) {
                    found.add(bubble);
                }
            }
        }
        return found;
    }

    /** Each mark by the text of its line and its count. */
    private static List<String> marked() {
        final List<String> found = new ArrayList<>();
        for (final Editor editor : EditorFactory.getInstance().getAllEditors()) {
            for (final RangeHighlighter each : editor.getMarkupModel().getAllHighlighters()) {
                if (each.getGutterIconRenderer() instanceof MarksModel.Bubble bubble) {
                    found.add(text(editor, each) + " x" + bubble.mark().count());
                }
            }
        }
        return found;
    }

    /** The text of each line pointed out. */
    private static List<String> pointed() {
        final List<String> found = new ArrayList<>();
        for (final Editor editor : EditorFactory.getInstance().getAllEditors()) {
            for (final RangeHighlighter each : editor.getMarkupModel().getAllHighlighters()) {
                final var look = each.getTextAttributes(editor.getColorsScheme());
                if (look != null && MarksModel.POINTED.equals(look.getBackgroundColor())) {
                    found.add(text(editor, each));
                }
            }
        }
        return found;
    }

    private static String text(Editor editor, RangeHighlighter at) {
        final Document document = editor.getDocument();
        final int line = document.getLineNumber(at.getStartOffset());
        return document.getText(
                new TextRange(document.getLineStartOffset(line), document.getLineEndOffset(line)));
    }

    private static DiffRequestPanel panel(CheckedDisposable owner, DiffTool tool) {
        // The panel reads the order of the viewers from the settings once, when it is made.
        final DiffSettingsHolder.DiffSettings settings =
                DiffSettingsHolder.DiffSettings.getSettings();
        final List<String> before = settings.getDiffToolsOrder();
        settings.setDiffToolsOrder(List.of(tool.getClass().getCanonicalName()));
        try {
            return DiffManager.getInstance().createRequestPanel(PROJECT.get(), owner, null);
        } finally {
            settings.setDiffToolsOrder(before);
        }
    }

    private static SimpleDiffRequest request(@org.jspecify.annotations.Nullable Marks marks) {
        final SimpleDiffRequest request =
                new SimpleDiffRequest(
                        "A.txt",
                        DiffContentFactory.getInstance().create(BASE),
                        DiffContentFactory.getInstance().create(PUSHED),
                        "left",
                        "right");
        if (marks != null) {
            request.putUserData(Marks.KEY, marks);
        }
        return request;
    }

    private static void waitFor(String what, java.util.function.BooleanSupplier reached) {
        PlatformTestUtil.waitWithEventsDispatching(what, reached::getAsBoolean, 20);
    }
}

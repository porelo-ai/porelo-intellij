package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.markup.GutterIconRenderer;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorProvider;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.CheckedDisposable;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.testFramework.common.ThreadLeakTracker;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.FixturesKt;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.treeStructure.Tree;
import com.intellij.util.ui.UIUtil;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.swing.JComponent;
import javax.swing.tree.TreePath;
import org.fuin.porelo.intellij.gate.HeldFile;
import org.fuin.porelo.intellij.gate.HeldItem;
import org.fuin.porelo.intellij.review.Marks;
import org.fuin.porelo.intellij.ui.UiNames;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Harm: a person decides the comment chosen in the list while the editor area shows the code of
 * another, or a click on a mark selects another comment than the one at its line.
 */
@TestApplication
class HeldCodeEditorTest {

    private static final TestFixture<Project> PROJECT =
            FixturesKt.projectFixture(FixturesKt.tempPathFixture(), OpenProjectTask.build(), false);

    /**
     * The tabs start the IDE's one watch, whose reads run on virtual threads: the JDK's scheduler
     * threads stay for the JVM's life, as they would in the IDE.
     */
    @BeforeAll
    static void virtualThreadsStay() {
        ThreadLeakTracker.longRunningThreadCreated(
                ApplicationManager.getApplication(),
                "MasterPoller",
                "VirtualThread-unblocker",
                "ForkJoinPool-1-");
    }

    @Test
    @DisplayName(
            "Choosing a held comment shows its file in the held code's editor, a mark there selects its comment, and a reply says why there is no code")
    void theListAndTheCodeFollowEachOther() {
        EdtTestUtil.runInEdtAndWait(
                () -> {
                    final Project project = PROJECT.get();
                    final CheckedDisposable parent = Disposer.newCheckedDisposable("held code");
                    final List<FileEditor> tabs = new ArrayList<>();
                    try {
                        final HeldPanel tab =
                                new HeldPanel(
                                        project,
                                        parent,
                                        (machine, item) ->
                                                new HeldFile(
                                                        item.commit(),
                                                        "b".repeat(40),
                                                        whole("one\ngone\nthree\n"),
                                                        whole("one\nthree\nfour\n")),
                                        file -> {
                                            if (tabs.isEmpty()) {
                                                tabs.add(editor(project, file));
                                                Disposer.register(parent, tabs.getFirst());
                                            }
                                        });
                        final HeldItem added = item("1", "comment", at("new", 3));
                        final HeldItem removed = item("2", "comment", at("old", 2));
                        final HeldItem reply = item("3", "reply", null);
                        tab.show(
                                new Held(
                                        Map.of("m", List.of(added, removed, reply)),
                                        Map.of(),
                                        Map.of(),
                                        Map.of()));
                        final Tree tree =
                                Objects.requireNonNull(UIUtil.findComponentOfType(tab, Tree.class));
                        assertThat(tabs).as("editors before a choice").isEmpty();

                        // Rows: the machine, its task, then the items.
                        tree.setSelectionRow(2);
                        waitFor("the marks", () -> marks().size() == 2);

                        final JComponent view = tabs.getFirst().getComponent();
                        assertThat(named(view, UiNames.HELD_CODE_DIFF).isVisible())
                                .as("the code")
                                .isTrue();
                        marks().get("gone").run();
                        assertThat(tree.getSelectionRows())
                                .as("the row a click on the removed line's mark selects")
                                .containsExactly(3);

                        tree.setSelectionRow(4);
                        waitFor("no marks", () -> marks().isEmpty());
                        assertThat(named(view, UiNames.HELD_CODE_DIFF).isVisible())
                                .as("the code beside a reply")
                                .isFalse();
                        for (final UiNames name : UiNames.values()) {
                            if (name.view() == UiNames.View.HELD_CODE) {
                                assertThat(named(view, name))
                                        .as("the control " + name.id())
                                        .isNotNull();
                            }
                        }
                    } finally {
                        Disposer.dispose(parent);
                    }
                });
    }

    @Test
    @DisplayName(
            "A click on a mark selects its comment on the machine shown, though another machine holds the same one and its task is folded")
    void aClickSelectsOnTheMachineShown() {
        EdtTestUtil.runInEdtAndWait(
                () -> {
                    final CheckedDisposable parent = Disposer.newCheckedDisposable("two machines");
                    try {
                        final List<HeldCodeFile> files = new ArrayList<>();
                        final HeldPanel tab =
                                new HeldPanel(
                                        PROJECT.get(),
                                        parent,
                                        (machine, item) ->
                                                new HeldFile(
                                                        item.commit(),
                                                        null,
                                                        null,
                                                        whole("one\ntwo\nthree\n")),
                                        files::add);
                        final List<HeldItem> same =
                                List.of(
                                        item("1", "comment", at("new", 1)),
                                        item("2", "comment", at("new", 2)));
                        tab.show(
                                new Held(
                                        Map.of("m", same, "n", same),
                                        Map.of(),
                                        Map.of(),
                                        Map.of()));
                        final Tree tree =
                                Objects.requireNonNull(UIUtil.findComponentOfType(tab, Tree.class));
                        // Rows of each machine: itself, its task, its two items; the second's
                        // first.
                        tree.setSelectionRow(6);
                        final String second = machineOf(tree);
                        final HeldCode code = files.getFirst().code();
                        final List<Marks.Mark> marks = new ArrayList<>();
                        code.marks()
                                .follow(
                                        shown -> {
                                            marks.clear();
                                            marks.addAll(shown.marks());
                                        });
                        waitFor("the marks", () -> marks.size() == 2);
                        final TreePath task =
                                Objects.requireNonNull(tree.getSelectionPath()).getParentPath();
                        tree.collapsePath(task);

                        marks.get(1).clicked().run();

                        assertThat(machineOf(tree)).as("the machine selected").isEqualTo(second);
                        assertThat(tree.getSelectionRows())
                                .as("the row of its second comment")
                                .containsExactly(7);
                    } finally {
                        Disposer.dispose(parent);
                    }
                });
    }

    @Test
    @DisplayName(
            "A click on the row still chosen opens the closed tab again, a click elsewhere does not")
    void aClickOnTheChosenRowOpensTheTabAgain() {
        EdtTestUtil.runInEdtAndWait(
                () -> {
                    final CheckedDisposable parent = Disposer.newCheckedDisposable("closed tab");
                    try {
                        final List<HeldCodeFile> opened = new ArrayList<>();
                        final HeldPanel tab =
                                new HeldPanel(
                                        PROJECT.get(),
                                        parent,
                                        (machine, item) -> {
                                            throw new IllegalStateException("no daemon");
                                        },
                                        opened::add);
                        tab.show(
                                new Held(
                                        Map.of("m", List.of(item("1", "comment", at("new", 1)))),
                                        Map.of(),
                                        Map.of(),
                                        Map.of()));
                        final Tree tree =
                                Objects.requireNonNull(UIUtil.findComponentOfType(tab, Tree.class));
                        tree.setSize(tree.getPreferredSize());
                        tree.setSelectionRow(2);
                        assertThat(opened).as("openings by the choice").hasSize(1);

                        click(tree, 1);
                        assertThat(opened).as("openings by a click on the task").hasSize(1);
                        click(tree, 2);
                        assertThat(opened).as("openings by a click on the chosen row").hasSize(2);
                    } finally {
                        Disposer.dispose(parent);
                    }
                });
    }

    /** A click alone, without the press that would choose the row. */
    private static void click(Tree tree, int row) {
        final Rectangle at = Objects.requireNonNull(tree.getRowBounds(row));
        tree.dispatchEvent(
                new MouseEvent(
                        tree,
                        MouseEvent.MOUSE_CLICKED,
                        0,
                        0,
                        at.x + at.width / 2,
                        at.y + at.height / 2,
                        1,
                        false,
                        MouseEvent.BUTTON1));
    }

    private static String machineOf(Tree tree) {
        return Objects.requireNonNull(tree.getSelectionPath()).getPathComponent(1).toString();
    }

    /** What a click on each mark does, by the text of the mark's line. */
    private static Map<String, Runnable> marks() {
        final Map<String, Runnable> found = new java.util.HashMap<>();
        for (final Editor editor : EditorFactory.getInstance().getAllEditors()) {
            for (final RangeHighlighter each : editor.getMarkupModel().getAllHighlighters()) {
                final @Nullable GutterIconRenderer mark = each.getGutterIconRenderer();
                if (mark != null
                        && mark.getClass()
                                .getName()
                                .startsWith("org.fuin.porelo.intellij.review.MarksModel")) {
                    final var document = editor.getDocument();
                    final int line = document.getLineNumber(each.getStartOffset());
                    found.put(
                            document.getText()
                                    .substring(
                                            document.getLineStartOffset(line),
                                            document.getLineEndOffset(line)),
                            () ->
                                    Objects.requireNonNull(mark.getClickAction())
                                            .actionPerformed(TestActionEvent.createTestEvent()));
                }
            }
        }
        return found;
    }

    /** The editor the plugin registers for the file, as the IDE makes it for a tab. */
    private static FileEditor editor(Project project, HeldCodeFile file) {
        final List<FileEditorProvider> registered =
                FileEditorProvider.EP_FILE_EDITOR_PROVIDER.getExtensionList().stream()
                        .filter(HeldCodeEditorProvider.class::isInstance)
                        .toList();
        assertThat(registered).as("the registered provider").hasSize(1);
        assertThat(registered.getFirst().accept(project, file)).as("it takes the file").isTrue();
        return registered.getFirst().createEditor(project, file);
    }

    private static JComponent named(JComponent root, UiNames name) {
        final List<JComponent> found = new ArrayList<>();
        for (final JComponent each : UIUtil.findComponentsOfType(root, JComponent.class)) {
            if (name.id().equals(each.getName())) {
                found.add(each);
            }
        }
        assertThat(found).as("components named " + name.id()).hasSize(1);
        return found.getFirst();
    }

    private static void waitFor(String what, java.util.function.BooleanSupplier reached) {
        PlatformTestUtil.waitWithEventsDispatching(what, reached::getAsBoolean, 20);
    }

    private static HeldFile.Content whole(String text) {
        return new HeldFile.Content.Whole(text.getBytes(StandardCharsets.UTF_8));
    }

    private static HeldItem.Anchor at(String side, int line) {
        return new HeldItem.Anchor("a/A.txt", side, line, line);
    }

    private static HeldItem item(String id, String operation, HeldItem.@Nullable Anchor anchor) {
        return new HeldItem(
                id,
                "a",
                "p",
                HeldItem.Direction.OUTGOING,
                "p",
                operation,
                anchor,
                anchor == null ? "4021" : null,
                null,
                "c".repeat(40),
                "text of " + id,
                "d" + id,
                null,
                "2026-11-25T11:30:00Z",
                1,
                null,
                false,
                null);
    }
}

package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.Toggleable;
import com.intellij.openapi.actionSystem.impl.ActionButton;
import com.intellij.openapi.actionSystem.impl.ActionButtonWithText;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.CheckedDisposable;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ChangesUtil;
import com.intellij.openapi.vcs.changes.ui.ChangesTree;
import com.intellij.openapi.vcs.changes.ui.VcsTreeModelData;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.common.ThreadLeakTracker;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.FixturesKt;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentFactory;
import com.intellij.ui.content.ContentManager;
import com.intellij.ui.treeStructure.Tree;
import com.intellij.util.ui.JBUI;
import java.awt.Component;
import java.awt.Container;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.accessibility.AccessibleContext;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.text.JTextComponent;
import org.fuin.porelo.intellij.cache.Changes;
import org.fuin.porelo.intellij.gate.HeldItem;
import org.fuin.porelo.intellij.gate.PendingPush;
import org.fuin.porelo.intellij.gate.Review;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.sarif.Note;
import org.fuin.porelo.intellij.ui.UiNames;
import org.fuin.porelo.intellij.usecase.ReadReview;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * An end-to-end test finds the plugin's controls by the names {@link UiNames} lists: a view that
 * lost one leaves the test nothing to find, and a name that stands twice where it should stand once
 * makes it act on the wrong control.
 */
@TestApplication
class UiNamesInViewsTest {

    /** A review's diff and changes tree read the project's file statuses. */
    private static final TestFixture<Project> PROJECT =
            FixturesKt.projectFixture(FixturesKt.tempPathFixture(), OpenProjectTask.build(), false);

    private static final Machine MACHINE = new Machine("m", Path.of("/m.sock").toAbsolutePath());

    private static final Waiting.Entry ENTRY =
            new Waiting.Entry(
                    MACHINE,
                    "p",
                    "r",
                    "/m",
                    new PendingPush(
                            "app",
                            "0123456789abcdef0123456789abcdef01234567",
                            "Fix the login",
                            "w",
                            "at",
                            "f",
                            null),
                    0);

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
    @DisplayName("The tab of waiting pushes carries each of its names once")
    void theWaitingTabCarriesItsNames() {
        EdtTestUtil.runInEdtAndWait(
                () -> {
                    final CheckedDisposable parent = Disposer.newCheckedDisposable("waiting");
                    try {
                        final WaitingTree tab = new WaitingTree(PROJECT.get(), parent);
                        showToolbars(tab, UiNames.WAITING_READ_AGAIN, UiNames.WAITING_BY_MACHINE);

                        assertNames(UiNames.View.WAITING, List.of(names(tab)));
                        assertReadable(tab, UiNames.WAITING_TREE, UiNames.WAITING_STATE);
                        assertThat(
                                        named(tab, UiNames.WAITING_BY_MACHINE, ActionButton.class)
                                                .getAction())
                                .as("the action behind Group by Machine, a toggle")
                                .isInstanceOf(Toggleable.class);
                    } finally {
                        Disposer.dispose(parent);
                    }
                });
    }

    @Test
    @DisplayName(
            "The tab of held items carries each of its names, a held item's decision buttons with"
                    + " the item they decide")
    void theHeldTabCarriesItsNames() {
        EdtTestUtil.runInEdtAndWait(
                () -> {
                    final CheckedDisposable parent = Disposer.newCheckedDisposable("held");
                    try {
                        final HeldPanel tab = heldPanel(parent);
                        showToolbars(tab, UiNames.HELD_READ_AGAIN);
                        tab.show(
                                new Held(
                                        Map.of(
                                                "m",
                                                List.of(
                                                        item("1", HeldItem.Direction.OUTGOING),
                                                        item("2", HeldItem.Direction.INCOMING))),
                                        Map.of(),
                                        Map.of(),
                                        Map.of()));
                        final Tree tree = named(tab, UiNames.HELD_TREE, Tree.class);
                        PlatformTestUtil.waitWithEventsDispatching(
                                "the held tree expanded", () -> tree.getRowCount() == 4, 20);
                        final List<Map<String, Long>> seen = new ArrayList<>();
                        // Rows: the machine, its task, then the two items.
                        for (final int row : new int[] {2, 3}) {
                            tree.setSelectionRow(row);
                            seen.add(names(tab));
                        }
                        // The comment that goes out, while its text is changed.
                        tree.setSelectionRow(2);
                        named(tab, UiNames.HELD_EDIT, JButton.class).doClick();
                        seen.add(names(tab));

                        assertNames(UiNames.View.HELD, seen);
                        assertThat(seen.get(0).keySet())
                                .as("the decisions offered for an outgoing item")
                                .contains(UiNames.HELD_RELEASE.id(), UiNames.HELD_REFUSE.id())
                                .doesNotContain(UiNames.HELD_PASS.id(), UiNames.HELD_DISMISS.id());
                        assertThat(seen.get(1).keySet())
                                .as("the decisions offered for an incoming item")
                                .contains(UiNames.HELD_PASS.id(), UiNames.HELD_DISMISS.id())
                                .doesNotContain(
                                        UiNames.HELD_RELEASE.id(), UiNames.HELD_REFUSE.id());
                        assertReadable(
                                tab,
                                UiNames.HELD_TREE,
                                UiNames.HELD_FACTS,
                                UiNames.HELD_TEXT,
                                UiNames.HELD_REPLACES,
                                UiNames.HELD_SUGGESTION,
                                UiNames.HELD_STATE);
                    } finally {
                        Disposer.dispose(parent);
                    }
                });
    }

    @Test
    @DisplayName(
            "While a held comment's text is changed only Save and Cancel act, a refresh keeps the"
                    + " typed text, and an item held no longer ends it with words")
    void aRefreshKeepsTheTypedText() {
        final HeldItem comment = item("1", HeldItem.Direction.OUTGOING);
        EdtTestUtil.runInEdtAndWait(
                () -> {
                    final CheckedDisposable parent = Disposer.newCheckedDisposable("edited");
                    try {
                        final HeldPanel tab = heldPanel(parent);
                        tab.show(held(comment));
                        final Tree tree = named(tab, UiNames.HELD_TREE, Tree.class);
                        PlatformTestUtil.waitWithEventsDispatching(
                                "the held tree expanded", () -> tree.getRowCount() == 3, 20);
                        tree.setSelectionRow(2);
                        final JTextComponent text =
                                named(tab, UiNames.HELD_TEXT, JTextComponent.class);
                        assertThat(text.isEditable()).as("the text before Edit").isFalse();

                        named(tab, UiNames.HELD_EDIT, JButton.class).doClick();
                        text.setText("my words");
                        tab.show(held(comment, item("2", HeldItem.Direction.INCOMING)));

                        assertThat(text.isEditable()).as("the text while it is changed").isTrue();
                        assertThat(text.getText()).as("the typed text").isEqualTo("my words");
                        assertThat(tree.isEnabled()).as("the list meanwhile").isFalse();
                        assertThat(named(tab, UiNames.HELD_RELEASE, JButton.class).isEnabled())
                                .as("Release, which would send the text held now")
                                .isFalse();
                        assertThat(named(tab, UiNames.HELD_SAVE, JButton.class).isEnabled())
                                .as("Save")
                                .isTrue();

                        tab.show(held(item("2", HeldItem.Direction.INCOMING)));

                        assertThat(text.isEditable()).as("the text of an item gone").isFalse();
                        assertThat(tree.isEnabled()).as("the list again").isTrue();
                        assertThat(named(tab, UiNames.HELD_STATE, JTextComponent.class).getText())
                                .as("what is said")
                                .contains("Item 1 is no longer held", "not saved");
                    } finally {
                        Disposer.dispose(parent);
                    }
                });
    }

    @Test
    @DisplayName(
            "An item shown whose release turned out unknown loses Release and Edit at once, though"
                    + " its text is the same")
    void aRefreshTakesTheSecondReleaseAway() {
        final HeldItem comment = item("1", HeldItem.Direction.OUTGOING);
        EdtTestUtil.runInEdtAndWait(
                () -> {
                    final CheckedDisposable parent = Disposer.newCheckedDisposable("undelivered");
                    try {
                        final HeldPanel tab = heldPanel(parent);
                        tab.show(held(undelivered(comment, "refused", "NotInProfile")));
                        final Tree tree = named(tab, UiNames.HELD_TREE, Tree.class);
                        PlatformTestUtil.waitWithEventsDispatching(
                                "the held tree expanded", () -> tree.getRowCount() == 3, 20);
                        tree.setSelectionRow(2);
                        assertThat(names(tab).keySet())
                                .as("the buttons of an item that was not written")
                                .contains(
                                        UiNames.HELD_RELEASE.id(),
                                        UiNames.HELD_REFUSE.id(),
                                        UiNames.HELD_EDIT.id());

                        tab.show(held(undelivered(comment, "unknown", null)));

                        assertThat(names(tab).keySet())
                                .as("the buttons once it may stand at the forge")
                                .contains(UiNames.HELD_REFUSE.id())
                                .doesNotContain(UiNames.HELD_RELEASE.id(), UiNames.HELD_EDIT.id());
                    } finally {
                        Disposer.dispose(parent);
                    }
                });
    }

    private static HeldItem undelivered(HeldItem item, String outcome, @Nullable String reason) {
        return new HeldItem(
                item.id(),
                item.task(),
                item.place(),
                item.direction(),
                item.destination(),
                item.operation(),
                item.anchor(),
                item.thread(),
                item.suggestion(),
                item.commit(),
                item.text(),
                item.digest(),
                item.from(),
                item.at(),
                item.run(),
                item.mark(),
                item.edited(),
                new HeldItem.Undelivered(outcome, reason));
    }

    /** The panel without a daemon to read a comment's file from, and without its editor tab. */
    private static HeldPanel heldPanel(CheckedDisposable parent) {
        return new HeldPanel(
                PROJECT.get(),
                parent,
                (machine, item) -> {
                    throw new IllegalStateException("no daemon");
                },
                file -> {});
    }

    private static Held held(HeldItem... items) {
        return new Held(Map.of("m", List.of(items)), Map.of(), Map.of(), Map.of());
    }

    @Test
    @DisplayName(
            "A review carries each of its names, its warnings and threads not at a line included,"
                    + " and each note of a thread its names")
    void aReviewCarriesItsNames() {
        EdtTestUtil.runInEdtAndWait(
                () -> {
                    final Project project = PROJECT.get();
                    final ReviewEditor review =
                            new ReviewEditor(
                                    project,
                                    new ReviewFile(
                                            ENTRY,
                                            read("A.txt"),
                                            List.of(
                                                    new IntoProjects.Target(
                                                            project,
                                                            new OpenProjects.Match(
                                                                    "p",
                                                                    Path.of("/p").toAbsolutePath(),
                                                                    "u")))));
                    try {
                        final JComponent view = review.getComponent();
                        showToolbars(
                                view,
                                UiNames.REVIEW_APPROVE,
                                UiNames.REVIEW_REJECT,
                                UiNames.REVIEW_FETCH_INTO,
                                UiNames.REVIEW_READ_AGAIN);

                        assertNames(UiNames.View.REVIEW, List.of(names(view)));
                        assertNames(UiNames.View.THREAD, List.of(names(view)));
                        assertReadable(view, UiNames.REVIEW_FILES);
                        // The two decisions are read beside their icons; the other buttons are
                        // icons.
                        named(view, UiNames.REVIEW_APPROVE, ActionButtonWithText.class);
                        named(view, UiNames.REVIEW_REJECT, ActionButtonWithText.class);
                        assertThat(named(view, UiNames.REVIEW_READ_AGAIN, ActionButton.class))
                                .as("Read Again, an icon alone")
                                .isNotInstanceOf(ActionButtonWithText.class);
                    } finally {
                        Disposer.dispose(review);
                    }
                });
    }

    @Test
    @DisplayName("A review opens with its first file selected, however often one is opened")
    void aReviewOpensWithItsFirstFileSelected() {
        EdtTestUtil.runInEdtAndWait(
                () -> {
                    for (int opening = 1; opening <= 100; opening++) {
                        final ReviewEditor review = review(read("A.txt"));
                        try {
                            final ChangesTree files =
                                    named(
                                            review.getComponent(),
                                            UiNames.REVIEW_FILES,
                                            ChangesTree.class);
                            PlatformTestUtil.waitWithEventsDispatching(
                                    "opening " + opening + ": the first file selected",
                                    () -> selected(files).equals(List.of("A.txt")),
                                    10);
                            // A second build of the tree may still come and must not drop it.
                            final long until = System.nanoTime() + 50_000_000;
                            PlatformTestUtil.waitWithEventsDispatching(
                                    "the builds of the tree done",
                                    () -> System.nanoTime() > until,
                                    10);
                            assertThat(selected(files))
                                    .as("opening " + opening + ": still selected")
                                    .containsExactly("A.txt");
                        } finally {
                            Disposer.dispose(review);
                        }
                    }
                });
    }

    @Test
    @DisplayName("A file the person selected stays selected when the tree is built anew")
    void aSelectedFileStaysSelected() {
        EdtTestUtil.runInEdtAndWait(
                () -> {
                    final ReviewEditor review = review(read("A.txt", "B.txt"));
                    try {
                        final ChangesTree files =
                                named(
                                        review.getComponent(),
                                        UiNames.REVIEW_FILES,
                                        ChangesTree.class);
                        PlatformTestUtil.waitWithEventsDispatching(
                                "the first file selected",
                                () -> selected(files).equals(List.of("A.txt")),
                                10);
                        files.setSelectedChanges(
                                VcsTreeModelData.all(files).userObjects(Change.class).stream()
                                        .filter(change -> name(change).equals("B.txt"))
                                        .toList());
                        final Object before = files.getModel();
                        files.rebuildTree();
                        PlatformTestUtil.waitWithEventsDispatching(
                                "the tree built anew", () -> files.getModel() != before, 10);
                        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();

                        assertThat(selected(files))
                                .as("the file selected once the tree was built anew")
                                .containsExactly("B.txt");
                    } finally {
                        Disposer.dispose(review);
                    }
                });
    }

    private static ReviewEditor review(ReadReview.Read read) {
        return new ReviewEditor(PROJECT.get(), new ReviewFile(ENTRY, read, List.of()));
    }

    private static List<String> selected(ChangesTree files) {
        return files.isSelectionEmpty()
                ? List.of()
                : VcsTreeModelData.selected(files).userObjects(Change.class).stream()
                        .map(UiNamesInViewsTest::name)
                        .toList();
    }

    private static String name(Change change) {
        return ChangesUtil.getFilePath(change).getName();
    }

    @Test
    @DisplayName(
            "Each question before a decision carries the names of its question, field and buttons,"
                    + " and shows a question that starts with <html> as text")
    void theQuestionsCarryTheirNames() {
        final Map<Ask.Kind, UiNames.View> views =
                Map.of(
                        Ask.Kind.APPROVE, UiNames.View.APPROVE,
                        Ask.Kind.APPROVE_NO_BRANCH, UiNames.View.APPROVE_NO_BRANCH,
                        Ask.Kind.REJECT, UiNames.View.REJECT,
                        Ask.Kind.APPROVE_UNREAD, UiNames.View.APPROVE_UNREAD);
        final String question = "<html><img src=\"http://192.0.2.1/seen.png\">";
        EdtTestUtil.runInEdtAndWait(
                () -> {
                    for (final Map.Entry<Ask.Kind, UiNames.View> kind : views.entrySet()) {
                        final String offered =
                                kind.getKey() == Ask.Kind.APPROVE ? "porelo/app" : "";
                        final Ask ask = Ask.of(PROJECT.get(), kind.getKey(), question, offered);
                        try {
                            // A headless test has no window, so no root or content pane: the
                            // dialog's question and field, and the buttons init() made, are read
                            // where the window would show them.
                            final JButton ok = ask.okButton();
                            final JButton cancel = ask.cancelButton();
                            assertThat(ok).as("the OK button of " + kind.getKey()).isNotNull();
                            assertThat(cancel)
                                    .as("the Cancel button of " + kind.getKey())
                                    .isNotNull();
                            final JPanel dialog = new JPanel();
                            dialog.add(ask.createCenterPanel());
                            dialog.add(ok);
                            dialog.add(cancel);

                            assertNames(kind.getValue(), List.of(names(dialog)));
                            final JTextComponent words =
                                    named(
                                            dialog,
                                            Arrays.stream(UiNames.values())
                                                    .filter(n -> n.view() == kind.getValue())
                                                    .filter(n -> n.id().endsWith(".question"))
                                                    .findFirst()
                                                    .orElseThrow(),
                                            JTextComponent.class);
                            // A text area shows any text as it is; a label would read <html>.
                            assertThat(words)
                                    .as("the question's component, " + kind.getKey())
                                    .isInstanceOf(JTextArea.class);
                            assertThat(words.getText())
                                    .as("the question of " + kind.getKey())
                                    .isEqualTo(question);
                            assertThat(ask.getTitle())
                                    .as("the title of " + kind.getKey())
                                    .isEqualTo(
                                            switch (kind.getKey()) {
                                                case APPROVE -> "Approve";
                                                case APPROVE_NO_BRANCH -> "Approve";
                                                case REJECT -> "Reject";
                                                case APPROVE_UNREAD -> "Approve Unread Threads";
                                            });
                            if (kind.getKey() == Ask.Kind.APPROVE_UNREAD) {
                                assertThat(List.of(ok.getText(), cancel.getText()))
                                        .as("the buttons of the unread question")
                                        .containsExactly("Yes", "No");
                                assertThat(ask.getPreferredFocusedComponent())
                                        .as("the focus of the unread question, its default button")
                                        .isNull();
                                assertThat(
                                                all(dialog).stream()
                                                        .filter(JLabel.class::isInstance)
                                                        .map(JLabel.class::cast)
                                                        .map(JLabel::getIcon)
                                                        .filter(icon -> icon != null)
                                                        .count())
                                        .as("the warning icon of the unread question")
                                        .isEqualTo(1L);
                            } else if (kind.getKey() == Ask.Kind.APPROVE_NO_BRANCH) {
                                assertThat(ok.getText())
                                        .as("the button that approves")
                                        .isEqualTo("Approve");
                                assertThat(ask.getPreferredFocusedComponent())
                                        .as("the focus of a question without a field")
                                        .isNull();
                            } else {
                                final UiNames fieldName =
                                        kind.getKey() == Ask.Kind.APPROVE
                                                ? UiNames.APPROVE_BRANCH
                                                : UiNames.REJECT_REASON;
                                final JTextField field = named(dialog, fieldName, JTextField.class);
                                assertThat(field.getText())
                                        .as("what the field offers, " + kind.getKey())
                                        .isEqualTo(offered);
                                assertThat(ask.getPreferredFocusedComponent())
                                        .as("the focus of " + kind.getKey())
                                        .isSameAs(field);
                                assertReadable(dialog, fieldName);
                            }
                        } finally {
                            Disposer.dispose(ask.getDisposable());
                        }
                    }
                });
    }

    @Test
    @DisplayName(
            "A question with a long subject breaks into lines instead of widening the dialog past"
                    + " the screen")
    void aLongQuestionWraps() {
        final String question = "Forward " + "a long subject an agent wrote ".repeat(20);
        EdtTestUtil.runInEdtAndWait(
                () -> {
                    final Ask ask = Ask.of(PROJECT.get(), Ask.Kind.APPROVE, question, "porelo/app");
                    try {
                        final JComponent center = ask.createCenterPanel();
                        assertThat(center.getPreferredSize().width)
                                .as("the question's width, in pixels")
                                .isLessThan(JBUI.scale(700));
                        assertThat(center.getPreferredSize().height)
                                .as("the question's height, more than one line")
                                .isGreaterThan(
                                        3 * center.getFontMetrics(center.getFont()).getHeight());
                    } finally {
                        Disposer.dispose(ask.getDisposable());
                    }
                });
    }

    @Test
    @DisplayName("A tab is chosen by the panel it holds, whatever its title says")
    void aTabIsChosenByItsPanel() {
        EdtTestUtil.runInEdtAndWait(
                () -> {
                    final Project project = PROJECT.get();
                    final CheckedDisposable parent = Disposer.newCheckedDisposable("tabs");
                    try {
                        final ContentManager tabs =
                                ContentFactory.getInstance().createContentManager(true, project);
                        Disposer.register(parent, tabs);
                        // Titles that say the other tab's name: a choice by title picks the wrong
                        // one.
                        final Content waiting =
                                ContentFactory.getInstance().createContent(null, "Held", false);
                        waiting.setComponent(new WaitingTree(project, parent));
                        tabs.addContent(waiting);
                        final Content held =
                                ContentFactory.getInstance().createContent(null, "Waiting", false);
                        held.setComponent(heldPanel(parent));
                        tabs.addContent(held);

                        assertThat(PoreloTabs.select(tabs, HeldPanel.class))
                                .as("whether the held tab was found")
                                .isTrue();
                        assertThat(tabs.getSelectedContent())
                                .as("the tab chosen for held items")
                                .isSameAs(held);
                        assertThat(PoreloTabs.select(tabs, WaitingTree.class))
                                .as("whether the waiting tab was found")
                                .isTrue();
                        assertThat(tabs.getSelectedContent())
                                .as("the tab chosen for waiting pushes")
                                .isSameAs(waiting);
                    } finally {
                        Disposer.dispose(parent);
                    }
                });
    }

    /**
     * Asserts that every name of a view stands in it: a single one exactly once in each state it
     * shows, a repeating one at least once in one of them, and no other name of the view stands
     * there.
     */
    private static void assertNames(UiNames.View view, List<Map<String, Long>> states) {
        final Set<UiNames> ofView = EnumSet.noneOf(UiNames.class);
        Arrays.stream(UiNames.values()).filter(n -> n.view() == view).forEach(ofView::add);
        for (final UiNames name : ofView) {
            if (name.repeats()) {
                assertThat(states)
                        .as("the states of " + view + " in which " + name.id() + " stands")
                        .anyMatch(state -> state.getOrDefault(name.id(), 0L) > 0);
            } else {
                assertThat(states)
                        .extracting(state -> state.getOrDefault(name.id(), 0L))
                        .as("how often " + name.id() + " stands in each state of " + view)
                        .containsOnly(1L);
            }
        }
    }

    /**
     * Asserts that the controls named carry an accessible name in words, and that no accessible
     * name in the view is a fixed name: screen readers read words.
     */
    private static void assertReadable(Component root, UiNames... worded) {
        for (final UiNames name : worded) {
            assertThat(
                            named(root, name, JComponent.class)
                                    .getAccessibleContext()
                                    .getAccessibleName())
                    .as("the accessible name of " + name.id())
                    .isNotBlank()
                    .doesNotStartWith("porelo.");
        }
        final List<String> fixed =
                all(root).stream()
                        .map(Component::getAccessibleContext)
                        .filter(context -> context != null)
                        .map(AccessibleContext::getAccessibleName)
                        .filter(name -> name != null && name.startsWith("porelo."))
                        .toList();
        assertThat(fixed).as("accessible names that are fixed names").isEmpty();
    }

    /** Makes every toolbar in a view build its buttons, and waits for the named ones. */
    private static void showToolbars(Component root, UiNames... buttons) {
        all(root).stream()
                .filter(ActionToolbar.class::isInstance)
                .map(ActionToolbar.class::cast)
                .forEach(ActionToolbar::updateActionsAsync);
        PlatformTestUtil.waitWithEventsDispatching(
                "the toolbar buttons " + Arrays.toString(buttons),
                () -> Arrays.stream(buttons).allMatch(b -> names(root).containsKey(b.id())),
                20);
    }

    private static Map<String, Long> names(Component root) {
        return all(root).stream()
                .map(Component::getName)
                .filter(name -> name != null && name.startsWith("porelo."))
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
    }

    private static <T> T named(Component root, UiNames name, Class<T> type) {
        return all(root).stream()
                .filter(c -> name.id().equals(c.getName()))
                .filter(type::isInstance)
                .map(type::cast)
                .findFirst()
                .orElseThrow(() -> new AssertionError(name.id() + " is not in the view"));
    }

    private static List<Component> all(Component root) {
        final List<Component> found = new ArrayList<>();
        found.add(root);
        if (root instanceof Container container) {
            for (final Component child : container.getComponents()) {
                found.addAll(all(child));
            }
        }
        return found;
    }

    private static HeldItem item(String id, HeldItem.Direction direction) {
        return new HeldItem(
                id,
                "a",
                "p",
                direction,
                "p",
                "comment",
                new HeldItem.Anchor("build.gradle.kts", "old", 7, 7),
                null,
                "replacement",
                "c",
                "text of " + id,
                "d" + id,
                null,
                "2026-11-25T11:30:00Z",
                1,
                null,
                false,
                null);
    }

    /** A push whose threads could not all be read, with one thread at no line. */
    private static ReadReview.Read read(String... paths) {
        final List<Changes.Change> changes =
                Stream.of(paths)
                        .map(path -> new Changes.Change("M", path, "100644", "100644"))
                        .toList();
        final Note note =
                new Note(
                        "g",
                        "review",
                        "none",
                        "On a line that is gone",
                        new Note.Anchor("line", "A.txt", "new", new Note.Region(9, 9)),
                        new Note.Threading("t", null, "open"),
                        new Note.Origin("task", null, "task t", true),
                        false,
                        null);
        return new ReadReview.Read(
                new Review("", "", List.of(), "Fix the login"),
                new Changes("main", "base0123456789", "0123456789abcdef", changes),
                changes.stream()
                        .map(
                                change ->
                                        new ReadReview.Side(
                                                change,
                                                null,
                                                "one\n".getBytes(StandardCharsets.UTF_8),
                                                "two\n".getBytes(StandardCharsets.UTF_8)))
                        .toList(),
                new ReadReview.Placed(
                        Map.of(),
                        List.of(
                                new ReadReview.Discussion(
                                        "t", List.of(note), "A.txt", null, "line 9 is gone"))),
                "the threads' page could not be read");
    }
}

package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.FixturesKt;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.SimpleColoredComponent;
import com.intellij.util.ui.UIUtil;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTree;
import org.fuin.porelo.intellij.gate.GateException;
import org.fuin.porelo.intellij.gate.HeldItem;
import org.fuin.porelo.intellij.gate.PendingPush;
import org.fuin.porelo.intellij.gate.Protection;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.machine.Machines;
import org.fuin.porelo.intellij.ui.UiNames;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * A row of either tab marks work of a task that lacked a protection and names it in its tooltip.
 * Harm: a person opens and decides work whose row looked like any other.
 */
@TestApplication
class ProtectionInRowsTest {

    private static final TestFixture<Project> PROJECT =
            FixturesKt.projectFixture(FixturesKt.tempPathFixture(), OpenProjectTask.build(), false);

    private static final String MARK = "  ⚠ weaker protection";

    private static final List<Protection> TASKS =
            List.of(
                    new Protection("standard", List.of(), false),
                    new Protection("gvisor", List.of("security_label"), false),
                    new Protection("later", List.of("credentials_outside", "gate"), true),
                    Protection.UNKNOWN,
                    new Protection("<b>x</b>", List.of("moat"), true),
                    new Protection("standard", List.of(), false));

    private static final List<String> TOOLTIPS =
            java.util.Arrays.asList(
                    null,
                    null,
                    "<html>Weaker protection under later: A real credential may be inside a"
                            + " task&#39;s<br>container. A task&#39;s work cannot be held at the git"
                            + " gate for a person.</html>",
                    "<html>Its runtime is not known, so no protection is certain.</html>",
                    "<html>Weaker protection under &lt;b&gt;x&lt;/b&gt;: moat</html>",
                    null);

    /** One row as a person sees it. */
    private record Row(String text, @Nullable String tooltip) {}

    @Test
    @DisplayName(
            "A waiting push's row starts with its name and carries the mark after it, with the full words in its tooltip")
    void aWaitingPushesRowIsMarked() {
        final List<Waiting.Entry> entries = new ArrayList<>();
        for (int at = 0; at < TASKS.size(); at++) {
            entries.add(push("push-" + at, TASKS.get(at), 0));
        }
        entries.add(push("push-far", TASKS.get(3), 2));

        EdtTestUtil.runInEdtAndWait(
                () -> {
                    final WaitingTree tab = new WaitingTree(PROJECT.get());
                    tab.show(
                            Snapshot.NONE
                                    .listed(
                                            new Machines.Listed(
                                                    List.of(entries.getFirst().machine()),
                                                    List.of()))
                                    .with("m", new Waiting(entries, List.of(), Set.of("m"))));
                    // The first row is the repository.
                    final List<Row> rows = rows(tab, 1, 2);
                    for (int at = 0; at < TASKS.size(); at++) {
                        final String mark = TOOLTIPS.get(at) == null ? "" : MARK;
                        assertThat(rows.get(at).text())
                                .as("the row of %s", TASKS.get(at))
                                .startsWith("push-" + at + mark + "  Fix it");
                        assertThat(rows.get(at).tooltip()).isEqualTo(TOOLTIPS.get(at));
                    }
                    assertThat(rows.get(TASKS.size()).tooltip())
                            .as("the tooltip of a push that is far-reaching too")
                            .contains("no protection is certain.<br>2 far-reaching");
                    assertThat(rows(tab, 0, 1).getFirst().tooltip())
                            .as("the tooltip of the repository's row, drawn after a marked push")
                            .isNull();
                });
    }

    @Test
    @DisplayName(
            "The row of a task that holds items carries the mark, with the full words in its tooltip")
    void aHoldingTasksRowIsMarked() {
        final List<HeldItem> items = new ArrayList<>();
        for (int at = 0; at < TASKS.size(); at++) {
            items.add(item("task-" + at, TASKS.get(at)));
        }

        EdtTestUtil.runInEdtAndWait(
                () -> {
                    final HeldPanel tab =
                            new HeldPanel(
                                    PROJECT.get(),
                                    (machine, item) -> {
                                        throw new GateException("no daemon");
                                    },
                                    file -> {});
                    tab.show(new Held(Map.of("m", items), Map.of(), Map.of(), Map.of(), Map.of()));
                    // The machine, then each task, which is at the second level.
                    final List<Row> rows = rows(tab, 1, 2);
                    for (int at = 0; at < TASKS.size(); at++) {
                        final String mark = TOOLTIPS.get(at) == null ? "" : MARK;
                        assertThat(rows.get(at))
                                .isEqualTo(new Row("task-" + at + mark + "  1", TOOLTIPS.get(at)));
                    }
                });
    }

    @Test
    @DisplayName("An opened review's header says which protection the task lacked")
    void aReviewsHeaderSaysIt() {
        EdtTestUtil.runInEdtAndWait(
                () -> {
                    for (int at = 0; at < TASKS.size(); at++) {
                        final ReviewEditor review =
                                new ReviewEditor(
                                        PROJECT.get(),
                                        new ReviewFile(
                                                push("push-" + at, TASKS.get(at), 0),
                                                UiNamesInViewsTest.read("A.txt"),
                                                List.of()));
                        try {
                            final String header =
                                    UiNamesInViewsTest.named(
                                                    review.getComponent(),
                                                    UiNames.REVIEW_HEADER,
                                                    JLabel.class)
                                            .getText();
                            final String line = ProtectionMark.line(TASKS.get(at));
                            if (TOOLTIPS.get(at) == null) {
                                assertThat(header).doesNotContain("⚠");
                            } else {
                                assertThat(header).contains(line).contains("⚠");
                            }
                        } finally {
                            Disposer.dispose(review);
                        }
                    }
                });
    }

    /** The rows of a tab's tree at one level, drawn in their order by one renderer. */
    private static List<Row> rows(JComponent tab, int first, int level) {
        final JTree tree = UIUtil.findComponentOfType(tab, JTree.class);
        assertThat(tree).as("the tab's tree").isNotNull();
        final List<Row> rows = new ArrayList<>();
        for (int row = first; row < tree.getRowCount(); row++) {
            final var path = tree.getPathForRow(row);
            if (path.getPathCount() != level + 1) {
                continue;
            }
            final var drawn =
                    (SimpleColoredComponent)
                            tree.getCellRenderer()
                                    .getTreeCellRendererComponent(
                                            tree,
                                            path.getLastPathComponent(),
                                            false,
                                            true,
                                            false,
                                            row,
                                            false);
            rows.add(new Row(drawn.getCharSequence(false).toString(), drawn.getToolTipText()));
        }
        return rows;
    }

    private static Waiting.Entry push(String name, Protection protection, int farReaching) {
        return new Waiting.Entry(
                new Machine("m", Path.of("/m.sock").toAbsolutePath()),
                "p",
                "r",
                "/m",
                new PendingPush(name, "c0ffee", "Fix it", "w", "at", "f", null, protection),
                farReaching);
    }

    private static HeldItem item(String task, Protection protection) {
        return new HeldItem(
                "1",
                task,
                "p",
                HeldItem.Direction.OUTGOING,
                "d",
                "reply",
                null,
                "4021",
                null,
                "c",
                "text",
                "d1",
                null,
                "2026-11-25T11:30:00Z",
                1,
                null,
                false,
                null,
                protection);
    }
}

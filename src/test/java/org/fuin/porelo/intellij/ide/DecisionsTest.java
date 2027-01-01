package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;

import com.intellij.notification.NotificationType;
import java.nio.file.Path;
import java.util.List;
import javax.swing.plaf.basic.BasicHTML;
import org.fuin.porelo.intellij.gate.Approved;
import org.fuin.porelo.intellij.gate.PendingPush;
import org.fuin.porelo.intellij.gate.Protection;
import org.fuin.porelo.intellij.gate.Rejected;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.usecase.Decide;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** What a person is told once an approve or reject stood. */
class DecisionsTest {

    @Test
    @DisplayName("A decision whose push's end was kept reads as before, as information")
    void saysAKeptEndAsBefore() {
        final Decisions.Said said = new Decisions.Said("Forwarded app onto main", null);

        assertThat(said.text()).as("its text").isEqualTo("Forwarded app onto main");
        assertThat(new Decisions.Said("Forwarded <b>app</b>", null).text())
                .as("a kept end's text, as text")
                .isEqualTo("Forwarded &lt;b&gt;app&lt;/b&gt;");
        assertThat(said.type()).as("its mark").isEqualTo(NotificationType.INFORMATION);
    }

    @Test
    @DisplayName(
            "A decision whose push's end could not be kept says the daemon's sentence below it, as a warning")
    void warnsOfAnEndNotKept() {
        final Decisions.Said said =
                new Decisions.Said(
                        "Rejected; its task was told",
                        "Rejected, but its task's end could not be kept.");

        assertThat(said.text())
                .as("its text, the sentence on a line of its own in IntelliJ's markup")
                .isEqualTo(
                        "Rejected; its task was told<br>"
                                + "Rejected, but its task&#39;s end could not be kept.");
        assertThat(said.type()).as("its mark").isEqualTo(NotificationType.WARNING);
    }

    @Test
    @DisplayName("What the daemon says is shown as text, never read as markup")
    void showsTheDaemonsWordsAsText() {
        final Decisions.Said said =
                new Decisions.Said("Forwarded <b>app</b> onto main", "Kept <i>nothing</i> & more");

        assertThat(said.text())
                .as("its text")
                .isEqualTo(
                        "Forwarded &lt;b&gt;app&lt;/b&gt; onto main<br>"
                                + "Kept &lt;i&gt;nothing&lt;/i&gt; &amp; more");
    }

    @Test
    @DisplayName("A forwarded push is said and closes its review")
    void aForwardedPushIsSaidAndCloses() {
        assertThat(
                        Decisions.approved(
                                "Approving app",
                                new Decide.Forwarded("app", "porelo/app", null, null),
                                null))
                .as("one with no pull request")
                .isEqualTo(
                        new Decisions.Outcome(
                                "Forwarded app onto porelo/app; no pull request",
                                NotificationType.INFORMATION,
                                true));
        assertThat(
                        Decisions.approved(
                                "Approving app",
                                new Decide.Forwarded(
                                        "app",
                                        "porelo/app",
                                        null,
                                        "https://forge.example/p/r/pulls/7?a=1&b=2"),
                                null))
                .as("one with the pull request the gate opened, its address as text")
                .isEqualTo(
                        new Decisions.Outcome(
                                "Forwarded app onto porelo/app; pull request"
                                        + " https://forge.example/p/r/pulls/7?a=1&amp;b=2",
                                NotificationType.INFORMATION,
                                true));
        assertThat(
                        Decisions.approved(
                                "Approving app",
                                new Decide.Forwarded("app", "porelo/app", "End not kept.", null),
                                null))
                .as("one whose end was not kept")
                .isEqualTo(
                        new Decisions.Outcome(
                                "Forwarded app onto porelo/app; no pull request<br>End not kept.",
                                NotificationType.WARNING,
                                true));
    }

    @Test
    @DisplayName(
            "A push released to its sources names where each got it and what was left out, as text, and closes its review")
    void aReleasedPushIsSaidAndCloses() {
        final Approved.Source pushed =
                new Approved.Source("api", "https://f.example/a?x=1&y=2", "porelo/app", true, "");
        final Approved.Source unchanged =
                new Approved.Source(
                        "web", "https://f.example/w", "porelo/app", false, "no <b>change</b>");

        assertThat(
                        Decisions.approved(
                                "Approving app",
                                new Decide.Released(
                                        "app", List.of(pushed, unchanged), List.of(), null),
                                null))
                .as("one whose sources got all of it")
                .isEqualTo(
                        new Decisions.Outcome(
                                "app released to its sources"
                                        + "<br>api pushed to porelo/app at"
                                        + " https://f.example/a?x=1&amp;y=2"
                                        + "<br>web unchanged: no &lt;b&gt;change&lt;/b&gt;",
                                NotificationType.INFORMATION,
                                true));
        assertThat(
                        Decisions.approved(
                                "Approving app",
                                new Decide.Released(
                                        "app", List.of(unchanged), List.of("<b>.md"), null),
                                null))
                .as("one with a file no repository got")
                .isEqualTo(
                        new Decisions.Outcome(
                                "app released to its sources"
                                        + "<br>web unchanged: no &lt;b&gt;change&lt;/b&gt;"
                                        + "<br>Left out &lt;b&gt;.md: it lies in no source&#39;s"
                                        + " directory",
                                NotificationType.WARNING,
                                true));
        assertThat(
                        Decisions.approved(
                                "Approving app",
                                new Decide.Released(
                                        "app", List.of(unchanged), List.of(), "End not kept."),
                                null))
                .as("one whose end was not kept")
                .isEqualTo(
                        new Decisions.Outcome(
                                "app released to its sources"
                                        + "<br>web unchanged: no &lt;b&gt;change&lt;/b&gt;"
                                        + "<br>End not kept.",
                                NotificationType.WARNING,
                                true));
    }

    @Test
    @DisplayName(
            "A push that moved is an error in the daemon's words as text and closes its review, so what it holds now is read")
    void aMovedPushIsAnErrorAndCloses() {
        assertThat(Decisions.approved("Approving app", new Decide.Moved("app <b>moved</b>"), null))
                .isEqualTo(
                        new Decisions.Outcome(
                                "Approving app failed: app &lt;b&gt;moved&lt;/b&gt;",
                                NotificationType.ERROR,
                                true));
    }

    @Test
    @DisplayName(
            "A taken branch says nothing and keeps the review, since the person is asked again")
    void aTakenBranchKeepsTheReview() {
        final Decisions.Outcome outcome =
                Decisions.approved(
                        "Approving app",
                        new Decide.BranchTaken("porelo/app holds work", "porelo/app-2"),
                        null);

        assertThat(outcome.text()).as("its notice").isNull();
        assertThat(outcome.closes()).as("whether the review closes").isFalse();
    }

    @Test
    @DisplayName(
            "A rejection of a push that moved is an error in the daemon's words as text and closes its review, so what waits now is read")
    void aMovedRejectionIsAnErrorAndCloses() {
        assertThat(Decisions.rejected("Rejecting app", new Decide.Moved("app <b>moved</b>")))
                .isEqualTo(
                        new Decisions.Outcome(
                                "Rejecting app failed: app &lt;b&gt;moved&lt;/b&gt;",
                                NotificationType.ERROR,
                                true));
    }

    @Test
    @DisplayName("A rejection is said, whether its task was told or not, and closes its review")
    void aRejectionIsSaidAndCloses() {
        assertThat(
                        Decisions.rejected(
                                "Rejecting app", new Decide.Dropped(new Rejected(true, null))))
                .isEqualTo(
                        new Decisions.Outcome(
                                "Rejected; its task was told", NotificationType.INFORMATION, true));
        assertThat(
                        Decisions.rejected(
                                "Rejecting app", new Decide.Dropped(new Rejected(false, null))))
                .isEqualTo(
                        new Decisions.Outcome(
                                "Rejected; its task is gone from the machine and was not told",
                                NotificationType.INFORMATION,
                                true));
    }

    @Test
    @DisplayName(
            "A decision that failed says why as text and keeps the review open, so the person can decide again")
    void aFailureKeepsTheReview() {
        assertThat(
                        Decisions.failed(
                                "Rejecting app", new IllegalStateException("refused <a>here</a>")))
                .isEqualTo(
                        new Decisions.Outcome(
                                "Rejecting app failed: refused &lt;a&gt;here&lt;/a&gt;",
                                NotificationType.ERROR,
                                false));
    }

    @Test
    @DisplayName(
            "The Approve dialog's question starts with the plugin's own words, so neither the daemon's words nor the agent's subject can turn it into markup")
    void theApproveQuestionIsNeverMarkup() {
        final Waiting.Entry entry =
                new Waiting.Entry(
                        new Machine("m", Path.of("/m.sock").toAbsolutePath()),
                        "p",
                        "r",
                        "/m",
                        new PendingPush(
                                "app",
                                "0123456789abcdef0123456789abcdef01234567",
                                "<html><b>Fix</b>",
                                "w",
                                "at",
                                "f",
                                null,
                                new Protection("standard", List.of(), false)),
                        0);
        final String taken = "<html><a href=\"file:///x\">here</a>\n\n";

        assertThat(BasicHTML.isHTMLString(ApprovalWords.question("", entry, true)))
                .as("whether the first question is markup")
                .isFalse();
        assertThat(BasicHTML.isHTMLString(ApprovalWords.question(taken, entry, true)))
                .as("whether the question after a taken branch is markup")
                .isFalse();
        assertThat(BasicHTML.isHTMLString(Decisions.rejectQuestion(entry)))
                .as("whether the Reject question is markup")
                .isFalse();
        assertThat(ApprovalWords.question(taken, entry, true))
                .as("the question after a taken branch")
                .contains("<html><a href=\"file:///x\">here</a>", "<html><b>Fix</b>");
    }

    @Test
    @DisplayName("After a lost answer only a push that waits no more takes its review with it")
    void aLostAnswerClosesOnlyWhatWaitsNoMore() {
        assertThat(Decisions.approved("Approving app", new Decide.Lost("a <b>", true), null))
                .as("a push that waits no more")
                .isEqualTo(new Decisions.Outcome("a &lt;b&gt;", NotificationType.WARNING, true));
        assertThat(Decisions.rejected("Rejecting app", new Decide.Lost("still waits", false)))
                .as("a push that may still be decided")
                .isEqualTo(new Decisions.Outcome("still waits", NotificationType.WARNING, false));
    }

    @Test
    @DisplayName(
            "Projects that cannot be updated after a decision that stood are said on their own, never as the decision's failure")
    void aFailedUpdateIsNotTheDecisions() {
        final java.util.List<String> said = new java.util.ArrayList<>();

        Decisions.afterwards(
                () -> {
                    throw new IllegalStateException("the project is <closed>");
                },
                said::add);

        assertThat(said)
                .as("what is said, and nothing thrown")
                .containsExactly(
                        "Updating the open projects after the decision failed: the project is &lt;closed&gt;");
    }
}

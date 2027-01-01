package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.intellij.gate.PendingPush;
import org.fuin.porelo.intellij.gate.Protection;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.gate.WorkTarget;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.usecase.Decide;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** What a person is told before and after an approval about where the work goes. */
class ApprovalWordsTest {

    private static final String WHAT = "Fix it\n(commit c0ffee)\nfrom p / r on m\n";

    private static final Decide.Forwarded WENT =
            new Decide.Forwarded("app", "porelo/app", null, null);

    private static Waiting.Entry entry(@Nullable WorkTarget target) {
        return new Waiting.Entry(
                new Machine("m", Path.of("/m.sock").toAbsolutePath()),
                "p",
                "r",
                "/m",
                new PendingPush(
                        "app",
                        "c0ffee",
                        "Fix it",
                        "w",
                        "at",
                        "f",
                        target,
                        new Protection("standard", List.of(), false)),
                0);
    }

    private static WorkTarget checkout(WorkTarget.@Nullable PullRequest pull) {
        return new WorkTarget(WorkTarget.Kind.CHECKOUT, "/w/app", "porelo/app", pull);
    }

    private static WorkTarget forge(String branch) {
        return new WorkTarget(WorkTarget.Kind.FORGE, "https://forge.example/r.git", branch, null);
    }

    @Test
    @DisplayName(
            "Work for a checkout is asked without a branch field, naming the checkout and the branch, and says the person pushes")
    void asksForACheckout() {
        final Waiting.Entry entry = entry(checkout(null));

        assertThat(ApprovalWords.asksForBranch(entry.push())).as("whether it asks").isFalse();
        assertThat(ApprovalWords.question("", entry, false))
                .isEqualTo(
                        "Bring "
                                + WHAT
                                + "into the checkout /w/app as porelo/app?\n"
                                + "Nothing is pushed; you push it from there.");
    }

    @Test
    @DisplayName(
            "Work for a checkout at a pull request names the branch to push to with its owner, the branch alone, or the pull request, as the forge says it")
    void namesThePullRequest() {
        final WorkTarget owned =
                checkout(new WorkTarget.PullRequest("https://f.example/7", "octo", "fix"));
        final WorkTarget ownerless =
                checkout(new WorkTarget.PullRequest("https://f.example/7", null, "fix"));
        final WorkTarget unsaid =
                checkout(new WorkTarget.PullRequest("https://f.example/7", null, null));
        final String brought = "Brought app into /w/app as porelo/app";

        assertThat(ApprovalWords.question("", entry(owned), false))
                .as("the question with owner and branch")
                .endsWith(
                        "Nothing is pushed. It belongs to the pull request's branch octo:fix; push"
                                + " it there.");
        assertThat(ApprovalWords.done(WENT, owned))
                .as("the notice with owner and branch")
                .isEqualTo(
                        brought
                                + ". It belongs to the pull request's branch octo:fix; push it"
                                + " there.");
        assertThat(ApprovalWords.done(WENT, ownerless))
                .as("the notice with a branch alone")
                .isEqualTo(
                        brought
                                + ". It belongs to the pull request's branch fix"
                                + " (https://f.example/7); push it there.");
        assertThat(ApprovalWords.done(WENT, unsaid))
                .as("the notice where the forge does not say the branch")
                .isEqualTo(
                        brought
                                + ". It belongs to the pull request https://f.example/7; push it to"
                                + " the branch that one comes from.");
    }

    @Test
    @DisplayName("Work that came into a checkout is said with its path, and never as forwarded")
    void saysWhatCameIntoACheckout() {
        assertThat(ApprovalWords.done(WENT, checkout(null)))
                .isEqualTo("Brought app into /w/app as porelo/app; you push it from there.");
    }

    @Test
    @DisplayName(
            "Work for the central forge names its address before the branch field and in the notice")
    void namesTheForge() {
        final Waiting.Entry entry = entry(forge("porelo/app"));

        assertThat(ApprovalWords.asksForBranch(entry.push())).as("whether it asks").isTrue();
        assertThat(ApprovalWords.question("", entry, true))
                .as("the question")
                .isEqualTo(
                        "Forward "
                                + WHAT
                                + "to the central forge at https://forge.example/r.git\n"
                                + "onto the branch:");
        assertThat(ApprovalWords.done(WENT, forge("porelo/app")))
                .as("the notice")
                .isEqualTo(
                        "Forwarded app onto porelo/app at https://forge.example/r.git; no pull"
                                + " request");
    }

    @Test
    @DisplayName(
            "Work for its sources, or for a kind this plugin does not know, is asked without a branch field; no target is said as not known")
    void saysTheOtherTargets() {
        final Waiting.Entry sources = entry(new WorkTarget(WorkTarget.Kind.SOURCES, "", "", null));
        final Waiting.Entry unknown =
                entry(new WorkTarget(WorkTarget.Kind.UNKNOWN, "luna", "", null));

        assertThat(ApprovalWords.asksForBranch(sources.push())).as("sources' field").isFalse();
        assertThat(ApprovalWords.question("", sources, false))
                .as("the sources' question")
                .isEqualTo("Forward " + WHAT + "to its source repositories?");
        assertThat(ApprovalWords.asksForBranch(unknown.push())).as("unknown's field").isFalse();
        assertThat(ApprovalWords.question("", unknown, false))
                .as("the question of a kind not known")
                .isEqualTo("Forward " + WHAT + "to luna?");
        assertThat(ApprovalWords.asksForBranch(entry(null).push())).as("none's field").isTrue();
        assertThat(ApprovalWords.question("", entry(null), true))
                .as("the question without a target")
                .isEqualTo("Forward " + WHAT + "(where it goes is not known)\nonto the branch:");
    }

    @Test
    @DisplayName(
            "After a refused branch the reason comes first and the question asks for a branch, for a checkout and for a forge")
    void asksAgainWithTheReason() {
        assertThat(ApprovalWords.question("It is checked out.", entry(checkout(null)), true))
                .as("for a checkout")
                .isEqualTo(
                        "Not brought in: It is checked out.\n\nBring "
                                + WHAT
                                + "into the checkout /w/app?\n"
                                + "Nothing is pushed; you push it from there.\n\n"
                                + "The branch there:");
        assertThat(ApprovalWords.question("It is taken.", entry(forge("")), true))
                .as("for a forge")
                .startsWith("Not forwarded: It is taken.\n\nForward ")
                .endsWith("onto the branch:");
    }

    @Test
    @DisplayName(
            "The branch offered is the one the daemon would take, and porelo/<push> where it names none")
    void offersTheDaemonsBranch() {
        assertThat(ApprovalWords.offered(entry(forge("feature/x")).push()))
                .as("a branch the daemon named")
                .isEqualTo("feature/x");
        assertThat(ApprovalWords.offered(entry(forge("")).push()))
                .as("a forge the daemon would not choose a branch at")
                .isEqualTo("porelo/app");
        assertThat(ApprovalWords.offered(entry(null).push()))
                .as("no target")
                .isEqualTo("porelo/app");
        assertThat(
                        ApprovalWords.asksForBranch(
                                entry(new WorkTarget(WorkTarget.Kind.CHECKOUT, "/w/app", "", null))
                                        .push()))
                .as("whether a checkout without a branch asks for one")
                .isTrue();
    }
}

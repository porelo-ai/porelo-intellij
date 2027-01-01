package org.fuin.porelo.intellij.ide;

import org.fuin.porelo.intellij.gate.PendingPush;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.gate.WorkTarget;
import org.fuin.porelo.intellij.usecase.Decide;
import org.jspecify.annotations.Nullable;

/**
 * What a person is told before and after an approval about where the work goes: into a checkout,
 * from which they push it themselves, to the central forge, or to its source repositories. The kind
 * the daemon names decides it, never the form of an address.
 */
final class ApprovalWords {

    private ApprovalWords() {}

    /**
     * Returns whether the first question asks for a branch: for work that goes to a forge, where
     * the daemon names no target, and for a checkout whose branch the daemon would not choose.
     *
     * @param push The push.
     * @return Whether it does; without it the daemon takes the branch it named.
     */
    static boolean asksForBranch(PendingPush push) {
        final @Nullable WorkTarget target = push.target();
        return target == null
                || switch (target.kind()) {
                    case FORGE -> true;
                    case CHECKOUT -> target.branch().isBlank();
                    case SOURCES, UNKNOWN -> false;
                };
    }

    /**
     * Returns the branch offered first: the one the daemon takes when none is named, else {@code
     * porelo/<push>}.
     *
     * @param push The push.
     * @return Its name.
     */
    static String offered(PendingPush push) {
        final @Nullable WorkTarget target = push.target();
        return target == null || target.branch().isBlank()
                ? "porelo/" + push.name()
                : target.branch();
    }

    /**
     * Returns the Approve dialog's question. A dialog that renders its text as markup when it
     * starts with {@code <html>} would read it so, so it always starts with words of the plugin's
     * own, beside the dialog showing it as plain text; the daemon's words and the agent's subject
     * are shown as they are. Which protection the task lacked is said before the branch is asked
     * for.
     *
     * @param why Why the branch before was not taken, or empty.
     * @param entry The push.
     * @param field Whether the dialog has a field for the branch, which the question then ends at.
     * @return The question.
     */
    static String question(String why, Waiting.Entry entry, boolean field) {
        final @Nullable WorkTarget target = entry.push().target();
        final String what =
                entry.push().subject()
                        + "\n(commit "
                        + entry.push().commit()
                        + ")\nfrom "
                        + entry.project()
                        + " / "
                        + entry.repository()
                        + " on "
                        + entry.machine().name();
        final @Nullable String words = entry.push().protection().words();
        final String lacking = words == null ? "" : "\n\n" + words;
        if (target != null && target.kind() == WorkTarget.Kind.CHECKOUT) {
            return (why.isEmpty() ? "" : "Not brought in: " + why + "\n\n")
                    + "Bring "
                    + what
                    + "\ninto the checkout "
                    + target.address()
                    + (field ? "" : " as " + target.branch())
                    + "?\nNothing is pushed"
                    + onward(target)
                    + lacking
                    + (field ? "\n\nThe branch there:" : "");
        }
        return (why.isEmpty() ? "" : "Not forwarded: " + why + "\n\n")
                + "Forward "
                + what
                + to(target)
                + (field
                        ? lacking.isEmpty()
                                ? "\nonto the branch:"
                                : lacking + "\n\nOnto the branch:"
                        : "?" + lacking);
    }

    // Where work that is not brought into a checkout goes.
    private static String to(@Nullable WorkTarget target) {
        if (target == null) {
            return "\n(where it goes is not known)";
        }
        return switch (target.kind()) {
            case FORGE -> "\nto the central forge at " + target.address();
            case SOURCES -> "\nto its source repositories";
            case CHECKOUT, UNKNOWN -> "\nto " + target.address();
        };
    }

    /**
     * Returns what the person does with work that came into a checkout, after the words that
     * nothing was pushed or that it is there: push it, and where to when it belongs to a pull
     * request. The owner is named whenever the daemon gives one, so a fork's branch is never taken
     * for one of the repository itself.
     */
    private static String onward(WorkTarget target) {
        final WorkTarget.@Nullable PullRequest pull = target.pullRequest();
        if (pull == null) {
            return "; you push it from there.";
        }
        final @Nullable String branch = pull.branch();
        if (branch == null) {
            return ". It belongs to the pull request "
                    + pull.url()
                    + "; push it to the branch that one comes from.";
        }
        return ". It belongs to the pull request's branch "
                + (pull.owner() == null
                        ? branch + " (" + pull.url() + ")"
                        : pull.owner() + ":" + branch)
                + "; push it there.";
    }

    /**
     * Returns what a push that went onto a branch comes to.
     *
     * @param forwarded What the daemon answered.
     * @param target Where it went, as the daemon named it before; {@code null} when it named none.
     * @return One sentence, as text.
     */
    static String done(Decide.Forwarded forwarded, @Nullable WorkTarget target) {
        if (target != null && target.kind() == WorkTarget.Kind.CHECKOUT) {
            return "Brought "
                    + forwarded.push()
                    + " into "
                    + target.address()
                    + " as "
                    + forwarded.branch()
                    + onward(target);
        }
        return "Forwarded "
                + forwarded.push()
                + " onto "
                + forwarded.branch()
                + (target == null || target.address().isBlank() ? "" : " at " + target.address())
                + (forwarded.pullRequest() == null
                        ? "; no pull request"
                        : "; pull request " + forwarded.pullRequest());
    }
}

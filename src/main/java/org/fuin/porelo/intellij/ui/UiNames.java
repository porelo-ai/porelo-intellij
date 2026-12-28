package org.fuin.porelo.intellij.ui;

import java.awt.Component;

/**
 * The fixed name of every control an end-to-end test acts on or reads, as {@link
 * Component#getName()} carries it and the IDE Starter's Driver finds it, by {@code
 * //div[@name='porelo.held.tree']}. A name is set once in code and never follows the visible text,
 * the IDE's language or the layout; it is never the accessible name, which screen readers read as
 * words. The names are a contract with porelo-journeys, listed in the technical documentation: one
 * is changed only after both sides agreed.
 *
 * <p>Each name is {@code porelo.<view>.<control>} in lower camel case after the prefix. A view's
 * own panel carries the view's name alone. A control made once per item, such as a held item's
 * decision button or a note of a thread, repeats; every other name stands once in its view.
 */
public enum UiNames {

    /** The tab of waiting pushes. */
    WAITING(View.WAITING, "porelo.waiting", false),

    /** The tree of waiting pushes. */
    WAITING_TREE(View.WAITING, "porelo.waiting.tree", false),

    /** The line below the tree that says which machines did not answer. */
    WAITING_STATE(View.WAITING, "porelo.waiting.state", false),

    /** The toolbar button that asks every machine again what waits. */
    WAITING_READ_AGAIN(View.WAITING, "porelo.waiting.readAgain", false),

    /** The toolbar button that groups the pushes by machine. */
    WAITING_BY_MACHINE(View.WAITING, "porelo.waiting.byMachine", false),

    /** The tab of held items. */
    HELD(View.HELD, "porelo.held", false),

    /** The tree of held items. */
    HELD_TREE(View.HELD, "porelo.held.tree", false),

    /** The facts of the chosen item, or the hint to choose one. */
    HELD_FACTS(View.HELD, "porelo.held.facts", false),

    /** The chosen item's exact text. */
    HELD_TEXT(View.HELD, "porelo.held.text", false),

    /** What the proposed replacement replaces. */
    HELD_REPLACES(View.HELD, "porelo.held.replaces", false),

    /** The proposed replacement. */
    HELD_SUGGESTION(View.HELD, "porelo.held.suggestion", false),

    /** The line that says what the last decision came to and which machines did not answer. */
    HELD_STATE(View.HELD, "porelo.held.state", false),

    /** The toolbar button that asks every machine again what its tasks hold. */
    HELD_READ_AGAIN(View.HELD, "porelo.held.readAgain", false),

    /** The button that releases the chosen item; shown with the item. */
    HELD_RELEASE(View.HELD, "porelo.held.release", true),

    /** The button that refuses the chosen item; shown with the item. */
    HELD_REFUSE(View.HELD, "porelo.held.refuse", true),

    /** The button that passes the chosen item; shown with the item. */
    HELD_PASS(View.HELD, "porelo.held.pass", true),

    /** The button that dismisses the chosen item; shown with the item. */
    HELD_DISMISS(View.HELD, "porelo.held.dismiss", true),

    /** The button that lets the chosen item's text be changed; shown with a comment going out. */
    HELD_EDIT(View.HELD, "porelo.held.edit", true),

    /** The button that saves the changed text; shown while it is changed. */
    HELD_SAVE(View.HELD, "porelo.held.save", true),

    /** The button that gives the changed text up; shown while it is changed. */
    HELD_CANCEL(View.HELD, "porelo.held.cancel", true),

    /** The editor tab with the code a held item refers to. */
    HELD_CODE(View.HELD_CODE, "porelo.heldCode", false),

    /** The line above the code that names the file. */
    HELD_CODE_FILE(View.HELD_CODE, "porelo.heldCode.file", false),

    /** The words in place of code: that it is read, or why there is none; hidden beside code. */
    HELD_CODE_STATE(View.HELD_CODE, "porelo.heldCode.state", false),

    /** The diff of the file a held comment stands on; hidden while there is no code to show. */
    HELD_CODE_DIFF(View.HELD_CODE, "porelo.heldCode.diff", false),

    /** A review's editor. */
    REVIEW(View.REVIEW, "porelo.review", false),

    /** The tree of the changed files. */
    REVIEW_FILES(View.REVIEW, "porelo.review.files", false),

    /** The diff of the chosen file. */
    REVIEW_DIFF(View.REVIEW, "porelo.review.diff", false),

    /** What the push is: subject, name, commit, branch, project, machine and what was asked. */
    REVIEW_HEADER(View.REVIEW, "porelo.review.header", false),

    /** The warning that the push moved to another commit; hidden until it did. */
    REVIEW_MOVED(View.REVIEW, "porelo.review.moved", false),

    /** The warning's link that reads the push again at its new commit. */
    REVIEW_MOVED_READ_AGAIN(View.REVIEW, "porelo.review.movedReadAgain", false),

    /** The warning that the push was decided elsewhere; hidden until it was. */
    REVIEW_GONE(View.REVIEW, "porelo.review.gone", false),

    /** The warning's link that closes the review. */
    REVIEW_GONE_CLOSE(View.REVIEW, "porelo.review.goneClose", false),

    /** The warning that the push's threads could not be read; shown only then. */
    REVIEW_UNREAD(View.REVIEW, "porelo.review.unread", false),

    /** The threads that stand at no line of the diff; shown only when there are some. */
    REVIEW_UNPLACED(View.REVIEW, "porelo.review.unplaced", false),

    /** The toolbar button that approves the push. */
    REVIEW_APPROVE(View.REVIEW, "porelo.review.approve", false),

    /** The toolbar button that rejects the push. */
    REVIEW_REJECT(View.REVIEW, "porelo.review.reject", false),

    /** The toolbar button that reads the push again from its machine. */
    REVIEW_READ_AGAIN(View.REVIEW, "porelo.review.readAgain", false),

    /** The toolbar button that fetches the push into an open project, one per project. */
    REVIEW_FETCH_INTO(View.REVIEW, "porelo.review.fetchInto", true),

    /** The line that says who wrote a note of a thread. */
    THREAD_WHO(View.THREAD, "porelo.thread.who", true),

    /** The line that says what Porelo marks about a note. */
    THREAD_MARK(View.THREAD, "porelo.thread.mark", true),

    /** What a note says. */
    THREAD_TEXT(View.THREAD, "porelo.thread.text", true),

    /** The Approve dialog's question. */
    APPROVE_QUESTION(View.APPROVE, "porelo.approve.question", false),

    /** The Approve dialog's field for the branch. */
    APPROVE_BRANCH(View.APPROVE, "porelo.approve.branch", false),

    /** The Approve dialog's button that forwards the push. */
    APPROVE_OK(View.APPROVE, "porelo.approve.ok", false),

    /** The Approve dialog's button that ends it without deciding. */
    APPROVE_CANCEL(View.APPROVE, "porelo.approve.cancel", false),

    /** The question of the Approve dialog that has no field, as the branch is settled. */
    APPROVE_NO_BRANCH_QUESTION(View.APPROVE_NO_BRANCH, "porelo.approveNoBranch.question", false),

    /** That dialog's button that approves the push. */
    APPROVE_NO_BRANCH_OK(View.APPROVE_NO_BRANCH, "porelo.approveNoBranch.ok", false),

    /** That dialog's button that ends it without deciding. */
    APPROVE_NO_BRANCH_CANCEL(View.APPROVE_NO_BRANCH, "porelo.approveNoBranch.cancel", false),

    /** The Reject dialog's question. */
    REJECT_QUESTION(View.REJECT, "porelo.reject.question", false),

    /** The Reject dialog's field for the reason. */
    REJECT_REASON(View.REJECT, "porelo.reject.reason", false),

    /** The Reject dialog's button that drops the push. */
    REJECT_OK(View.REJECT, "porelo.reject.ok", false),

    /** The Reject dialog's button that ends it without deciding. */
    REJECT_CANCEL(View.REJECT, "porelo.reject.cancel", false),

    /** The question whether to approve a push whose threads could not be read. */
    APPROVE_UNREAD_QUESTION(View.APPROVE_UNREAD, "porelo.approveUnread.question", false),

    /** The button that approves it anyway, which the Approve dialog follows. */
    APPROVE_UNREAD_YES(View.APPROVE_UNREAD, "porelo.approveUnread.yes", false),

    /** The button that does not approve it. */
    APPROVE_UNREAD_NO(View.APPROVE_UNREAD, "porelo.approveUnread.no", false);

    /** A view whose controls are named: a tab, the review editor, a dialog, a thread. */
    public enum View {
        /** The tool window's tab of waiting pushes. */
        WAITING,
        /** The tool window's tab of held items. */
        HELD,
        /** The editor tab with the code a held item refers to. */
        HELD_CODE,
        /** A review's editor. */
        REVIEW,
        /** A comment thread, in a diff or in the review's list of threads not at a line. */
        THREAD,
        /** The Approve dialog. */
        APPROVE,
        /** The Approve dialog without a field, where the branch is settled. */
        APPROVE_NO_BRANCH,
        /** The Reject dialog. */
        REJECT,
        /** The question before approving a push whose threads could not be read. */
        APPROVE_UNREAD
    }

    private final View view;

    private final String id;

    private final boolean repeats;

    UiNames(View view, String id, boolean repeats) {
        this.view = view;
        this.id = id;
        this.repeats = repeats;
    }

    /**
     * Returns the view the control stands in.
     *
     * @return The view.
     */
    public View view() {
        return view;
    }

    /**
     * Returns the name, as the component carries it.
     *
     * @return The name.
     */
    public String id() {
        return id;
    }

    /**
     * Returns whether the control is made once per item, so its name may stand more than once.
     *
     * @return Whether it repeats.
     */
    public boolean repeats() {
        return repeats;
    }

    /**
     * Gives a component this name.
     *
     * @param component The component.
     * @param <T> Its type.
     * @return The component.
     */
    public <T extends Component> T on(T component) {
        component.setName(id);
        return component;
    }
}

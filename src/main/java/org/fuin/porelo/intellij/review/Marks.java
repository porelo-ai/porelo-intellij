package org.fuin.porelo.intellij.review;

import com.intellij.diff.util.Side;
import com.intellij.openapi.util.Key;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/**
 * The marks in the gutters of one diff and the lines it points out, which may change while it is
 * shown; set on a diff request, and without it a diff shows none. On the UI thread only.
 */
public final class Marks {

    /** Where a diff request carries its marks. */
    public static final Key<Marks> KEY = Key.create("porelo.review.marks");

    private final List<Consumer<Shown>> followers = new ArrayList<>();

    private Shown shown = new Shown(List.of(), null);

    /**
     * One mark.
     *
     * @param side The side it stands on.
     * @param line Its line on that side, from 0.
     * @param count What it stands for; from two on the number stands beside it.
     * @param clicked Run when the person clicks it.
     */
    public record Mark(Side side, int line, int count, Runnable clicked) {}

    /**
     * What a diff shows.
     *
     * @param marks The marks.
     * @param pointed The lines pointed out, or {@code null} for none.
     */
    public record Shown(List<Mark> marks, Lines.@Nullable Located pointed) {

        /**
         * Copies the list.
         *
         * @param marks The marks.
         * @param pointed The lines pointed out.
         */
        public Shown {
            marks = List.copyOf(marks);
        }
    }

    /**
     * Shows these from now on.
     *
     * @param next The marks and the lines pointed out.
     */
    public void show(Shown next) {
        shown = next;
        List.copyOf(followers).forEach(each -> each.accept(next));
    }

    /**
     * Follows what is shown.
     *
     * @param follower Told at once and on every change.
     * @return Stops following when run.
     */
    public Runnable follow(Consumer<Shown> follower) {
        followers.add(follower);
        follower.accept(shown);
        return () -> followers.remove(follower);
    }

    /**
     * Returns how many editors follow.
     *
     * @return Their number.
     */
    int following() {
        return followers.size();
    }
}

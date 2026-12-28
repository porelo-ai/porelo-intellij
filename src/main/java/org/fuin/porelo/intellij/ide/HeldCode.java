package org.fuin.porelo.intellij.ide;

import com.intellij.diff.util.LineRange;
import com.intellij.diff.util.Side;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.fuin.porelo.intellij.gate.HeldFile;
import org.fuin.porelo.intellij.gate.HeldItem;
import org.fuin.porelo.intellij.review.Lines;
import org.fuin.porelo.intellij.review.Marks;
import org.fuin.porelo.intellij.usecase.ReadReview;
import org.jspecify.annotations.Nullable;

/**
 * The code beside the held item a person chose: which file is shown, which of its lines are pointed
 * out and where the other held comments of the same file stand. What is shown always belongs to the
 * chosen item: the code of the one before goes at once, and an answer that comes after another
 * choice is dropped. On the UI thread only, but for the read.
 */
final class HeldCode {

    /** Reads a held comment's file from its machine; blocks. */
    @FunctionalInterface
    interface Reader {

        /**
         * Reads it.
         *
         * @param machine The machine's name.
         * @param item The comment.
         * @return Its file on both sides.
         */
        HeldFile read(String machine, HeldItem item);
    }

    /** What the tab shows. */
    sealed interface Shown {

        /**
         * Words in place of code.
         *
         * @param about The id of the item they are about, or {@code null} for none.
         * @param said The words.
         */
        record Words(@Nullable String about, String said) implements Shown {}

        /**
         * A comment's file.
         *
         * @param of The file.
         * @param file Both sides as the daemon answered them.
         */
        record Code(Of of, HeldFile file) implements Shown {}
    }

    /**
     * Which file is shown. The lines of another commit are others, so only comments that agree in
     * all of it stand on what is shown; another run may compare the same commit with another base.
     */
    record Of(String machine, String task, String place, int run, String commit, String path) {

        static @Nullable Of of(String machine, HeldItem item) {
            final HeldItem.Anchor anchor = item.anchor();
            return anchor == null
                    ? null
                    : new Of(
                            machine,
                            item.task(),
                            item.place(),
                            item.run(),
                            item.linesCommit(),
                            anchor.path());
        }
    }

    private static final Shown.Words NOTHING =
            new Shown.Words(null, "Choose a held comment to see the code it refers to.");

    private static final String NO_CODE = "No code to show: ";

    /** Why this plugin itself withholds a file; no word of the daemon's. */
    private static final String NOT_TEXT = "notText";

    private final Reader reader;

    private final Executor background;

    private final Executor ui;

    private final Runnable open;

    private final BiConsumer<String, HeldItem> pick;

    private final List<Consumer<Shown>> followers = new ArrayList<>();

    private final Marks marks = new Marks();

    private Shown shown = NOTHING;

    private Held held = Held.NONE;

    private @Nullable HeldItem chosen;

    /** Counts the choices, so an answer knows whether it is still asked for. */
    private int asked;

    /**
     * Creates it, showing nothing.
     *
     * @param reader Reads a comment's file.
     * @param background Runs the read.
     * @param ui Runs what follows it, on the UI thread.
     * @param open Brings the tab to the front, without the keyboard.
     * @param pick Selects a machine's item in the list, as a click on its mark does.
     */
    HeldCode(
            Reader reader,
            Executor background,
            Executor ui,
            Runnable open,
            BiConsumer<String, HeldItem> pick) {
        this.reader = reader;
        this.background = background;
        this.ui = ui;
        this.open = open;
        this.pick = pick;
    }

    Marks marks() {
        return marks;
    }

    /**
     * Follows what is shown.
     *
     * @param follower Told at once and on every change.
     * @return Stops following when run.
     */
    Runnable follow(Consumer<Shown> follower) {
        followers.add(follower);
        follower.accept(shown);
        return () -> followers.remove(follower);
    }

    /**
     * Shows the code of an item the person chose, and brings the tab to the front.
     *
     * @param machine The machine that holds it.
     * @param item The item.
     */
    void choose(String machine, HeldItem item) {
        chosen = item;
        final int mine = ++asked;
        final @Nullable Of of = Of.of(machine, item);
        if (of == null) {
            show(new Shown.Words(item.id(), noLine(item)));
        } else if (shown instanceof Shown.Code code && code.of().equals(of)) {
            final @Nullable String why = unplaced(item, code.file());
            if (why != null) {
                show(new Shown.Words(item.id(), why));
            } else {
                mark();
            }
        } else {
            show(new Shown.Words(item.id(), "Reading " + of.path() + "..."));
            background.execute(
                    () -> {
                        final Shown read = read(of, item);
                        ui.execute(
                                () -> {
                                    if (mine == asked) {
                                        show(read);
                                    }
                                });
                    });
        }
        open.run();
    }

    /** Brings the tab of the chosen item to the front again, as when it was closed since. */
    void openAgain() {
        if (chosen != null) {
            open.run();
        }
    }

    /**
     * Takes the list as it is now. It opens nothing: marks come and go with their items, and what
     * is shown stays, with no line pointed out once no item is chosen.
     *
     * @param now Every machine's items.
     * @param one The item chosen in it, or {@code null} when none is.
     */
    void listed(Held now, @Nullable HeldItem one) {
        held = now;
        if (one == null) {
            chooseNone();
        } else {
            chosen = one;
            mark();
        }
    }

    /** No item is chosen any more; code stays, with no line pointed out, words about it go. */
    void chooseNone() {
        chosen = null;
        if (shown instanceof Shown.Words) {
            asked++;
            show(NOTHING);
        } else {
            mark();
        }
    }

    private void show(Shown next) {
        shown = next;
        // Before the followers draw, so no editor shows the marks of the file before.
        mark();
        List.copyOf(followers).forEach(each -> each.accept(next));
    }

    private void mark() {
        if (!(shown instanceof Shown.Code code)) {
            marks.show(new Marks.Shown(List.of(), null));
            return;
        }
        final List<HeldItem> here =
                held.items().getOrDefault(code.of().machine(), List.of()).stream()
                        .filter(item -> code.of().equals(Of.of(code.of().machine(), item)))
                        .toList();
        final List<Marks.Mark> all = new ArrayList<>();
        for (final List<HeldItem> place : places(here)) {
            final Lines.@Nullable Located at = located(place.getFirst(), code.file());
            if (at != null) {
                all.add(
                        new Marks.Mark(
                                at.side(),
                                at.range().start,
                                place.size(),
                                () -> pick.accept(code.of().machine(), next(place, chosen))));
            }
        }
        final @Nullable HeldItem one = chosen;
        final Lines.@Nullable Located pointed =
                one != null && code.of().equals(Of.of(code.of().machine(), one))
                        ? located(one, code.file())
                        : null;
        marks.show(new Marks.Shown(all, pointed));
    }

    /**
     * Groups the comments of one file by where they start: those on the same side and line share a
     * mark.
     *
     * @param comments The comments, in the list's order.
     * @return Each place's comments, in that order.
     */
    static List<List<HeldItem>> places(List<HeldItem> comments) {
        final Map<String, List<HeldItem>> places = new LinkedHashMap<>();
        for (final HeldItem item : comments) {
            final HeldItem.Anchor anchor = item.anchor();
            if (anchor != null) {
                places.computeIfAbsent(
                                anchor.side() + ":" + anchor.startLine(), key -> new ArrayList<>())
                        .add(item);
            }
        }
        return List.copyOf(places.values());
    }

    /**
     * Returns the comment a click on a mark selects: the one after the chosen one when that is
     * among them, from the last back to the first, else the first.
     *
     * @param place The mark's comments; not empty.
     * @param chosen The item chosen now, or {@code null}.
     * @return One of them.
     */
    static HeldItem next(List<HeldItem> place, @Nullable HeldItem chosen) {
        for (int at = 0; at < place.size(); at++) {
            if (chosen != null
                    && place.get(at).id().equals(chosen.id())
                    && place.get(at).task().equals(chosen.task())) {
                return place.get((at + 1) % place.size());
            }
        }
        return place.getFirst();
    }

    private Shown read(Of of, HeldItem item) {
        final HeldFile file;
        try {
            file = textOnly(reader.read(of.machine(), item));
        } catch (RuntimeException ex) {
            return new Shown.Words(
                    item.id(),
                    NO_CODE
                            + Failures.LOG.failed(
                                    "Reading the file of item " + item.id() + " on " + of.machine(),
                                    ex));
        }
        final @Nullable String why = unplaced(item, file);
        return why == null ? new Shown.Code(of, file) : new Shown.Words(item.id(), why);
    }

    /**
     * Withholds a side that is not text, known as git knows it by a zero byte. The IDE would show
     * such a file in a form of its own, such as a class decompiled, where the comment's lines are
     * others.
     */
    private static HeldFile textOnly(HeldFile file) {
        return new HeldFile(
                file.commit(), file.base(), textOnly(file.before()), textOnly(file.after()));
    }

    private static HeldFile.@Nullable Content textOnly(HeldFile.@Nullable Content side) {
        if (side instanceof HeldFile.Content.Whole whole) {
            for (final byte each : whole.bytes()) {
                if (each == 0) {
                    return new HeldFile.Content.Withheld(NOT_TEXT);
                }
            }
        }
        return side;
    }

    /** Why the code of a comment cannot be shown though its file was answered. */
    private static @Nullable String unplaced(HeldItem item, HeldFile file) {
        final HeldItem.Anchor anchor = item.anchor();
        if (anchor == null) {
            return noLine(item);
        }
        return switch (file.on(anchor.side())) {
            case null ->
                    NO_CODE
                            + "the daemon has no "
                            + anchor.path()
                            + " on the comment's side of the change.";
            case HeldFile.Content.Withheld withheld ->
                    NO_CODE + "on the comment's side of the change " + why(withheld) + ".";
            case HeldFile.Content.Whole ignored ->
                    located(item, file) == null
                            ? NO_CODE
                                    + "the comment's lines are not in the file the daemon"
                                    + " answered."
                            : null;
        };
    }

    /**
     * Says why the daemon withheld a file.
     *
     * @param withheld The side.
     * @return The end of a sentence.
     */
    static String why(HeldFile.Content.Withheld withheld) {
        return switch (withheld.reason()) {
            case "tooLarge" -> "the file is too large to show";
            case "commitGone" -> "the machine does not have that commit";
            case NOT_TEXT -> "the file is not text";
            case "notARegularFile" -> "there is a link, a submodule or a directory, not a file";
            // A reason not known yet is still said, so the empty side is never without one.
            default -> "the file is withheld (" + withheld.reason() + ")";
        };
    }

    private static Lines.@Nullable Located located(HeldItem item, HeldFile file) {
        final HeldItem.Anchor anchor = item.anchor();
        if (anchor == null
                || !(file.on(anchor.side()) instanceof HeldFile.Content.Whole whole)
                || anchor.endLine() > ReadReview.lineCount(whole.bytes())) {
            return null;
        }
        return new Lines.Located(
                anchor.side().equals("old") ? Side.LEFT : Side.RIGHT,
                new LineRange(
                        Lines.inEditor(whole.bytes(), anchor.startLine() - 1),
                        Lines.inEditor(whole.bytes(), anchor.endLine())));
    }

    private static String noLine(HeldItem item) {
        return switch (item.operation()) {
            case "reply" ->
                    NO_CODE
                            + "this reply answers thread "
                            + item.thread()
                            + ", and the daemon does not say at which lines that thread is.";
            case "resolve" ->
                    NO_CODE
                            + "this resolves thread "
                            + item.thread()
                            + ", and the daemon does not say at which lines that thread is.";
            default -> NO_CODE + "this item names no lines.";
        };
    }
}

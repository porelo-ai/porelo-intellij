package org.fuin.porelo.intellij.gate;

import static org.fuin.porelo.intellij.gate.GateRefusals.shown;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.fuin.porelo.contracts.daemon.common.SourcePush;
import org.fuin.porelo.contracts.daemon.common.SourcePushState;
import org.fuin.porelo.contracts.daemon.common.WorkPullRequest;
import org.fuin.porelo.contracts.daemon.common.WorkTargetKind;
import org.fuin.porelo.contracts.daemon.gate.ApproveAnswer;
import org.fuin.porelo.contracts.daemon.gate.ApproveRequest;
import org.fuin.porelo.contracts.daemon.gate.CommentsAnswer;
import org.fuin.porelo.contracts.daemon.gate.CommentsRequest;
import org.fuin.porelo.contracts.daemon.gate.DecideItemDecision;
import org.fuin.porelo.contracts.daemon.gate.DecideItemRequest;
import org.fuin.porelo.contracts.daemon.gate.EditItemRequest;
import org.fuin.porelo.contracts.daemon.gate.HeldItemFileAnswer;
import org.fuin.porelo.contracts.daemon.gate.HeldItemFileRequest;
import org.fuin.porelo.contracts.daemon.gate.HeldItemFileSide;
import org.fuin.porelo.contracts.daemon.gate.HeldItemsAnswer;
import org.fuin.porelo.contracts.daemon.gate.HeldItemsRequest;
import org.fuin.porelo.contracts.daemon.gate.Operation;
import org.fuin.porelo.contracts.daemon.gate.PendingAnswer;
import org.fuin.porelo.contracts.daemon.gate.PendingRequest;
import org.fuin.porelo.contracts.daemon.gate.RejectAnswer;
import org.fuin.porelo.contracts.daemon.gate.RejectRequest;
import org.fuin.porelo.contracts.daemon.gate.ResolveThreadAnswer;
import org.fuin.porelo.contracts.daemon.gate.ResolveThreadRequest;
import org.fuin.porelo.contracts.daemon.gate.ReviewAnswer;
import org.fuin.porelo.contracts.daemon.gate.ReviewFile;
import org.fuin.porelo.contracts.daemon.gate.ReviewPageAnswer;
import org.fuin.porelo.contracts.daemon.gate.ReviewPageRequest;
import org.fuin.porelo.contracts.daemon.gate.ReviewPaged;
import org.fuin.porelo.contracts.daemon.gate.ReviewRequest;
import org.fuin.porelo.contracts.daemon.machine.LimitsRequest;
import org.fuin.porelo.contracts.daemon.projects.WatchProjectsAnswer;
import org.fuin.porelo.contracts.daemon.projects.WatchProjectsRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.ProjectsRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.Task;
import org.fuin.porelo.contracts.daemon.taskcontrol.WatchAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.WatchRequest;
import org.fuin.porelo.intellij.gate.Gate.Pending;
import org.fuin.porelo.intellij.gate.GateTransport.UnreadableAnswerException;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/** Asks the daemon and checks what its records leave open: counts, marks, pages and cursors. */
final class GateReplies {

    // A mark is a name of the contract's list; anything else could pose as the plugin's own words.
    private static final Pattern MARK = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,63}");

    private final GateTransport transport;

    GateReplies(GateTransport transport) {
        this.transport = transport;
    }

    LimitFactors limits() {
        final String line =
                transport
                        .read(
                                org.fuin.porelo.contracts.daemon.machine.Operation.LIMITS,
                                limits -> transport.machine().limits(new LimitsRequest(), limits))
                        .line();
        if (line.isEmpty()) {
            throw new GateException("The daemon's limits line '' does not name all four factors");
        }
        final LimitFactors factors;
        try {
            factors = LimitFactors.parse(line);
        } catch (IllegalArgumentException ex) {
            throw new GateException(
                    "The daemon's limits line '" + shown(line) + "' is refused: " + ex.getMessage(),
                    ex);
        }
        // The grammar takes a name left out as 1.0; porelod writes all four, so a line without them
        // is no daemon's.
        if (line.split(",", -1).length != 4) {
            throw new GateException(
                    "The daemon's limits line '"
                            + shown(line)
                            + "' does not name all four factors");
        }
        transport.applyLimits(factors);
        return factors;
    }

    List<Project> projects() {
        return projectsOf(
                transport
                        .read(
                                org.fuin.porelo.contracts.daemon.taskcontrol.Operation.PROJECTS,
                                limits -> transport.tasks().projects(new ProjectsRequest(), limits))
                        .projects());
    }

    void watch(Consumer<List<Project>> each) {
        final @Nullable WatchProjectsAnswer last =
                transport.watch(
                        org.fuin.porelo.contracts.daemon.projects.Operation.WATCH_PROJECTS,
                        (limits, first) ->
                                transport
                                        .projects()
                                        .watchProjects(
                                                new WatchProjectsRequest(),
                                                limits,
                                                answered -> {
                                                    first.run();
                                                    each.accept(
                                                            projectsOf(
                                                                    answered.value().projects()));
                                                    return true;
                                                }));
        if (last != null) {
            each.accept(projectsOf(last.projects()));
        }
    }

    Pending pending(String project, String repository) {
        final PendingRequest request =
                PendingRequest.builder().project(project).repository(repository).build();
        final PendingAnswer answer =
                transport.read(
                        Operation.PENDING, limits -> transport.gate().pending(request, limits));
        final List<PendingPush> pushes = new ArrayList<>();
        for (final org.fuin.porelo.contracts.daemon.gate.PendingPush push : answer.pending()) {
            pushes.add(
                    new PendingPush(
                            push.name(),
                            push.commit(),
                            push.subject(),
                            push.waiting(),
                            push.at(),
                            push.fetch(),
                            target(push.target()),
                            Protection.of(push.runtime(), push.lacks(), push.weaker())));
        }
        pushes.sort((one, other) -> other.at().compareTo(one.at()));
        return new Pending(answer.mirror(), pushes);
    }

    // Where a push goes is said before it is approved, so a checkout or a forge without its address
    // is refused rather than shown as a blank.
    private static @Nullable WorkTarget target(
            org.fuin.porelo.contracts.daemon.common.@Nullable WorkTarget target) {
        if (target == null) {
            return null;
        }
        final WorkTarget.Kind kind =
                switch (target.kind()) {
                    case WorkTargetKind.CHECKOUT -> WorkTarget.Kind.CHECKOUT;
                    case WorkTargetKind.FORGE -> WorkTarget.Kind.FORGE;
                    case WorkTargetKind.SOURCES -> WorkTarget.Kind.SOURCES;
                    default -> WorkTarget.Kind.UNKNOWN;
                };
        final @Nullable WorkPullRequest pull = target.pullRequest();
        return new WorkTarget(
                kind,
                kind == WorkTarget.Kind.SOURCES
                        ? target.address()
                        : filled(target.address(), "target.address"),
                target.branch(),
                pull == null
                        ? null
                        : new WorkTarget.PullRequest(
                                filled(pull.url(), "target.pullRequest.url"),
                                optionalFilled(pull.owner(), "target.pullRequest.owner"),
                                optionalFilled(pull.branch(), "target.pullRequest.branch")));
    }

    Review review(String project, String repository, String name, String commit) {
        final ReviewRequest request =
                ReviewRequest.builder().project(project).repository(repository).name(name).build();
        final ReviewAnswer answer =
                transport.read(
                        Operation.REVIEW, limits -> transport.gate().review(request, limits));
        final List<Review.File> files = filesOf(answer.files());
        final @Nullable ReviewPaged paged = answer.paged();
        if (paged != null) {
            final int whole = count(paged.files(), "files");
            @Nullable Integer next = optionalCount(paged.filesNext(), "filesNext");
            while (next != null) {
                // A page starts where the files read so far end, so none is read twice or left out.
                if (next != files.size() || files.size() >= whole) {
                    throw new GateException(
                            "The daemon's review of "
                                    + name
                                    + " asks for files from "
                                    + next
                                    + " after "
                                    + files.size()
                                    + " of "
                                    + whole);
                }
                final ReviewPageRequest from =
                        ReviewPageRequest.builder()
                                .project(project)
                                .repository(repository)
                                .name(name)
                                .commit(commit)
                                // The base the review was read against, never a default resolved
                                // again for a later page.
                                .against(paged.base())
                                .ignoreLineEndings(false)
                                .part("files")
                                .from(next)
                                .build();
                final ReviewPageAnswer page =
                        transport.read(
                                Operation.REVIEW_PAGE,
                                limits -> transport.gate().reviewPage(from, limits));
                final List<Review.File> more = filesOf(present(page.files(), "files"));
                // Every page brings a file, so pages end within the count the daemon named.
                if (more.isEmpty()) {
                    throw new GateException(
                            "The daemon's review of "
                                    + name
                                    + " sent a page of files without a file");
                }
                files.addAll(more);
                next = optionalCount(page.next(), "next");
            }
            if (files.size() != whole) {
                throw new GateException(
                        "The daemon's review of "
                                + name
                                + " holds "
                                + files.size()
                                + " files, but says it has "
                                + whole);
            }
        }
        return new Review(
                answer.diff(),
                answer.log(),
                files,
                answer.asked(),
                answer.base(),
                optionalFilled(answer.baseBranch(), "baseBranch"));
    }

    List<String> comments(String project, String repository, String name) {
        final List<String> pages = new ArrayList<>();
        final Set<String> cursors = new HashSet<>();
        @Nullable String cursor = null;
        do {
            final CommentsRequest request = new CommentsRequest(project, repository, name, cursor);
            final CommentsAnswer answer =
                    transport.read(
                            Operation.COMMENTS,
                            limits -> transport.gate().comments(request, limits));
            pages.add(answer.sarif());
            cursor = answer.cursor();
            if (cursor != null && !cursors.add(cursor)) {
                throw new GateException(
                        "The threads of "
                                + name
                                + " answered the cursor "
                                + shown(cursor)
                                + " again");
            }
        } while (cursor != null);
        return pages;
    }

    boolean resolveThread(
            String project, String repository, String name, String thread, boolean reopen) {
        if (thread.isBlank()) {
            // A blank answer would then pass the check below as the thread asked for.
            throw new IllegalArgumentException("A thread to resolve is never blank");
        }
        final ResolveThreadRequest request =
                new ResolveThreadRequest(project, repository, name, thread, reopen ? true : null);
        final ResolveThreadAnswer answer =
                transport.read(
                        Operation.RESOLVE_THREAD,
                        limits -> transport.gate().resolveThread(request, limits));
        if (!thread.equals(answer.thread())) {
            throw new GateException(
                    "The daemon resolved another thread than "
                            + shown(thread)
                            + ": "
                            + shown(answer.thread()));
        }
        return switch (answer.state()) {
            case "resolved" -> true;
            case "open" -> false;
            default ->
                    throw new GateException(
                            "The daemon answered a thread's state that is neither open nor"
                                    + " resolved: "
                                    + shown(answer.state()));
        };
    }

    Approved approve(
            String project,
            String repository,
            String name,
            @Nullable String branch,
            String commit) {
        final ApproveRequest request =
                ApproveRequest.builder()
                        .project(project)
                        .repository(repository)
                        .name(name)
                        .branch(branch)
                        .commit(commit)
                        .build();
        final ApproveAnswer answer;
        try {
            answer =
                    transport.forward(
                            Operation.APPROVE, limits -> transport.gate().approve(request, limits));
        } catch (UnreadableAnswerException ex) {
            throw went(ex);
        }
        try {
            final @Nullable String endUnkept = optionalFilled(answer.endUnkept(), "endUnkept");
            final @Nullable String pullRequest =
                    optionalFilled(answer.pullRequest(), "pullRequest");
            // Work from a checkout Porelo made goes to its task's sources alone; both empty say so,
            // and nothing forwarded opens no pull request.
            if (answer.forwarded().isEmpty() && answer.branch().isEmpty()) {
                return new Approved(
                        null,
                        null,
                        endUnkept,
                        null,
                        sources(answer.sources()),
                        answer.outsideSources() == null ? List.of() : answer.outsideSources());
            }
            return new Approved(
                    filled(answer.forwarded(), "forwarded"),
                    filled(answer.branch(), "branch"),
                    endUnkept,
                    pullRequest,
                    List.of(),
                    List.of());
        } catch (GateException ex) {
            throw went(ex);
        }
    }

    private static List<Approved.Source> sources(@Nullable List<SourcePush> sources) {
        if (sources == null || sources.isEmpty()) {
            throw new GateException("The daemon named neither a branch nor a source it went to");
        }
        return sources.stream().map(GateReplies::source).toList();
    }

    private static Approved.Source source(SourcePush source) {
        final String directory = filled(source.directory(), "directory");
        return switch (source.state()) {
            case SourcePushState.PUSHED ->
                    new Approved.Source(
                            directory,
                            filled(source.address(), "address"),
                            filled(source.branch(), "branch"),
                            true,
                            source.detail());
            case SourcePushState.UNCHANGED ->
                    new Approved.Source(
                            directory, source.address(), source.branch(), false, source.detail());
            default ->
                    throw new GateException(
                            "The daemon answered a source's state that is neither pushed nor"
                                    + " unchanged: "
                                    + shown(source.state()));
        };
    }

    // The push went: the person must not take the refusal for nothing done. A blank name cannot
    // name it, so the words say only that it went.
    private static GateException went(GateException ex) {
        return new GateException("The push went, but: " + ex.getMessage(), ex);
    }

    Rejected reject(
            String project, String repository, String name, String reviewed, String reason) {
        final RejectRequest request =
                RejectRequest.builder()
                        .project(project)
                        .repository(repository)
                        .name(name)
                        .reviewed(reviewed)
                        .reason(reason)
                        .build();
        final RejectAnswer answer;
        try {
            answer =
                    transport.forward(
                            Operation.REJECT, limits -> transport.gate().reject(request, limits));
        } catch (UnreadableAnswerException ex) {
            throw dropped(name, ex);
        }
        try {
            return new Rejected(answer.told(), optionalFilled(answer.endUnkept(), "endUnkept"));
        } catch (GateException ex) {
            throw dropped(name, ex);
        }
    }

    // The push was dropped: the person must not take the refusal for nothing done.
    private static GateException dropped(String name, GateException ex) {
        return new GateException("Dropped " + name + ", but: " + ex.getMessage(), ex);
    }

    void watchHeld(Consumer<HeldState> each) {
        final @Nullable WatchAnswer last =
                transport.watch(
                        org.fuin.porelo.contracts.daemon.taskcontrol.Operation.WATCH,
                        (limits, first) ->
                                transport
                                        .tasks()
                                        .watch(
                                                new WatchRequest(),
                                                limits,
                                                answered -> {
                                                    first.run();
                                                    each.accept(heldOf(answered.value()));
                                                    return true;
                                                }));
        if (last != null) {
            each.accept(heldOf(last));
        }
    }

    private static HeldState heldOf(WatchAnswer answer) {
        final Map<String, @Nullable Integer> counts = new LinkedHashMap<>();
        final Map<String, String> revisions = new LinkedHashMap<>();
        final Map<String, Protection> protections = new LinkedHashMap<>();
        for (final Task task : answer.tasks()) {
            counts.put(task.name(), optionalCount(task.held(), "held"));
            final @Nullable String revision = task.heldRevision();
            if (revision != null) {
                revisions.put(task.name(), revision);
            }
            protections.put(
                    task.name(), Protection.of(task.runtime(), task.lacks(), task.weaker()));
        }
        return new HeldState(counts, revisions, protections);
    }

    HeldList heldItems(@Nullable String task) {
        final List<HeldItem> items = new ArrayList<>();
        // A task may be named on every page; it is said once.
        final Set<String> unreadable = new LinkedHashSet<>();
        final Set<String> cursors = new HashSet<>();
        @Nullable String cursor = null;
        do {
            final HeldItemsRequest request = new HeldItemsRequest(task, cursor);
            final HeldItemsAnswer answer =
                    transport.read(
                            Operation.HELD_ITEMS,
                            limits -> transport.gate().heldItems(request, limits));
            for (final org.fuin.porelo.contracts.daemon.gate.HeldItem item : answer.items()) {
                items.add(heldItem(item));
            }
            final @Nullable List<String> unread = answer.unreadable();
            if (unread != null) {
                unreadable.addAll(unread);
            }
            cursor = answer.cursor();
            if (cursor != null && !cursors.add(cursor)) {
                throw new GateException(
                        "The held items answered the cursor " + shown(cursor) + " again");
            }
        } while (cursor != null);
        return new HeldList(items, List.copyOf(unreadable));
    }

    void decideItem(HeldItem item, HeldItem.Decision decision) {
        if (!item.decisions().contains(decision)) {
            throw new IllegalArgumentException(
                    "An "
                            + item.direction().wire()
                            + " "
                            + item.operation()
                            + " item is not decided with "
                            + decision.wire());
        }
        final DecideItemRequest request =
                new DecideItemRequest(
                        item.task(),
                        item.id(),
                        item.digest(),
                        switch (decision) {
                            case RELEASE -> DecideItemDecision.RELEASE;
                            case REFUSE -> DecideItemDecision.REFUSE;
                            case PASS -> DecideItemDecision.PASS;
                            case DISMISS -> DecideItemDecision.DISMISS;
                        });
        transport.read(
                Operation.DECIDE_ITEM, limits -> transport.gate().decideItem(request, limits));
    }

    HeldItem editItem(HeldItem item, String text) {
        if (!item.editable()) {
            throw new IllegalArgumentException(
                    "The text of an "
                            + item.direction().wire()
                            + " "
                            + item.operation()
                            + " item is not changed");
        }
        final EditItemRequest request =
                new EditItemRequest(item.task(), item.id(), item.digest(), text);
        final HeldItem changed =
                heldItem(
                        transport
                                .read(
                                        Operation.EDIT_ITEM,
                                        limits -> transport.gate().editItem(request, limits))
                                .item());
        if (!changed.task().equals(item.task()) || !changed.id().equals(item.id())) {
            throw new GateException(
                    "The daemon answered another item than "
                            + shown(item.id())
                            + ": "
                            + shown(changed.id()));
        }
        return changed;
    }

    HeldFile heldFile(HeldItem item) {
        if (item.anchor() == null) {
            throw new IllegalArgumentException(
                    "A " + item.operation() + " item names no lines of a file");
        }
        final HeldItemFileRequest request = new HeldItemFileRequest(item.task(), item.id());
        final HeldItemFileAnswer answer =
                transport.read(
                        Operation.HELD_ITEM_FILE,
                        limits -> transport.gate().heldItemFile(request, limits));
        if (!answer.commit().equals(item.linesCommit())) {
            throw new GateException(
                    "The daemon answered the file at "
                            + shown(answer.commit())
                            + ", not at the commit of the comment's lines, "
                            + shown(item.linesCommit()));
        }
        return new HeldFile(
                answer.commit(), answer.base(), content(answer.old()), content(answer.new_()));
    }

    private static HeldFile.@Nullable Content content(@Nullable HeldItemFileSide side) {
        if (side == null) {
            return null;
        }
        final @Nullable String withheld = side.withheld();
        final @Nullable String content = side.content();
        if (withheld != null && content == null) {
            return new HeldFile.Content.Withheld(shown(withheld));
        }
        if (withheld != null || content == null) {
            throw new GateException(
                    "The daemon answered a side of a file with neither or both of its content and"
                            + " why it is withheld");
        }
        try {
            return new HeldFile.Content.Whole(java.util.Base64.getDecoder().decode(content));
        } catch (IllegalArgumentException ex) {
            throw new GateException("The daemon answered a file that is not in base64", ex);
        }
    }

    private static List<Project> projectsOf(
            List<org.fuin.porelo.contracts.daemon.common.Project> answered) {
        final List<Project> projects = new ArrayList<>();
        for (final org.fuin.porelo.contracts.daemon.common.Project project : answered) {
            final List<Project.Repository> repositories = new ArrayList<>();
            for (final org.fuin.porelo.contracts.daemon.common.Repository repository :
                    project.repositories()) {
                repositories.add(
                        new Project.Repository(
                                repository.name(),
                                repository.own(),
                                count(repository.pending(), "pending")));
            }
            projects.add(
                    new Project(project.name(), repositories, count(project.pending(), "pending")));
        }
        return projects;
    }

    private static HeldItem heldItem(org.fuin.porelo.contracts.daemon.gate.HeldItem item) {
        final HeldItem.Direction direction =
                switch (item.direction()) {
                    case "outgoing" -> HeldItem.Direction.OUTGOING;
                    case "incoming" -> HeldItem.Direction.INCOMING;
                    default ->
                            throw new GateException(
                                    "The daemon answered a held item going neither out nor in: "
                                            + shown(item.direction()));
                };
        // An incoming item is shown by the forge account it came from; without it, who wrote it is
        // unknown.
        final @Nullable String from =
                direction == HeldItem.Direction.INCOMING
                        ? present(item.from(), "from")
                        : item.from();
        final String operation = item.operation();
        if (!MARK.matcher(operation).matches()) {
            throw new GateException(
                    "The daemon answered a held item whose operation is no word: "
                            + shown(operation));
        }
        // What a release sends is shown whole: a comment without its lines, or a reply or resolve
        // without its thread, could not be shown as it would go out.
        final HeldItem.@Nullable Anchor anchor;
        final @Nullable String thread;
        final String text;
        switch (operation) {
            case "comment" -> {
                anchor = anchor(item);
                thread = null;
                text = present(item.text(), "text");
            }
            case "reply" -> {
                anchor = null;
                thread = filled(present(item.thread(), "thread"), "thread");
                text = present(item.text(), "text");
            }
            case "resolve" -> {
                anchor = null;
                thread = filled(present(item.thread(), "thread"), "thread");
                // A resolve says nothing; one that came with text shows it, never drops it.
                text = item.text() == null ? "" : item.text();
            }
            default -> {
                // Listed by its word so nothing held is hidden; HeldItem offers it no decision.
                anchor = null;
                thread = item.thread();
                text = item.text() == null ? "" : item.text();
            }
        }
        return new HeldItem(
                item.id(),
                item.task(),
                item.place(),
                direction,
                item.destination(),
                operation,
                anchor,
                thread,
                item.suggestion(),
                item.commit(),
                text,
                item.digest(),
                from,
                item.at(),
                count(item.run(), "run"),
                mark(item.mark()),
                Boolean.TRUE.equals(item.edited()),
                undelivered(item.undelivered()),
                protection(item, direction));
    }

    // What came from the forge no task wrote, so no task's protection is said of it.
    private static @Nullable Protection protection(
            org.fuin.porelo.contracts.daemon.gate.HeldItem item, HeldItem.Direction direction) {
        return direction == HeldItem.Direction.INCOMING
                ? null
                : Protection.of(item.runtime(), item.lacks(), item.weaker());
    }

    // The daemon's own words, shown as plain text; a reason of blanks says nothing.
    private static HeldItem.@Nullable Undelivered undelivered(
            org.fuin.porelo.contracts.daemon.gate.@Nullable HeldItemUndelivered undelivered) {
        if (undelivered == null) {
            return null;
        }
        final @Nullable String reason = undelivered.reason();
        return new HeldItem.Undelivered(
                shown(undelivered.outcome()),
                reason == null || reason.isBlank() ? null : shown(reason.strip()));
    }

    private static @Nullable String mark(@Nullable String mark) {
        if (mark != null && !MARK.matcher(mark).matches()) {
            throw new GateException(
                    "The daemon answered a held item whose mark is no word: " + shown(mark));
        }
        return mark;
    }

    private static HeldItem.Anchor anchor(org.fuin.porelo.contracts.daemon.gate.HeldItem item) {
        final String side = present(item.side(), "side");
        final int start = count(present(item.startLine(), "startLine"), "startLine");
        final int end = count(present(item.endLine(), "endLine"), "endLine");
        if (!side.equals("old") && !side.equals("new")) {
            throw new GateException(
                    "The daemon answered a comment on neither the old nor the new side: "
                            + shown(side));
        }
        if (start < 1 || end < start) {
            throw new GateException(
                    "The daemon answered a comment on lines " + start + " to " + end);
        }
        return new HeldItem.Anchor(
                present(item.path(), "path"), side, start, end, item.originalCommit());
    }

    private static List<Review.File> filesOf(List<ReviewFile> answered) {
        final List<Review.File> files = new ArrayList<>();
        for (final ReviewFile file : answered) {
            files.add(
                    new Review.File(
                            file.path(),
                            file.status(),
                            lines(file.added(), "added"),
                            lines(file.removed(), "removed"),
                            file.rank(),
                            file.reason()));
        }
        return files;
    }

    // What the contract leaves out in some answers, and this one needs.
    private static <T> T present(@Nullable T value, String field) {
        if (value == null) {
            throw new GateException("The daemon answered without '" + field + "'");
        }
        return value;
    }

    // A field the contract gives as a name or a sentence; a blank one would show as nothing.
    private static String filled(String text, String field) {
        if (text.isBlank()) {
            throw new GateException("The daemon answered a blank '" + field + "'");
        }
        return text;
    }

    private static @Nullable String optionalFilled(@Nullable String text, String field) {
        return text == null ? null : filled(text, field);
    }

    // A binary file has no lines to count, which the daemon says with -1.
    private static int lines(long value, String field) {
        return value == -1 ? -1 : count(value, field);
    }

    private static @Nullable Integer optionalCount(@Nullable Long value, String field) {
        return value == null ? null : count(value, field);
    }

    // A count is not negative, and one an int cannot hold is refused, never cut to fit.
    private static int count(long value, String field) {
        if (value < 0 || value > Integer.MAX_VALUE) {
            throw new GateException(
                    "The daemon answered '" + field + "' with " + value + ", which is no count");
        }
        return (int) value;
    }
}

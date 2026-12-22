package org.fuin.porelo.intellij.gate;

import static org.fuin.porelo.intellij.gate.GateRefusals.shown;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.fuin.porelo.intellij.gate.Gate.Pending;
import org.fuin.porelo.intellij.gate.Gate.Stored;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/** Reads and validates daemon replies, including records, paged lists, and streamed answers. */
final class GateReplies {

    /** What the daemon takes as a comment's id. */
    private static final Pattern COMMENT_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    // A mark is a name of the interface's enum; anything else could pose as the plugin's own words.
    private static final Pattern MARK = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,63}");

    private final GateTransport transport;

    GateReplies(GateTransport transport) {
        this.transport = transport;
    }

    LimitFactors limits() {
        final String line = string(transport.read("Limits", Map.of()), "line");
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
        return projectsOf(transport.read("Projects", Map.of()));
    }

    void watch(java.util.function.Consumer<List<Project>> each) {
        transport.watch("WatchProjects", reply -> each.accept(projectsOf(reply)));
    }

    Pending pending(String project, String repository) {
        final Map<String, Object> reply =
                transport.read("Pending", parameters(project, repository));
        final List<PendingPush> pushes = new ArrayList<>();
        for (final Map<String, Object> push : objects(reply, "pending")) {
            pushes.add(
                    new PendingPush(
                            string(push, "name"),
                            string(push, "commit"),
                            string(push, "subject"),
                            string(push, "waiting"),
                            string(push, "at"),
                            string(push, "fetch"),
                            optionalString(push, "sourceLevel"),
                            optionalString(push, "sourceWords"),
                            optionalString(push, "riskClass"),
                            approvalsNeeded(push),
                            optionalString(push, "task"),
                            push.get("review") == null ? null : summary(object(push, "review"))));
        }
        pushes.sort((one, other) -> other.at().compareTo(one.at()));
        return new Pending(string(reply, "mirror"), pushes);
    }

    Review review(String project, String repository, String name, String commit) {
        final Map<String, Object> call = parameters(project, repository);
        call.put("name", name);
        final Map<String, Object> reply = transport.read("Review", call);
        final List<Review.File> files = filesOf(objects(reply, "files"));
        if (reply.get("paged") != null) {
            final Map<String, Object> paged = object(reply, "paged");
            final int whole = number(paged, "files");
            // The base Review read against, never a default resolved again for a later page.
            final String base = string(paged, "base");
            @Nullable Integer next = optionalNumber(paged, "filesNext");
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
                final Map<String, Object> page = parameters(project, repository);
                page.put("name", name);
                page.put("commit", commit);
                page.put("against", base);
                page.put("ignoreLineEndings", false);
                page.put("part", "files");
                page.put("from", next);
                final Map<String, Object> answer = transport.read("ReviewPage", page);
                final List<Review.File> more = filesOf(objects(answer, "files"));
                // Every page brings a file, so pages end within the count the daemon named.
                if (more.isEmpty()) {
                    throw new GateException(
                            "The daemon's review of "
                                    + name
                                    + " sent a page of files without a file");
                }
                files.addAll(more);
                next = optionalNumber(answer, "next");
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
        // Absent when the task is gone; anything but text is no answer to what it asked.
        final Object asked = reply.get("asked");
        if (asked != null && !(asked instanceof String)) {
            throw new GateException("The daemon answered 'asked' with no text: " + shown(reply));
        }
        return new Review(
                string(reply, "diff"),
                string(reply, "log"),
                files,
                (String) asked,
                optionalString(reply, "base"));
    }

    Stored comment(
            String project,
            String repository,
            String name,
            String sarif,
            @Nullable String replyTo,
            String id) {
        if (!COMMENT_ID.matcher(id).matches()) {
            throw new IllegalArgumentException(
                    "A comment's id is 1 to 64 of A-Z, a-z, 0-9, '.', '_' and '-': '" + id + "'");
        }
        final Map<String, Object> call = parameters(project, repository);
        call.put("name", name);
        call.put("sarif", sarif);
        if (replyTo != null) {
            call.put("replyTo", replyTo);
        }
        call.put("id", id);
        final Map<String, Object> reply = transport.read("Comment", call);
        return new Stored(string(reply, "guid"), filled(reply, "thread"), string(reply, "sarif"));
    }

    List<String> comments(String project, String repository, String name) {
        final List<String> pages = new ArrayList<>();
        final java.util.Set<String> cursors = new java.util.HashSet<>();
        @Nullable String cursor = null;
        do {
            final Map<String, Object> call = parameters(project, repository);
            call.put("name", name);
            if (cursor != null) {
                call.put("cursor", cursor);
            }
            final Map<String, Object> reply = transport.read("Comments", call);
            pages.add(string(reply, "sarif"));
            cursor = optionalString(reply, "cursor");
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
        final Map<String, Object> call = parameters(project, repository);
        call.put("name", name);
        call.put("thread", thread);
        if (reopen) {
            call.put("reopen", true);
        }
        final Map<String, Object> reply = transport.read("ResolveThread", call);
        if (!thread.equals(string(reply, "thread"))) {
            throw new GateException(
                    "ResolveThread of " + thread + " answered for another thread: " + shown(reply));
        }
        return switch (string(reply, "state")) {
            case "resolved" -> true;
            case "open" -> false;
            default ->
                    throw new GateException(
                            "ResolveThread answered a state that is neither open nor resolved: "
                                    + shown(reply));
        };
    }

    Approved approve(String project, String repository, String name, String branch, String commit) {
        final Map<String, Object> call = parameters(project, repository);
        call.put("name", name);
        call.put("branch", branch);
        call.put("commit", commit);
        final Map<String, Object> reply = transport.forward("Approve", call);
        try {
            return new Approved(
                    filled(reply, "forwarded") + " onto " + filled(reply, "branch"),
                    optionalFilled(reply, "endUnkept"),
                    optionalFilled(reply, "pullRequest"));
        } catch (GateException ex) {
            // The push went: the person must not take the refusal for nothing done. A blank name
            // cannot name it, so the words say only that it went.
            throw new GateException("The push went, but: " + ex.getMessage(), ex);
        }
    }

    Rejected reject(
            String project, String repository, String name, String reviewed, String reason) {
        final Map<String, Object> call = parameters(project, repository);
        call.put("name", name);
        call.put("reviewed", reviewed);
        call.put("reason", reason);
        final Map<String, Object> reply = transport.forward("Reject", call);
        if (!(reply.get("told") instanceof Boolean told)) {
            throw new GateException("Reject answered without 'told': " + shown(reply));
        }
        try {
            return new Rejected(told, optionalFilled(reply, "endUnkept"));
        } catch (GateException ex) {
            // The push was dropped: the person must not take the refusal for nothing done.
            throw new GateException("Dropped " + name + ", but: " + ex.getMessage(), ex);
        }
    }

    void watchHeld(java.util.function.Consumer<Map<String, @Nullable Integer>> each) {
        transport.watch(
                "Watch",
                reply -> {
                    final Map<String, @Nullable Integer> held = new LinkedHashMap<>();
                    for (final Map<String, Object> task : objects(reply, "tasks")) {
                        held.put(string(task, "name"), optionalNumber(task, "held"));
                    }
                    each.accept(held);
                });
    }

    HeldList heldItems(@Nullable String task) {
        final List<HeldItem> items = new ArrayList<>();
        // A task may be named on every page; it is said once.
        final java.util.Set<String> unreadable = new java.util.LinkedHashSet<>();
        final java.util.Set<String> cursors = new java.util.HashSet<>();
        @Nullable String cursor = null;
        do {
            final Map<String, Object> call = new LinkedHashMap<>();
            if (task != null) {
                call.put("task", task);
            }
            if (cursor != null) {
                call.put("cursor", cursor);
            }
            final Map<String, Object> reply = transport.read("HeldItems", call);
            for (final Map<String, Object> item : objects(reply, "items")) {
                items.add(heldItem(item));
            }
            unreadable.addAll(optionalStrings(reply, "unreadable"));
            cursor = optionalString(reply, "cursor");
            if (cursor != null && !cursors.add(cursor)) {
                throw new GateException(
                        "HeldItems answered the cursor " + shown(cursor) + " again");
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
        final Map<String, Object> call = new LinkedHashMap<>();
        call.put("task", item.task());
        call.put("id", item.id());
        call.put("digest", item.digest());
        call.put("decision", decision.wire());
        transport.read("DecideItem", call);
    }

    private static List<Project> projectsOf(Map<String, Object> reply) {
        final List<Project> projects = new ArrayList<>();
        for (final Map<String, Object> project : objects(reply, "projects")) {
            final List<Project.Repository> repositories = new ArrayList<>();
            for (final Map<String, Object> repository : objects(project, "repositories")) {
                repositories.add(
                        new Project.Repository(
                                string(repository, "name"),
                                flag(repository, "own"),
                                string(repository, "upstream"),
                                number(repository, "pending")));
            }
            projects.add(
                    new Project(string(project, "name"), repositories, number(project, "pending")));
        }
        return projects;
    }

    // Fewer than one would read as approval needing nobody.
    private static @Nullable Integer approvalsNeeded(Map<String, Object> push) {
        if (push.get("approvalsNeeded") == null) {
            return null;
        }
        final int needed = number(push, "approvalsNeeded");
        if (needed < 1) {
            throw new GateException(
                    "The daemon answered 'approvalsNeeded' with "
                            + needed
                            + ", which needs nobody");
        }
        return needed;
    }

    private static ReviewSummary summary(Map<String, Object> review) {
        final List<ReviewSummary.Run> runs = new ArrayList<>();
        for (final Map<String, Object> run : objects(review, "runs")) {
            runs.add(
                    new ReviewSummary.Run(
                            string(run, "run"),
                            string(run, "name"),
                            string(run, "kind"),
                            string(run, "state"),
                            number(run, "findings"),
                            number(run, "openFindings")));
        }
        return new ReviewSummary(
                number(review, "round"),
                number(review, "openFindings"),
                number(review, "openThreads"),
                number(review, "heldInbound"),
                number(review, "waitingOutbound"),
                runs);
    }

    // Absent is none; anything but a list of text is no answer to what it asked.
    private static List<String> optionalStrings(Map<String, Object> reply, String field) {
        final Object value = reply.get(field);
        if (value == null) {
            return List.of();
        }
        final List<String> texts = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (final Object entry : list) {
                if (!(entry instanceof String text)) {
                    throw new GateException(
                            "The daemon's '"
                                    + field
                                    + "' holds something that is not text: "
                                    + shown(reply));
                }
                texts.add(text);
            }
            return texts;
        }
        throw new GateException(
                "The daemon answered '" + field + "' with no list: " + shown(reply));
    }

    private static HeldItem heldItem(Map<String, Object> item) {
        final String way = string(item, "direction");
        final HeldItem.Direction direction =
                switch (way) {
                    case "outgoing" -> HeldItem.Direction.OUTGOING;
                    case "incoming" -> HeldItem.Direction.INCOMING;
                    default ->
                            throw new GateException(
                                    "The daemon answered a held item going neither out nor in: "
                                            + shown(item));
                };
        // An incoming item is shown by the forge account it came from; without it, who wrote it is
        // unknown.
        final @Nullable String from =
                direction == HeldItem.Direction.INCOMING
                        ? string(item, "from")
                        : optionalString(item, "from");
        final String operation = string(item, "operation");
        if (!MARK.matcher(operation).matches()) {
            throw new GateException(
                    "The daemon answered a held item whose operation is no word: " + shown(item));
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
                text = string(item, "text");
            }
            case "reply" -> {
                anchor = null;
                thread = filled(item, "thread");
                text = string(item, "text");
            }
            case "resolve" -> {
                anchor = null;
                thread = filled(item, "thread");
                // A resolve says nothing; one that came with text shows it, never drops it.
                final @Nullable String said = optionalString(item, "text");
                text = said == null ? "" : said;
            }
            default -> {
                // Listed by its word so nothing held is hidden; HeldItem offers it no decision.
                anchor = null;
                thread = optionalString(item, "thread");
                final @Nullable String said = optionalString(item, "text");
                text = said == null ? "" : said;
            }
        }
        return new HeldItem(
                string(item, "id"),
                string(item, "task"),
                string(item, "place"),
                direction,
                string(item, "destination"),
                operation,
                anchor,
                thread,
                optionalString(item, "suggestion"),
                string(item, "commit"),
                text,
                string(item, "digest"),
                from,
                string(item, "at"),
                number(item, "run"),
                mark(item));
    }

    private static @Nullable String mark(Map<String, Object> item) {
        final @Nullable String mark = optionalString(item, "mark");
        if (mark != null && !MARK.matcher(mark).matches()) {
            throw new GateException(
                    "The daemon answered a held item whose mark is no word: " + shown(item));
        }
        return mark;
    }

    private static HeldItem.Anchor anchor(Map<String, Object> item) {
        final String side = string(item, "side");
        final int start = number(item, "startLine");
        final int end = number(item, "endLine");
        if (!side.equals("old") && !side.equals("new")) {
            throw new GateException(
                    "The daemon answered a comment on neither the old nor the new side: "
                            + shown(item));
        }
        if (start < 1 || end < start) {
            throw new GateException(
                    "The daemon answered a comment on lines "
                            + start
                            + " to "
                            + end
                            + ": "
                            + shown(item));
        }
        return new HeldItem.Anchor(string(item, "path"), side, start, end);
    }

    private static Map<String, Object> parameters(String project, String repository) {
        final Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("project", project);
        parameters.put("repository", repository);
        return parameters;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> objects(Map<String, Object> reply, String field) {
        if (!(reply.get(field) instanceof List<?> list)) {
            throw new GateException("The daemon answered without '" + field + "': " + shown(reply));
        }
        final List<Map<String, Object>> objects = new ArrayList<>();
        for (final Object entry : list) {
            if (!(entry instanceof Map<?, ?> map)) {
                throw new GateException(
                        "The daemon's '"
                                + field
                                + "' holds something that is not an object: "
                                + shown(entry));
            }
            objects.add((Map<String, Object>) map);
        }
        return objects;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Map<String, Object> reply, String field) {
        if (!(reply.get(field) instanceof Map<?, ?> map)) {
            throw new GateException(
                    "The daemon answered '" + field + "' with no object: " + shown(reply));
        }
        return (Map<String, Object>) map;
    }

    // Absent is absent; anything but text is no answer to what it asked.
    private static @Nullable String optionalString(Map<String, Object> reply, String field) {
        final Object value = reply.get(field);
        if (value == null) {
            return null;
        }
        if (!(value instanceof String text)) {
            throw new GateException(
                    "The daemon answered '" + field + "' with no text: " + shown(reply));
        }
        return text;
    }

    // A field the contract gives as a name or a sentence; a blank one would show as nothing.
    private static String filled(Map<String, Object> reply, String field) {
        return notBlank(reply, field, string(reply, field));
    }

    private static @Nullable String optionalFilled(Map<String, Object> reply, String field) {
        final @Nullable String text = optionalString(reply, field);
        return text == null ? null : notBlank(reply, field, text);
    }

    private static String notBlank(Map<String, Object> reply, String field, String text) {
        if (text.isBlank()) {
            throw new GateException("The daemon answered a blank '" + field + "': " + shown(reply));
        }
        return text;
    }

    private static String string(Map<String, Object> reply, String field) {
        if (!(reply.get(field) instanceof String value)) {
            throw new GateException("The daemon answered without '" + field + "': " + shown(reply));
        }
        return value;
    }

    private static boolean flag(Map<String, Object> reply, String field) {
        if (!(reply.get(field) instanceof Boolean value)) {
            throw new GateException("The daemon answered without '" + field + "': " + shown(reply));
        }
        return value;
    }

    private static List<Review.File> filesOf(List<Map<String, Object>> answered) {
        final List<Review.File> files = new ArrayList<>();
        for (final Map<String, Object> file : answered) {
            files.add(
                    new Review.File(
                            string(file, "path"),
                            string(file, "status"),
                            number(file, "added"),
                            number(file, "removed"),
                            string(file, "rank"),
                            string(file, "reason"),
                            optionalString(file, "riskClass")));
        }
        return files;
    }

    private static @Nullable Integer optionalNumber(Map<String, Object> reply, String field) {
        return reply.get(field) == null ? null : number(reply, field);
    }

    // A count is whole and not negative, and one an int cannot hold is refused, never cut to fit.
    private static int number(Map<String, Object> reply, String field) {
        if (!(reply.get(field) instanceof Number value)) {
            throw new GateException("The daemon answered without '" + field + "': " + shown(reply));
        }
        final double count = value.doubleValue();
        if (count != Math.rint(count) || count < 0 || count > Integer.MAX_VALUE) {
            throw new GateException(
                    "The daemon answered '" + field + "' with " + value + ", which is no count");
        }
        return value.intValue();
    }
}

package org.fuin.porelo.intellij;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Completes what a test's stand-in daemon answers with the members the contract requires and the
 * test says nothing about, so each test names only what it is about. What a test gives stays as it
 * is.
 */
public final class DaemonDocuments {

    private DaemonDocuments() {}

    /**
     * Gives an answer of the daemon about itself.
     *
     * @return The answer.
     */
    public static Map<String, Object> info() {
        final Map<String, Object> info = new HashMap<>();
        texts(info, "vendor", "product", "version", "url");
        info.put("contracts", List.of());
        return info;
    }

    /**
     * Completes an answer of projects.
     *
     * @param answer The answer, its projects with their repositories.
     * @return The whole answer.
     */
    public static Map<String, Object> projects(Map<String, ?> answer) {
        return each(answer, "projects", DaemonDocuments::project);
    }

    /**
     * Completes an answer of tasks.
     *
     * @param answer The answer, with its tasks.
     * @return The whole answer.
     */
    public static Map<String, Object> tasks(Map<String, ?> answer) {
        final Map<String, Object> whole = each(answer, "tasks", DaemonDocuments::task);
        whole.putIfAbsent("unrecognized", List.of());
        return whole;
    }

    /**
     * Completes an answer of the limits.
     *
     * @param answer The answer, with its line.
     * @return The whole answer.
     */
    public static Map<String, Object> limits(Map<String, ?> answer) {
        final Map<String, Object> whole = new HashMap<>(answer);
        for (final String factor : List.of("services", "machines", "polling", "retries")) {
            whole.putIfAbsent(factor, 1.0);
        }
        return whole;
    }

    /**
     * Completes an answer of what waits.
     *
     * @param answer The answer, with its pushes.
     * @return The whole answer.
     */
    public static Map<String, Object> pending(Map<String, ?> answer) {
        final Map<String, Object> whole = new HashMap<>(answer);
        whole.putIfAbsent("mode", "");
        whole.putIfAbsent("seededFrom", "");
        return whole;
    }

    private static Map<String, Object> project(Map<String, Object> given) {
        final Map<String, Object> project =
                each(given, "repositories", DaemonDocuments::repository);
        texts(project, "securityClass", "file", "mirror", "lastUsed", "preparedState");
        texts(project, "behindMeasured", "behindReason", "behindDetail");
        counts(project, "tasks", "running", "behind");
        flags(project, "carried", "hostedHere", "prepared");
        project.putIfAbsent("credentials", Map.of());
        return project;
    }

    private static Map<String, Object> repository(Map<String, Object> given) {
        final Map<String, Object> repository = new HashMap<>(given);
        texts(repository, "mirror", "behindMeasured", "behindReason", "behindDetail");
        texts(repository, "agent", "nickname", "goesBy");
        counts(repository, "behind", "tasks", "running");
        repository.putIfAbsent("egress", List.of());
        final Map<String, Object> limits = new HashMap<>();
        texts(limits, "memory", "cpus", "memoryFrom", "cpusFrom", "pidsFrom");
        counts(limits, "pids");
        repository.putIfAbsent("limits", limits);
        return repository;
    }

    private static Map<String, Object> task(Map<String, Object> given) {
        final Map<String, Object> task = new HashMap<>(given);
        texts(task, "project", "repository", "commit", "securityClass", "state", "agent");
        texts(task, "provider", "model", "modelLabel", "modelFrom", "mode", "prompt", "branch");
        texts(task, "forgeBranch", "certifiedUntil", "since", "activity", "lastWrote");
        texts(task, "workspace", "waitingFor", "clearance", "label", "callerKey", "task", "short");
        texts(task, "named", "display", "startAction", "startDetail", "phase", "screen");
        texts(task, "screenWaitingFor", "lastMessage", "asked", "askedFrom", "session", "run");
        texts(task, "buildReader", "buildProblem");
        counts(task, "helpers", "minutes", "inboxWaiting", "reports", "waiting");
        counts(task, "handInLimit", "takeOutLimit");
        flags(task, "running", "noAgent", "certified", "screenUnproven", "sessionContinued");
        flags(task, "projectServices", "certificateMeantToEnd");
        for (final String list :
                List.of(
                        "landed",
                        "files",
                        "builds",
                        "rights",
                        "toolGrants",
                        "readLanded",
                        "sources")) {
            task.putIfAbsent(list, List.of());
        }
        for (final String map : List.of("credentials", "grants", "parameters")) {
            task.putIfAbsent(map, Map.of());
        }
        return task;
    }

    private static void texts(Map<String, Object> document, String... members) {
        for (final String member : members) {
            document.putIfAbsent(member, "");
        }
    }

    private static void counts(Map<String, Object> document, String... members) {
        for (final String member : members) {
            document.putIfAbsent(member, 0);
        }
    }

    private static void flags(Map<String, Object> document, String... members) {
        for (final String member : members) {
            document.putIfAbsent(member, false);
        }
    }

    // A member that is no list, or holds no objects, stays as the test gave it.
    @SuppressWarnings("unchecked")
    private static Map<String, Object> each(
            Map<String, ?> document,
            String member,
            java.util.function.UnaryOperator<Map<String, Object>> completed) {
        final Map<String, Object> whole = new HashMap<>(document);
        if (document.get(member) instanceof List<?> list) {
            final List<Object> entries = new ArrayList<>();
            for (final Object entry : list) {
                entries.add(
                        entry instanceof Map<?, ?> map
                                ? completed.apply((Map<String, Object>) map)
                                : entry);
            }
            whole.put(member, entries);
        }
        return whole;
    }
}

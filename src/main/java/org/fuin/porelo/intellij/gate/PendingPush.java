package org.fuin.porelo.intellij.gate;

import org.jspecify.annotations.Nullable;

/**
 * A push waiting at a repository's gate for a decision.
 *
 * @param name The name review, approve and reject take: the task's, or {@code <task>-rescued} for
 *     the work a removed task left.
 * @param commit The full commit id it holds; approving passes back exactly this, so what goes is
 *     what was read.
 * @param subject The first line of its commit message.
 * @param waiting How long it has waited, in words.
 * @param at When it arrived, ISO-8601.
 * @param fetch The {@code git fetch} that brings it into a clone, over the person's ssh, naming the
 *     ref it waits under.
 * @param target Where it goes once approved; {@code null} where the daemon names none.
 * @param protection Which protection its task lacked when it arrived.
 */
public record PendingPush(
        String name,
        String commit,
        String subject,
        String waiting,
        String at,
        String fetch,
        @Nullable WorkTarget target,
        Protection protection) {}

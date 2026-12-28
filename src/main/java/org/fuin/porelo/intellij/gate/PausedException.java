package org.fuin.porelo.intellij.gate;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

/** A machine was not asked, since it gave no answer several times in a row and is paused. */
public final class PausedException extends GateException {

    private static final long serialVersionUID = 1L;

    private final String clause;

    /**
     * Creates it.
     *
     * @param machine The machine's name.
     * @param until When it is asked again.
     * @param why What came instead of its last answer.
     */
    public PausedException(String machine, Instant until, String why) {
        super(machine + " was not asked: it " + clause(until, why));
        this.clause = clause(until, why);
    }

    /**
     * Returns what is said of the machine, following its name.
     *
     * @return Until when it is paused, and why.
     */
    public String clause() {
        return clause;
    }

    /**
     * Returns a time as the person reads it on a clock.
     *
     * @param until The time.
     * @return Its hour and minute here, the next one once a minute has begun, so that what is said
     *     to last until then never ends later.
     */
    public static String clock(Instant until) {
        final Instant minute = until.truncatedTo(ChronoUnit.MINUTES);
        return DateTimeFormatter.ofPattern("HH:mm")
                .withZone(ZoneId.systemDefault())
                .format(minute.equals(until) ? until : minute.plus(1, ChronoUnit.MINUTES));
    }

    private static String clause(Instant until, String why) {
        return "is paused until " + clock(until) + ", as it did not answer: " + why;
    }
}

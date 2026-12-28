package org.fuin.porelo.intellij.ide;

import com.intellij.openapi.diagnostic.Logger;
import org.fuin.porelo.intellij.gate.Causes;
import org.fuin.porelo.intellij.gate.FailureLog;
import org.fuin.porelo.intellij.gate.PausedException;

/** Writes what a person is told of a failed call outside the plugin into idea.log as well. */
final class Failures {

    /** Logs under the watch's category, as everything the plugin asks of a machine does. */
    static final FailureLog LOG = (what, failure) -> logged(PoreloWatch.LOG, what, failure);

    private Failures() {}

    /**
     * Writes one line at WARN, without a stack trace, since the watch meets the same silent machine
     * every minute.
     *
     * @param log Where to.
     * @param what What was tried.
     * @param failure Why it failed.
     * @return The words for the person: the failure's own and its causes'.
     */
    static String logged(Logger log, String what, RuntimeException failure) {
        final String words = Causes.words(failure);
        if (failure instanceof PausedException) {
            // Nothing was tried, and the pause has its own line.
            return words;
        }
        log.warn(what + " failed: " + line(words));
        return words;
    }

    /**
     * Puts words on one line, so a line of the log is one failure.
     *
     * @param words The words.
     * @return They, each line break made {@code |}.
     */
    static String line(String words) {
        return words.strip().replaceAll("\\s*\\R\\s*", " | ");
    }
}

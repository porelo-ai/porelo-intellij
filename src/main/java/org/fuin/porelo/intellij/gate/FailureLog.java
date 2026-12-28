package org.fuin.porelo.intellij.gate;

/** Takes note of a call to something outside the plugin that failed, and puts it into words. */
@FunctionalInterface
public interface FailureLog {

    /** Notes nothing and only gives the words. */
    FailureLog NONE = (what, failure) -> Causes.words(failure);

    /**
     * Notes a failure.
     *
     * @param what What was tried, such as {@code "Reading what waits on lab"}.
     * @param failure Why it failed.
     * @return The words for the person: the failure's own and its causes'.
     */
    String failed(String what, RuntimeException failure);
}

package org.fuin.porelo.intellij.gate;

import static org.fuin.porelo.intellij.gate.GateRefusals.causeOf;
import static org.fuin.porelo.intellij.gate.GateRefusals.refusal;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.fuin.porelo.contracts.daemon.gate.GateClient;
import org.fuin.porelo.contracts.daemon.machine.MachineClient;
import org.fuin.porelo.contracts.daemon.projects.ProjectsClient;
import org.fuin.porelo.contracts.daemon.taskcontrol.TaskControlClient;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.ContractOperation;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/** Holds the daemon connection and bounds calls with the connection's service time limits. */
final class GateTransport {

    /** The HTTP status of every answer that is no error. */
    private static final int SUCCESS = 200;

    /** How long a read waits for the daemon's answer, and a connection for the daemon. */
    private static final Duration ANSWER = Duration.ofSeconds(30);

    /**
     * How long an approval or rejection waits: the daemon bounds its own push to the forge, which
     * may rightly take longer than any read.
     */
    private static final Duration FORWARD = Duration.ofMinutes(10);

    private final HttpClient http;

    private volatile Duration answer;

    private volatile Duration forward;

    GateTransport(Path socket, LimitFactors factors) {
        this(socket, factors.services(ANSWER), factors.services(FORWARD));
    }

    GateTransport(Path socket, Duration answer) {
        this(socket, answer, FORWARD);
    }

    GateTransport(Path socket, Duration answer, Duration forward) {
        this.answer = answer;
        this.forward = forward;
        try {
            // The socket's owner is not checked, as Windows names no peer.
            this.http = HttpClient.of(new HttpClient.Settings(socket, answer, null)).connect();
        } catch (CallFailedException ex) {
            throw new GateException("Nothing answers at " + socket + ": " + causeOf(ex), ex);
        }
    }

    /**
     * One call of a generated client.
     *
     * @param <A> Its answer.
     */
    @FunctionalInterface
    interface Call<A> {

        /**
         * Makes it.
         *
         * @param limits How long and how much.
         * @return The answer.
         * @throws CallFailedException If no whole answer came.
         */
        A within(Limits limits) throws CallFailedException;
    }

    /**
     * One call of a generated client that is answered as a stream.
     *
     * @param <A> Its last answer.
     */
    @FunctionalInterface
    interface Stream<A> {

        /**
         * Makes it, and returns when the stream ended.
         *
         * @param limits How long and how much.
         * @return The answer that ended it, or {@code null} if the reader ended it.
         * @throws CallFailedException If the stream was broken off.
         */
        @Nullable A within(Limits limits) throws CallFailedException;
    }

    /** The daemon answered success, and the rest of its answer was broken off or not readable. */
    static final class UnreadableAnswerException extends GateException {

        private static final long serialVersionUID = 1L;

        UnreadableAnswerException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    GateClient gate() {
        return new GateClient(http);
    }

    ProjectsClient projects() {
        return new ProjectsClient(http);
    }

    MachineClient machine() {
        return new MachineClient(http);
    }

    TaskControlClient tasks() {
        return new TaskControlClient(http);
    }

    void applyLimits(LimitFactors factors) {
        answer = factors.services(ANSWER);
        forward = factors.services(FORWARD);
    }

    /**
     * Makes a call that forwards or drops a push.
     *
     * @param <A> The answer.
     * @param operation The call, as a refusal names it.
     * @param call The call.
     * @return The answer.
     */
    <A> A forward(ContractOperation operation, Call<A> call) {
        return call(operation, call, forward);
    }

    /**
     * Follows a stream that may rightly be quiet for hours, so nothing but the size of one answer
     * bounds it.
     *
     * @param operation The call, as a refusal names it.
     * @param <A> The last answer.
     * @param stream The stream, read to its end.
     * @return The answer that ended the stream, or {@code null} if the reader ended it.
     */
    <A> @Nullable A watch(ContractOperation operation, Stream<A> stream) {
        try {
            return stream.within(Limits.none());
        } catch (CallFailedException ex) {
            throw failed(operation, ex);
        } catch (ContractException ex) {
            throw refusal(operation, ex);
        }
    }

    void close() {
        http.close();
    }

    /**
     * Makes a call that only reads or stores here. An interrupt ends it, and the connection with
     * it.
     *
     * @param <A> The answer.
     * @param operation The call, as a refusal names it.
     * @param call The call.
     * @return The answer.
     */
    <A> A read(ContractOperation operation, Call<A> call) {
        final Duration answer = this.answer;
        final CompletableFuture<A> answered = new CompletableFuture<>();
        Thread.ofVirtual()
                .start(
                        () -> {
                            try {
                                answered.complete(call(operation, call, answer));
                            } catch (RuntimeException | Error ex) {
                                answered.completeExceptionally(ex);
                            }
                        });
        try {
            return answered.get(answer.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            // Closing the connection ends the read that waits on it.
            http.close();
            throw new GateException(unanswered(operation, answer), ex);
        } catch (InterruptedException ex) {
            http.close();
            Thread.currentThread().interrupt();
            throw new GateException(operation.call() + " was interrupted", ex);
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof RuntimeException failed) {
                throw failed;
            }
            throw new GateException(operation.call() + " failed: " + ex.getCause(), ex);
        }
    }

    private static <A> A call(ContractOperation operation, Call<A> call, Duration deadline) {
        try {
            return call.within(Limits.within(deadline));
        } catch (CallFailedException ex) {
            throw ex.why() == CallFailedException.Why.WHOLE_DEADLINE
                    ? failed(unanswered(operation, deadline), ex)
                    : failed(operation, ex);
        } catch (ContractException ex) {
            throw refusal(operation, ex);
        }
    }

    private static GateException failed(ContractOperation operation, CallFailedException ex) {
        return failed(operation.call() + " failed: " + causeOf(ex), ex);
    }

    private static GateException failed(String message, CallFailedException ex) {
        // Once an answer of success began, the daemon had done what it was asked.
        return Integer.valueOf(SUCCESS).equals(ex.status())
                ? new UnreadableAnswerException(message, ex)
                : new GateException(message, ex);
    }

    // The client's deadline and the gate's own are the same; whichever ends the call, it reads
    // the same.
    private static String unanswered(ContractOperation operation, Duration deadline) {
        return operation.call() + " did not answer within " + deadline.toSeconds() + " s";
    }
}

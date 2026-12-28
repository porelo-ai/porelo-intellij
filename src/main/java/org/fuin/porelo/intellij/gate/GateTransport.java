package org.fuin.porelo.intellij.gate;

import static org.fuin.porelo.intellij.gate.GateRefusals.refusal;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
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
        this(socket, factors.services(ANSWER), forwarding(factors));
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
            final String nothing = "Nothing answers at " + socket;
            final String why = Causes.words(ex);
            // The client says it itself where no connection came about.
            final String words = why.startsWith(nothing) ? why : nothing + ": " + why;
            throw lost(ex)
                    ? new UnansweredException(words, false, false, ex)
                    : new GateException(words, ex);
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
         * @param answered Run with every answer.
         * @return The answer that ended it, or {@code null} if the reader ended it.
         * @throws CallFailedException If the stream was broken off.
         */
        @Nullable A within(Limits limits, Runnable answered) throws CallFailedException;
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
        forward = forwarding(factors);
    }

    // The daemon bounds each git run of an approval by its own machines factor.
    static Duration forwarding(LimitFactors factors) {
        final Duration services = factors.services(FORWARD);
        final Duration machines = factors.machines(FORWARD);
        return services.compareTo(machines) >= 0 ? services : machines;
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
        final Duration deadline = forward;
        try {
            return call.within(Limits.within(deadline));
        } catch (CallFailedException ex) {
            final GateException failed = failed(operation, ex, deadline);
            // Once an answer of success began, the daemon had done what it was asked.
            throw Integer.valueOf(SUCCESS).equals(ex.status())
                    ? new UnreadableAnswerException(String.valueOf(failed.getMessage()), ex)
                    : failed;
        } catch (ContractException ex) {
            throw refusal(operation, ex);
        }
    }

    /**
     * Follows a stream that may rightly be quiet for hours, so once its first answer came, which is
     * waited for as long as a read's, nothing but the size of one answer bounds it.
     *
     * @param operation The call, as a refusal names it.
     * @param <A> The last answer.
     * @param stream The stream, read to its end.
     * @return The answer that ended the stream, or {@code null} if the reader ended it.
     */
    <A> @Nullable A watch(ContractOperation operation, Stream<A> stream) {
        final Duration deadline = this.answer;
        final CountDownLatch first = new CountDownLatch(1);
        final AtomicBoolean silent = new AtomicBoolean();
        final Thread opening =
                Thread.ofVirtual()
                        .start(
                                () -> {
                                    if (!answeredWithin(first, deadline)) {
                                        silent.set(true);
                                        http.close();
                                    }
                                });
        try {
            return stream.within(Limits.none(), first::countDown);
        } catch (CallFailedException ex) {
            if (silent.get()) {
                throw new UnansweredException(unanswered(operation, deadline), true, true, ex);
            }
            throw failed(operation, ex, deadline);
        } catch (ContractException ex) {
            throw refusal(operation, ex);
        } finally {
            opening.interrupt();
        }
    }

    private static boolean answeredWithin(CountDownLatch first, Duration deadline) {
        try {
            return first.await(deadline.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            // The stream ended first.
            return true;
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
            throw new UnansweredException(unanswered(operation, answer), true, true, ex);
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
            throw failed(operation, ex, deadline);
        } catch (ContractException ex) {
            throw refusal(operation, ex);
        }
    }

    private static GateException failed(
            ContractOperation operation, CallFailedException ex, Duration deadline) {
        final String message =
                ex.why() == CallFailedException.Why.WHOLE_DEADLINE
                        ? unanswered(operation, deadline)
                        : operation.call() + " failed: " + Causes.words(ex);
        if (lost(ex)) {
            return new UnansweredException(message, silent(ex), ex.written(), ex);
        }
        return new GateException(message, ex);
    }

    // Anything else is an answer the plugin cannot take, or this side that ended the call.
    private static boolean lost(CallFailedException ex) {
        return switch (ex.why()) {
            case NOT_CONNECTED, BROKEN_OFF, ANSWER_DEADLINE, WHOLE_DEADLINE -> true;
            case WRONG_OWNER, TOO_MANY_ANSWERS, TOO_LARGE, UNREADABLE, CLOSED -> false;
        };
    }

    private static boolean silent(CallFailedException ex) {
        return ex.why() == CallFailedException.Why.ANSWER_DEADLINE
                || ex.why() == CallFailedException.Why.WHOLE_DEADLINE;
    }

    // The client's deadline and the gate's own are the same; whichever ends the call, it reads
    // the same.
    private static String unanswered(ContractOperation operation, Duration deadline) {
        return operation.call() + " did not answer within " + deadline.toSeconds() + " s";
    }
}

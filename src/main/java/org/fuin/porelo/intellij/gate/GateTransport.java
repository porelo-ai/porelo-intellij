package org.fuin.porelo.intellij.gate;

import static org.fuin.porelo.intellij.gate.Gate.INTERFACE;
import static org.fuin.porelo.intellij.gate.GateRefusals.causeOf;
import static org.fuin.porelo.intellij.gate.GateRefusals.refusal;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkTimeoutException;

/** Holds the daemon connection and bounds calls with the connection's service time limits. */
final class GateTransport {

    /** How long a read waits for the daemon's answer. */
    private static final Duration ANSWER = Duration.ofSeconds(30);

    /**
     * How long an approval or rejection waits: the daemon bounds its own push to the forge, which
     * may rightly take longer than any read.
     */
    private static final Duration FORWARD = Duration.ofMinutes(10);

    private final VarlinkClient client;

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
            this.client = new VarlinkClient(socket);
        } catch (VarlinkException ex) {
            throw new GateException("Nothing answers at " + socket + ": " + causeOf(ex), ex);
        }
    }

    void applyLimits(LimitFactors factors) {
        answer = factors.services(ANSWER);
        forward = factors.services(FORWARD);
    }

    Map<String, Object> forward(String method, Map<String, Object> parameters) {
        return call(method, parameters, forward);
    }

    void watch(String method, java.util.function.Consumer<Map<String, Object>> each) {
        try {
            client.callMore(
                    INTERFACE + "." + method,
                    Map.of(),
                    reply -> {
                        each.accept(reply);
                        return true;
                    });
        } catch (VarlinkException ex) {
            throw refusal(method, ex);
        }
    }

    void close() {
        try {
            client.close();
        } catch (IOException ex) {
            throw new GateException(
                    "Cannot close the connection to the daemon: " + ex.getMessage(), ex);
        }
    }

    // A read is bounded: a daemon that takes the call and never answers would otherwise hold every
    // machine read after it.
    Map<String, Object> read(String method, Map<String, Object> parameters) {
        final Duration answer = this.answer;
        final CompletableFuture<Map<String, Object>> answered = new CompletableFuture<>();
        Thread.ofVirtual()
                .start(
                        () -> {
                            try {
                                answered.complete(call(method, parameters, answer));
                            } catch (RuntimeException ex) {
                                answered.completeExceptionally(ex);
                            }
                        });
        try {
            return answered.get(answer.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            // Closing the connection ends the read that waits on it.
            closeQuietly();
            throw unanswered(method, answer, ex);
        } catch (InterruptedException ex) {
            closeQuietly();
            Thread.currentThread().interrupt();
            throw new GateException(method + " was interrupted", ex);
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof RuntimeException failed) {
                throw failed;
            }
            throw new GateException(method + " failed: " + ex.getCause(), ex);
        }
    }

    private void closeQuietly() {
        try {
            client.close();
        } catch (IOException ex) {
            // The connection is given up either way.
        }
    }

    // The client bounds every call by its own default unless given one, so each names its own.
    private Map<String, Object> call(
            String method, Map<String, Object> parameters, Duration deadline) {
        try {
            return client.call(INTERFACE + "." + method, parameters, deadline);
        } catch (VarlinkTimeoutException ex) {
            throw unanswered(method, deadline, ex);
        } catch (VarlinkException ex) {
            throw refusal(method, ex);
        }
    }

    // The client's deadline and the gate's own are the same; whichever ends the call, it reads
    // the same.
    private static GateException unanswered(String method, Duration deadline, Exception ex) {
        return new GateException(
                method + " did not answer within " + deadline.toSeconds() + " s", ex);
    }
}

package org.fuin.porelo.intellij.machine;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.contracts.daemon.taskcontrol.InfoRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.TaskControlClient;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.Limits;
import org.jspecify.annotations.Nullable;

/**
 * Asks once whether a daemon answers through a relay's command, before the relay is opened.
 *
 * <p>The call goes over a socket of the probe's own, which nobody else is told of and which is gone
 * afterwards, so the relay's socket never stands without a daemon behind it. Unlike a relayed
 * connection, the probe keeps what the command says on standard error and how it ended, for the
 * refusal to repeat.
 */
final class RelayProbe {

    /** The end of what a command said is kept, where it says why it failed; never all of it. */
    private static final int MOST_SAID = 8192;

    /** How much of a wrong answer a refusal shows. */
    private static final int MOST_SHOWN = 300;

    /**
     * What came of it.
     *
     * @param answered Whether the daemon answered.
     * @param wrong What was wrong with its answer, {@code null} for nothing.
     * @param exit The command's exit code, {@code -1} if it would not end.
     * @param said What it said on standard error.
     */
    record Outcome(boolean answered, @Nullable String wrong, int exit, String said) {}

    private RelayProbe() {}

    /**
     * Runs the command and asks the daemon behind it for its Info.
     *
     * @param command The command.
     * @param directory Where the probe's socket goes.
     * @param ready How long the command may take to answer, and then to end.
     * @return What came of it; the command has ended and the socket is gone.
     * @throws MachinesException If the command cannot be started.
     * @throws IOException If the probe's socket cannot be opened.
     */
    static Outcome ask(List<String> command, Path directory, Duration ready) throws IOException {
        final Path socket =
                directory.resolve("probe-" + UUID.randomUUID().toString().substring(0, 8));
        try (ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(UnixDomainSocketAddress.of(socket));
            Relay.ownerOnly(socket);
            final Process process;
            try {
                process = new ProcessBuilder(command).start();
            } catch (IOException ex) {
                throw new MachinesException(
                        "Cannot start " + command.getFirst() + ": " + ex.getMessage(), ex);
            }
            try {
                return ask(process, server, socket, ready);
            } finally {
                process.destroyForcibly();
            }
        } finally {
            Files.deleteIfExists(socket);
        }
    }

    private static Outcome ask(
            Process process, ServerSocketChannel server, Path socket, Duration ready) {
        final ByteArrayOutputStream err = new ByteArrayOutputStream();
        final Thread errors =
                Thread.ofVirtual().start(() -> keepEnd(process.getErrorStream(), err));
        Thread.ofVirtual().start(() -> joinOne(server, process));
        final Answer answer = answer(socket, ready);
        int exit = -1;
        try {
            // Its input ended with the call, so it ends by itself; what it says until then counts.
            if (!process.waitFor(ready.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroy();
                if (!process.waitFor(ready.toMillis(), TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly();
                }
            }
            errors.join(ready);
            exit = process.isAlive() ? -1 : process.exitValue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        final String said;
        synchronized (err) {
            said = err.toString(StandardCharsets.UTF_8).strip();
        }
        return new Outcome(
                answer.answered(), answer.wrong(), exit, said.isEmpty() ? "it said nothing" : said);
    }

    /** Whether the daemon answered, and what was wrong with its answer. */
    private record Answer(boolean answered, @Nullable String wrong) {}

    private static Answer answer(Path socket, Duration ready) {
        try (HttpClient http =
                HttpClient.of(new HttpClient.Settings(socket, ready, null)).connect()) {
            new TaskControlClient(http).info(new InfoRequest(), Limits.within(ready));
            return new Answer(true, null);
        } catch (ContractException ex) {
            return new Answer(true, start(ex.error()));
        } catch (CallFailedException ex) {
            // Without a status nothing answered, and what the command said tells why.
            return ex.status() == null
                    ? new Answer(false, null)
                    : new Answer(true, start(String.valueOf(ex.getMessage())));
        }
    }

    private static String start(String text) {
        return text.length() <= MOST_SHOWN ? text : text.substring(0, MOST_SHOWN) + "...";
    }

    // The one connection of the probe, joined to the command until either side ends.
    private static void joinOne(ServerSocketChannel server, Process process) {
        try (SocketChannel client = server.accept()) {
            Thread.ofVirtual()
                    .start(
                            () ->
                                    Relay.pump(
                                            Channels.newInputStream(client),
                                            process.getOutputStream()));
            Relay.pump(process.getInputStream(), Channels.newOutputStream(client));
        } catch (IOException ex) {
            // The probe ended before it connected; the command is ended with it.
        }
    }

    private static void keepEnd(InputStream from, ByteArrayOutputStream to) {
        try (from) {
            final byte[] buffer = new byte[1024];
            int read;
            while ((read = from.read(buffer)) >= 0) {
                synchronized (to) {
                    to.write(buffer, 0, read);
                    if (to.size() > MOST_SAID) {
                        final byte[] all = to.toByteArray();
                        to.reset();
                        to.write(all, all.length - MOST_SAID, MOST_SAID);
                    }
                }
            }
        } catch (IOException ex) {
            // Ended; what was read stands.
        }
    }
}

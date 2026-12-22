package org.fuin.porelo.intellij.machine;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Stands in for {@code porelo daemon connect --socket <path>} and the daemon behind it, at the far
 * end of a real ssh: it answers the HTTP calls it reads on standard input on standard output, one
 * after the other on the one connection, as the daemon does. It needs nothing but the JDK, so it
 * runs as a source file where the plugin's classes are not. With {@code PORELO_FAKE_TEXT=1} it
 * writes every line feed as a carriage return and a line feed, as a hop that treats the stream as
 * text would, so a test can be seen to fail on it.
 */
public final class FakePorelo {

    /** The one project the stand-in daemon has. */
    public static final String PROJECT = "stand-in";

    private static final String INFO =
            "{\"vendor\":\"stand-in\",\"product\":\"porelo\",\"version\":\"0\",\"url\":\"\","
                    + "\"contracts\":[]}";

    private static final String PROJECTS =
            "{\"projects\":[{\"name\":\""
                    + PROJECT
                    + "\",\"securityClass\":\"guarded\","
                    + "\"file\":\"/home/a/.local/state/porelo/stand-in/project.yml\",\"mirror\":\"\","
                    + "\"pending\":0,\"tasks\":0,\"running\":0,\"prepared\":true,"
                    + "\"preparedState\":\"READY\",\"repositories\":[],\"carried\":false,"
                    + "\"hostedHere\":false,\"lastUsed\":\"\",\"behind\":0,\"behindMeasured\":\"\","
                    + "\"behindReason\":\"\",\"behindDetail\":\"\",\"credentials\":{}}]}";

    private FakePorelo() {}

    /**
     * Runs it.
     *
     * @param args {@code daemon connect --socket <path>}.
     * @throws IOException If standard output cannot be written.
     */
    public static void main(String[] args) throws IOException {
        if (args.length != 4
                || !List.of(args).subList(0, 3).equals(List.of("daemon", "connect", "--socket"))) {
            System.err.println("porelo: not what the stand-in answers: " + List.of(args));
            System.exit(64);
        }
        final boolean text = "1".equals(System.getenv("PORELO_FAKE_TEXT"));
        final InputStream in = System.in;
        final OutputStream out = System.out;
        String target;
        while ((target = next(in)) != null) {
            final String answer =
                    switch (target) {
                        case "/TaskControl/Info" -> answer("200 OK", INFO);
                        case "/TaskControl/Projects" -> answer("200 OK", PROJECTS);
                        default ->
                                answer(
                                        "404 Not Found",
                                        "{\"error\":\"MethodNotFound\",\"parameters\":{}}");
                    };
            out.write(
                    (text ? answer.replace("\n", "\r\n") : answer)
                            .getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }

    private static String answer(String status, String body) {
        return "HTTP/1.1 "
                + status
                + "\r\nContent-Type: application/json\r\nContent-Length: "
                + body.getBytes(StandardCharsets.UTF_8).length
                + "\r\n\r\n"
                + body;
    }

    // The target of one call, its head and body read; null once the input ends.
    private static String next(InputStream in) throws IOException {
        final String request = line(in);
        if (request == null) {
            return null;
        }
        int length = 0;
        String header;
        while ((header = line(in)) != null && !header.isEmpty()) {
            final String[] parts = header.split(":", 2);
            if (parts[0].equalsIgnoreCase("Content-Length")) {
                length = Integer.parseInt(parts[1].strip());
            }
        }
        in.readNBytes(length);
        return request.split(" ")[1];
    }

    // One line of a head, its CR LF taken off; null once the input ends.
    private static String line(InputStream in) throws IOException {
        final ByteArrayOutputStream line = new ByteArrayOutputStream();
        int read;
        while ((read = in.read()) >= 0 && read != '\n') {
            line.write(read);
        }
        return read < 0 && line.size() == 0
                ? null
                : line.toString(StandardCharsets.UTF_8).stripTrailing();
    }
}

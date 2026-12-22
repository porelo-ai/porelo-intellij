package org.fuin.porelo.intellij.machine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.fuin.porelo.connections.ConnectionList;
import org.fuin.porelo.contracts.base.Json;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * The plugin reads every list porelo-connections' cases name: each good one with every entry either
 * reached or said to be unreachable, each bad one refused with the words the case names.
 */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason = "porelo-connections places a Linux list only under an absolute Linux path")
class ConnectionListContractTest {

    @TempDir Path dir;

    @Test
    @DisplayName("Every entry of porelo-connections' good lists is reached or said unreachable")
    void readsEveryGoodList() throws IOException {
        final List<Map<?, ?>> good = cases("good");

        assertThat(good).as("porelo-connections' good cases").hasSizeGreaterThan(1);
        for (final Map<?, ?> each : good) {
            final Machines.Listed listed = read(each);
            final List<String> seen = new ArrayList<>();
            listed.machines().forEach(machine -> seen.add(machine.name()));
            listed.unreachable().forEach(entry -> seen.add(entry.name()));
            final List<Map<?, ?>> reads =
                    ((List<?>) Objects.requireNonNull(each.get("reads")))
                            .stream().<Map<?, ?>>map(entry -> (Map<?, ?>) entry).toList();

            assertThat(seen)
                    .as("the machines of '%s'", each.get("name"))
                    .containsAll(reads.stream().map(entry -> (String) entry.get("name")).toList());
            // Off Windows, a WSL distribution and a kind the plugin does not know are never
            // reached.
            assertThat(listed.unreachable())
                    .extracting(Machines.Unreachable::name)
                    .as("the entries of '%s' not reached", each.get("name"))
                    .containsAll(
                            reads.stream()
                                    .filter(
                                            entry ->
                                                    !"socket".equals(entry.get("kind"))
                                                            && !"host".equals(entry.get("kind")))
                                    .map(entry -> (String) entry.get("name"))
                                    .toList());
            assertThat(listed.machines())
                    .extracting(Machine::name)
                    .as("the socket entries of '%s', reached", each.get("name"))
                    .containsAll(
                            reads.stream()
                                    .filter(entry -> "socket".equals(entry.get("kind")))
                                    .map(entry -> (String) entry.get("name"))
                                    .toList());
            assertThat(seen)
                    .as("the machines of '%s', each once", each.get("name"))
                    .doesNotHaveDuplicates();
        }
    }

    @Test
    @DisplayName("Every bad list of porelo-connections is refused with the words it names")
    void refusesEveryBadList() throws IOException {
        final List<Map<?, ?>> bad = cases("bad");

        assertThat(bad).as("porelo-connections' bad cases").hasSizeGreaterThan(1);
        for (final Map<?, ?> each : bad) {
            assertThatThrownBy(() -> read(each))
                    .as("'%s'", each.get("name"))
                    .isInstanceOf(MachinesException.class)
                    .hasMessageContaining((String) each.get("words"));
        }
    }

    private Machines.Listed read(Map<?, ?> each) throws IOException {
        final Path folder = Files.createTempDirectory(dir, "case");
        final Path file = folder.resolve("config/porelo-connections/connections.json");
        Files.createDirectories(file.getParent());
        // A case holds its file as raw text where the JSON's own form is what it tests.
        final Object text = each.get("text");
        Files.writeString(
                file,
                text instanceof String raw
                        ? raw
                        : Json.write(Objects.requireNonNull(each.get("list"))),
                StandardCharsets.UTF_8);
        return new Machines(
                        Map.of(
                                "XDG_CONFIG_HOME",
                                folder.resolve("config").toString(),
                                "XDG_RUNTIME_DIR",
                                folder.resolve("run").toString()),
                        folder.resolve("home"),
                        false)
                .read();
    }

    private static List<Map<?, ?>> cases(String which) throws IOException {
        try (InputStream in = ConnectionList.class.getResourceAsStream(ConnectionList.CASES)) {
            assertThat(in).as("porelo-connections' %s", ConnectionList.CASES).isNotNull();
            final Map<?, ?> all =
                    (Map<?, ?>) Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            final List<?> list = (List<?>) Objects.requireNonNull(all.get(which));
            return Stream.of(list.toArray()).<Map<?, ?>>map(entry -> (Map<?, ?>) entry).toList();
        }
    }
}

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
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.machines.MachineList;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The plugin reads every machine list porelo-wire's cases name: each good one with every entry
 * either reached or said to be unreachable, each bad one refused with the words the case names.
 */
class MachineListContractTest {

    @TempDir Path dir;

    @Test
    @DisplayName("Every entry of porelo-wire's good machine lists is reached or said unreachable")
    void readsEveryGoodList() throws IOException {
        final List<Map<?, ?>> good = cases("good");

        assertThat(good).as("porelo-wire's good cases").isNotEmpty();
        for (final Map<?, ?> each : good) {
            final Machines.Listed listed = read(each);
            final List<String> seen = new ArrayList<>();
            listed.machines().forEach(machine -> seen.add(machine.name()));
            listed.unreachable().forEach(entry -> seen.add(entry.name()));
            final List<?> expected = (List<?>) Objects.requireNonNull(each.get("machines"));

            assertThat(seen)
                    .as("the machines of '%s'", each.get("about"))
                    .containsAll(
                            expected.stream()
                                    .map(entry -> (Map<?, ?>) entry)
                                    .filter(
                                            entry ->
                                                    entry.get("socket") != null
                                                            || entry.get("kind") != null)
                                    .map(entry -> (String) entry.get("name"))
                                    .toList());
            // Off Windows, a WSL distribution and a kind the plugin does not know are never
            // reached.
            assertThat(listed.unreachable())
                    .extracting(Machines.Unreachable::name)
                    .as("the entries of '%s' not reached", each.get("about"))
                    .containsAll(
                            expected.stream()
                                    .map(entry -> (Map<?, ?>) entry)
                                    .filter(
                                            entry ->
                                                    entry.get("kind") != null
                                                            && !"host".equals(entry.get("kind")))
                                    .map(entry -> (String) entry.get("name"))
                                    .toList());
            assertThat(seen)
                    .as("the machines of '%s', each once", each.get("about"))
                    .doesNotHaveDuplicates();
        }
    }

    @Test
    @DisplayName("Every bad machine list of porelo-wire is refused with the words it names")
    void refusesEveryBadList() throws IOException {
        final List<Map<?, ?>> bad = cases("bad");

        assertThat(bad).as("porelo-wire's bad cases").isNotEmpty();
        for (final Map<?, ?> each : bad) {
            assertThatThrownBy(() -> read(each))
                    .as("'%s'", each.get("about"))
                    .isInstanceOf(MachinesException.class)
                    .hasMessageContaining((String) each.get("words"));
        }
    }

    private Machines.Listed read(Map<?, ?> each) throws IOException {
        final Path folder = Files.createTempDirectory(dir, "case");
        final Path file = folder.resolve("config/porelo/frontend.json");
        Files.createDirectories(file.getParent());
        // A case holds its file as raw text where the JSON's own form is what it tests.
        final Object text = each.get("text");
        Files.writeString(
                file,
                text instanceof String raw
                        ? raw
                        : Json.write(Objects.requireNonNull(each.get("document"))),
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
        try (InputStream in = MachineList.class.getResourceAsStream(MachineList.CASES)) {
            assertThat(in).as("porelo-wire's %s", MachineList.CASES).isNotNull();
            final Map<?, ?> all =
                    (Map<?, ?>) Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            final List<?> list = (List<?>) Objects.requireNonNull(all.get(which));
            return Stream.of(list.toArray()).<Map<?, ?>>map(entry -> (Map<?, ?>) entry).toList();
        }
    }
}

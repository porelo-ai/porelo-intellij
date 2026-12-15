package org.fuin.porelo.intellij.machine;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * The plugin takes the person's machines from porelo-connections' list alone: a list another
 * program keeps for itself is never read, so no machine reaches the plugin from a file whose shape
 * nobody holds it to.
 */
class MachineListSourceTest {

    @TempDir Path dir;

    @Test
    @DisplayName("A machine kept only in the window's old frontend.json is not listed")
    void theWindowsOldFileIsNotRead() throws IOException {
        final Path old = dir.resolve("config/porelo/frontend.json");
        Files.createDirectories(old.getParent());
        Files.writeString(
                old,
                """
                {"machinesVersion": 1,
                 "machines": [{"name": "old", "socket": "/run/user/1000/old.sock"}]}
                """,
                StandardCharsets.UTF_8);

        final Machines machines =
                new Machines(
                        Map.of(
                                "XDG_CONFIG_HOME",
                                dir.resolve("config").toString(),
                                "XDG_RUNTIME_DIR",
                                dir.resolve("run").toString()),
                        dir.resolve("home"));

        assertThat(machines.all())
                .extracting(Machine::name)
                .as("the machines listed beside an old frontend.json")
                .containsExactly(Machines.THIS_COMPUTER);
    }

    @Test
    @EnabledOnOs(
            value = OS.WINDOWS,
            disabledReason = "porelo-connections names the Windows place as Windows writes it")
    @DisplayName("On Windows a machine kept only in the window's old frontend.json is not listed")
    void onWindowsTheWindowsOldFileIsNotRead() throws IOException {
        final Path old = dir.resolve("roaming/porelo/frontend.json");
        Files.createDirectories(old.getParent());
        Files.writeString(
                old,
                """
                {"machinesVersion": 1,
                 "machines": [{"name": "old", "kind": "wsl", "distribution": "Ubuntu"}]}
                """,
                StandardCharsets.UTF_8);

        final Machines machines =
                new Machines(
                        Map.of("APPDATA", dir.resolve("roaming").toString()),
                        dir.resolve("home"),
                        true);

        assertThat(machines.read().machines())
                .as("the machines listed beside an old frontend.json on Windows")
                .isEmpty();
        assertThat(machines.read().unreachable())
                .as("the entries kept beside an old frontend.json on Windows")
                .isEmpty();
    }
}

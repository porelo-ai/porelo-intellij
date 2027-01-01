package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.intellij.gate.PendingPush;
import org.fuin.porelo.intellij.gate.Protection;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.machine.Machine;
import org.fuin.porelo.intellij.machine.Machines;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Reads what waits into the snapshot the watch shows. */
class SnapshotTest {

    @Test
    @DisplayName("A list of machines that cannot be read is said, and what was read last is kept")
    void aReadThatFailsIsSaid() {
        final Snapshot before =
                new Snapshot(
                        new Waiting(
                                List.of(),
                                List.of(
                                        new Waiting.Silent(
                                                "m", Waiting.Silent.State.NO_ANSWER, "why")),
                                Set.of("m")),
                        null,
                        null,
                        Set.of());

        final Snapshot after = before.unlisted("boom");

        assertThat(after.unreadable()).as("why nothing was read").contains("boom");
        assertThat(after.waiting()).as("what is shown meanwhile").isEqualTo(before.waiting());
    }

    @Test
    @DisplayName(
            "An open review is told what a read says of its push, and nothing before the first read or after a read that failed, never that it waits no more")
    void nothingIsSaidWithoutARead(@TempDir Path dir) {
        final Waiting.Entry shown =
                new Waiting.Entry(
                        new Machine("m", dir.resolve("m.sock")),
                        "p",
                        "r",
                        "/m",
                        new PendingPush(
                                "push",
                                "c",
                                "s",
                                "w",
                                "at",
                                "f",
                                null,
                                new Protection("standard", List.of(), false)),
                        0);
        final Snapshot read =
                Snapshot.NONE
                        .listed(new Machines.Listed(List.of(shown.machine()), List.of()))
                        .with("m", new Waiting(List.of(), List.of(), Set.of("m")));
        final Snapshot failed = read.unlisted("boom");

        assertThat(read.now(shown))
                .as("read, and it waits no more")
                .isEqualTo(new Waiting.Now.Gone());
        assertThat(
                        read.listed(
                                        new Machines.Listed(
                                                List.of(new Machine("m", dir.resolve("new.sock"))),
                                                List.of()))
                                .with("m", new Waiting(List.of(), List.of(), Set.of("m")))
                                .now(shown))
                .as("another machine listed under its name")
                .isEqualTo(new Waiting.Now.Unknown());
        assertThat(Snapshot.NONE.now(shown))
                .as("nothing read yet")
                .isEqualTo(new Waiting.Now.Unknown());
        assertThat(failed.now(shown))
                .as("the read after it failed")
                .isEqualTo(new Waiting.Now.Unknown());
    }
}

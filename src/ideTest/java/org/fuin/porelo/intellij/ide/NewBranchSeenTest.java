package org.fuin.porelo.intellij.ide;

import static org.assertj.core.api.Assertions.assertThat;

import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Work approved into a checkout is a branch the daemon writes there behind the IDE's back: one the
 * IDE never reads leaves the person looking for work that has come.
 */
@TestApplication
class NewBranchSeenTest {

    @TempDir Path checkout;

    @Test
    @DisplayName("A branch written behind the IDE's back is seen once the git directory is read")
    void aNewBranchIsSeen() throws Exception {
        final Path git = checkout.resolve(".git");
        final Path heads = Files.createDirectories(git.resolve("refs/heads"));
        Files.writeString(heads.resolve("main"), "0\n");
        final VirtualFile directory =
                LocalFileSystem.getInstance().refreshAndFindFileByNioFile(git);
        assertThat(directory).as("the git directory").isNotNull();
        // The IDE's git view reads every file below refs once, so it hears of each new one.
        VfsUtilCore.processFilesRecursively(directory, file -> true);

        Files.createDirectories(heads.resolve("porelo"));
        Files.writeString(heads.resolve("porelo/app"), "1\n");
        IntoProjects.seen(git);

        assertThat(directory.findFileByRelativePath("refs/heads/porelo/app"))
                .as("the new branch's file, as the IDE knows it")
                .isNotNull();
    }
}

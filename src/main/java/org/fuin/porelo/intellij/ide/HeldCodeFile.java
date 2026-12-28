package org.fuin.porelo.intellij.ide;

import com.intellij.testFramework.LightVirtualFile;
import org.jspecify.annotations.Nullable;

/**
 * The one editor tab of a window that shows the code of the held item chosen in its list; what it
 * shows changes with the choice, and it holds no file of the person's.
 */
final class HeldCodeFile extends LightVirtualFile {

    private transient @Nullable HeldCode code;

    HeldCodeFile() {
        super("Held Comment");
        setWritable(false);
    }

    /** Says whose code it shows, once, before it is opened. */
    void shows(HeldCode shown) {
        code = shown;
    }

    HeldCode code() {
        return java.util.Objects.requireNonNull(code, "the code a held tab shows");
    }
}

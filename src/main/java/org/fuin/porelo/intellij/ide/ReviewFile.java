package org.fuin.porelo.intellij.ide;

import com.intellij.testFramework.LightVirtualFile;
import java.util.List;
import org.fuin.porelo.intellij.gate.Waiting;
import org.fuin.porelo.intellij.usecase.ReadReview;

/** The editor tab of one waiting push; it holds what was read, never a file of the person's. */
final class ReviewFile extends LightVirtualFile {

    private final transient Waiting.Entry entry;

    private final transient ReadReview.Read read;

    private final transient List<IntoProjects.Target> into;

    ReviewFile(Waiting.Entry entry, ReadReview.Read read, List<IntoProjects.Target> into) {
        super(entry.push().name() + ": " + entry.push().subject());
        this.entry = entry;
        this.read = read;
        this.into = List.copyOf(into);
        setWritable(false);
    }

    Waiting.Entry entry() {
        return entry;
    }

    ReadReview.Read read() {
        return read;
    }

    List<IntoProjects.Target> into() {
        return into;
    }
}

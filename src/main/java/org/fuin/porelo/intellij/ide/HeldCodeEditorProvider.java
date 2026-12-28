package org.fuin.porelo.intellij.ide;

import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorPolicy;
import com.intellij.openapi.fileEditor.FileEditorProvider;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;

/** Shows a {@link HeldCodeFile} as the code of a held item, and nothing else. */
public final class HeldCodeEditorProvider implements FileEditorProvider, DumbAware {

    @Override
    public boolean accept(Project project, VirtualFile file) {
        return file instanceof HeldCodeFile;
    }

    @Override
    public boolean acceptRequiresReadAction() {
        return false;
    }

    @Override
    public FileEditor createEditor(Project project, VirtualFile file) {
        return new HeldCodeEditor(project, (HeldCodeFile) file);
    }

    @Override
    public String getEditorTypeId() {
        return "porelo-held-code";
    }

    @Override
    public FileEditorPolicy getPolicy() {
        return FileEditorPolicy.HIDE_DEFAULT_EDITOR;
    }
}

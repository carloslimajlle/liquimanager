package io.github.carloslimajlle.liquimanager.intellij.actions;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.jetbrains.annotations.NotNull;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;

import io.github.carloslimajlle.liquimanager.intellij.LqmNotify;
import io.github.carloslimajlle.liquimanager.intellij.LqmRemote;
import io.github.carloslimajlle.liquimanager.intellij.core.ProjectLink;

/** Writes a {@code .lqm/project.json} to fill in, or opens the one there is. Committed, it links every developer of the repository. */
public final class LqmLinkProjectAction extends AnAction implements DumbAware {

    static final String TEMPLATE = """
            {
              "server": "http://localhost:8080",
              "project": "%s",
              "sso": "http://localhost:8081/realms/liquimanager"
            }
            """;

    @Override
    public void actionPerformed(@NotNull AnActionEvent event) {
        Project project = event.getProject();
        String base = project == null ? null : project.getBasePath();
        if (base == null) {
            return;
        }
        VirtualFile root = LocalFileSystem.getInstance().refreshAndFindFileByPath(base);
        if (root == null) {
            return;
        }
        try {
            VirtualFile file = WriteAction.compute(() -> {
                VirtualFile dir = VfsUtil.createDirectoryIfMissing(root, ".lqm");
                VirtualFile existing = dir.findChild("project.json");
                if (existing != null) {
                    return existing;
                }
                VirtualFile created = dir.createChildData(LqmLinkProjectAction.class, "project.json");
                created.setBinaryContent(TEMPLATE.formatted(project.getName().toLowerCase()).getBytes(StandardCharsets.UTF_8));
                return created;
            });
            FileEditorManager.getInstance(project).openFile(file, true);
            LqmNotify.info(project, "Ajuste " + ProjectLink.FILE + " (endereço do LiquiManager, slug do projeto e SSO), faça commit e entre pelo "
                    + "Tools → LiquiManager → Entrar.");
            LqmRemote.of(project).forget();
        } catch (IOException e) {
            LqmNotify.error(project, "Não foi possível criar " + ProjectLink.FILE + ": " + e.getMessage());
        }
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }
}

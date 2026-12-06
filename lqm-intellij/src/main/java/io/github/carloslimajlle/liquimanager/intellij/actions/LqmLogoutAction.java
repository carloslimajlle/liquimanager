package io.github.carloslimajlle.liquimanager.intellij.actions;

import org.jetbrains.annotations.NotNull;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;

import io.github.carloslimajlle.liquimanager.intellij.LqmAuth;
import io.github.carloslimajlle.liquimanager.intellij.LqmNotify;
import io.github.carloslimajlle.liquimanager.intellij.LqmRemote;

/** Forgets the session: the refresh token leaves the Password Safe and the SSO session is ended. */
public final class LqmLogoutAction extends AnAction implements DumbAware {

    @Override
    public void actionPerformed(@NotNull AnActionEvent event) {
        Project project = event.getProject();
        if (project == null) {
            return;
        }
        LqmRemote.of(project).link().ifPresent(link -> ApplicationManager.getApplication().executeOnPooledThread(() -> {
            LqmAuth.get().logout(link);
            LqmNotify.info(project, "Desconectado do LiquiManager.");
            LqmNotify.refreshEditors(project);
        }));
    }

    @Override
    public void update(@NotNull AnActionEvent event) {
        Project project = event.getProject();
        event.getPresentation().setEnabled(project != null
                && LqmRemote.of(project).link().map(l -> LqmAuth.get().signedIn(l)).orElse(false));
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }
}

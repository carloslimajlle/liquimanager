package io.github.carloslimajlle.liquimanager.intellij.actions;

import org.jetbrains.annotations.NotNull;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;

import io.github.carloslimajlle.liquimanager.intellij.LqmAuth;
import io.github.carloslimajlle.liquimanager.intellij.LqmNotify;
import io.github.carloslimajlle.liquimanager.intellij.LqmRemote;
import io.github.carloslimajlle.liquimanager.intellij.core.ProjectLink;

/** Tools → LiquiManager → Entrar: the company's SSO in the browser, back to the IDE. */
public final class LqmLoginAction extends AnAction implements DumbAware {

    @Override
    public void actionPerformed(@NotNull AnActionEvent event) {
        Project project = event.getProject();
        if (project != null) {
            login(project);
        }
    }

    /** Starts the sign-in for the project's link, or says what is missing for one. */
    public static void login(Project project) {
        ProjectLink.Found found = LqmRemote.of(project).found();
        if (found.link() == null) {
            LqmNotify.warn(project, found.problem() != null ? found.problem()
                    : "Este projeto não está ligado a um LiquiManager. Crie " + ProjectLink.FILE
                            + " com {\"server\": ..., \"project\": ..., \"sso\": ...} (Tools → LiquiManager → Ligar este projeto).");
            return;
        }
        ProjectLink link = found.link();
        ProgressManager.getInstance().run(new Task.Backgroundable(project, "Entrando no LiquiManager pelo navegador…", true) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                indicator.setText("Conclua o login na aba que abriu no navegador");
                try {
                    String user = LqmAuth.get().login(link, indicator);
                    LqmNotify.info(project, "Conectado ao LiquiManager como " + user + ".");
                    LqmNotify.refreshEditors(project);
                } catch (Exception e) {
                    if (!indicator.isCanceled()) {
                        LqmNotify.error(project, "Não foi possível entrar: " + e.getMessage());
                    }
                }
            }
        });
    }

    @Override
    public void update(@NotNull AnActionEvent event) {
        Project project = event.getProject();
        event.getPresentation().setEnabled(project != null);
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }
}

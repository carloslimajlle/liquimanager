package io.github.carloslimajlle.liquimanager.intellij.actions;

import org.jetbrains.annotations.NotNull;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;

import io.github.carloslimajlle.liquimanager.intellij.LqmLocalRunner;
import io.github.carloslimajlle.liquimanager.intellij.core.LocalDatabase;

/** One local-database command, from the Tools menu or the changelog's context menu. */
public abstract class LqmLocalAction extends AnAction implements DumbAware {

    private final LocalDatabase.Command command;

    protected LqmLocalAction(LocalDatabase.Command command) {
        this.command = command;
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent event) {
        Project project = event.getProject();
        if (project != null) {
            LqmLocalRunner.run(project, command, event.getData(CommonDataKeys.VIRTUAL_FILE));
        }
    }

    @Override
    public void update(@NotNull AnActionEvent event) {
        event.getPresentation().setEnabled(event.getProject() != null);
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    public static final class Update extends LqmLocalAction {
        public Update() {
            super(LocalDatabase.Command.UPDATE);
        }
    }

    public static final class UpdateSql extends LqmLocalAction {
        public UpdateSql() {
            super(LocalDatabase.Command.UPDATE_SQL);
        }
    }

    public static final class RollbackOne extends LqmLocalAction {
        public RollbackOne() {
            super(LocalDatabase.Command.ROLLBACK_ONE);
        }
    }

    public static final class Status extends LqmLocalAction {
        public Status() {
            super(LocalDatabase.Command.STATUS);
        }
    }
}

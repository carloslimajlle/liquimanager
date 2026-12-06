package io.github.carloslimajlle.liquimanager.intellij;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

import com.intellij.execution.filters.TextConsoleBuilderFactory;
import com.intellij.execution.ui.ConsoleView;
import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;

/** The output of the local-database actions: the "Banco local" tab of the LiquiManager window. */
@Service(Service.Level.PROJECT)
public final class LqmConsole implements Disposable {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final Project project;
    private ConsoleView view;

    public LqmConsole(Project project) {
        this.project = project;
    }

    public static LqmConsole of(Project project) {
        return project.getService(LqmConsole.class);
    }

    /** Created on first use, on the UI thread. */
    public synchronized ConsoleView view() {
        if (view == null) {
            view = TextConsoleBuilderFactory.getInstance().createBuilder(project).getConsole();
            Disposer.register(this, view);
        }
        return view;
    }

    public void title(String text) {
        print("\n[" + LocalTime.now().format(TIME) + "] " + text + "\n", ConsoleViewContentType.SYSTEM_OUTPUT);
    }

    public void out(String text) {
        print(text.endsWith("\n") ? text : text + "\n", ConsoleViewContentType.NORMAL_OUTPUT);
    }

    public void error(String text) {
        print(text.endsWith("\n") ? text : text + "\n", ConsoleViewContentType.ERROR_OUTPUT);
    }

    private void print(String text, ConsoleViewContentType type) {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (!project.isDisposed()) {
                view().print(text, type);
            }
        });
    }

    @Override
    public void dispose() {
        // the view is disposed with this service
    }
}

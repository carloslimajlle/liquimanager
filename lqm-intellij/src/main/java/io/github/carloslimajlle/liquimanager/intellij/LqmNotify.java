package io.github.carloslimajlle.liquimanager.intellij;

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.ui.EditorNotifications;

/** Balloons of the plugin, and the refresh of what the editors show after the session or the settings change. */
public final class LqmNotify {

    public static final String GROUP = "LiquiManager";

    private LqmNotify() {
    }

    public static void info(Project project, String message) {
        show(project, message, NotificationType.INFORMATION);
    }

    public static void warn(Project project, String message) {
        show(project, message, NotificationType.WARNING);
    }

    public static void error(Project project, String message) {
        show(project, message, NotificationType.ERROR);
    }

    private static void show(Project project, String message, NotificationType type) {
        NotificationGroupManager.getInstance().getNotificationGroup(GROUP).createNotification("LiquiManager", message, type).notify(project);
    }

    /** Asks every open changelog to be judged again, and the banners to be redrawn. */
    public static void refreshEditors(Project project) {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (project.isDisposed()) {
                return;
            }
            LqmRemote.of(project).forget();
            DaemonCodeAnalyzer.getInstance(project).restart();
            EditorNotifications.getInstance(project).updateAllNotifications();
        });
    }
}

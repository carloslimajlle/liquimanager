package io.github.carloslimajlle.liquimanager.intellij;

import java.util.Optional;
import java.util.function.Function;

import javax.swing.JComponent;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.EditorNotificationPanel;
import com.intellij.ui.EditorNotificationProvider;

import io.github.carloslimajlle.liquimanager.intellij.actions.LqmLoginAction;
import io.github.carloslimajlle.liquimanager.intellij.core.ChangelogFormat;
import io.github.carloslimajlle.liquimanager.intellij.core.ProjectLink;

/**
 * Above a changelog of a project linked to a LiquiManager, while the developer is not signed in: the editor judges with the
 * default package and cannot say where the changesets are, and this says so, with the way out.
 */
public final class LqmEditorBanner implements EditorNotificationProvider, DumbAware {

    private static final Logger LOG = Logger.getInstance(LqmEditorBanner.class);

    @Override
    public @Nullable Function<? super @NotNull FileEditor, ? extends @Nullable JComponent> collectNotificationData(
            @NotNull Project project, @NotNull VirtualFile file) {
        if (!isChangelog(file)) {
            return null;
        }
        LqmRemote remote = LqmRemote.of(project);
        ProjectLink.Found found = remote.found();
        if (LOG.isDebugEnabled()) {
            LOG.debug("LiquiManager: changelog " + file.getName() + " em " + project.getBasePath() + "; ligação "
                    + (found.problem() != null ? "com problema: " + found.problem()
                            : found.link() == null ? "ausente" : found.link().project() + " em " + found.link().server()
                                    + (LqmAuth.get().signedIn(found.link()) ? ", conectado" : ", sem login")));
        }
        if (found.problem() != null) {
            String problem = found.problem();
            return editor -> {
                EditorNotificationPanel panel = new EditorNotificationPanel(editor, EditorNotificationPanel.Status.Warning);
                panel.setText("LiquiManager: " + problem);
                return panel;
            };
        }
        Optional<ProjectLink> link = Optional.ofNullable(found.link());
        if (link.isEmpty() || LqmAuth.get().signedIn(link.get())) {
            return null;
        }
        String name = link.get().project();
        return editor -> {
            EditorNotificationPanel panel = new EditorNotificationPanel(editor, EditorNotificationPanel.Status.Info);
            panel.setText("Projeto ligado ao LiquiManager (" + name + "). Entre para usar as políticas do projeto e ver em que ambiente "
                    + "cada changeset está.");
            panel.createActionLabel("Entrar", () -> LqmLoginAction.login(project));
            return panel;
        };
    }

    static boolean isChangelog(VirtualFile file) {
        if (file.isDirectory() || file.getLength() > 2_000_000) {
            return false;
        }
        try {
            String head = new String(file.contentsToByteArray(), 0, (int) Math.min(file.getLength(), 4096), file.getCharset());
            return ChangelogFormat.detect(file.getName(), head).isPresent();
        } catch (java.io.IOException e) {
            return false;
        }
    }
}

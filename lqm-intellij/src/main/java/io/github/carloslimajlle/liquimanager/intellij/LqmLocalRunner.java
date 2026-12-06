package io.github.carloslimajlle.liquimanager.intellij;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.LightVirtualFile;

import io.github.carloslimajlle.liquimanager.intellij.core.LocalDatabase;
import io.github.carloslimajlle.liquimanager.intellij.core.LqmApi;

/** Runs a local-database command for the project: works out the changelog and the roots, refuses shared databases, prints the result. */
public final class LqmLocalRunner {

    private static final List<String> MASTERS = List.of("db/changelog/db.changelog-master.xml", "db/changelog/db.changelog-master.yaml",
            "db/changelog/db.changelog-master.yml", "db/changelog/db.changelog-master.json", "db/changelog/db.changelog-master.sql");

    private LqmLocalRunner() {
    }

    /** From the UI thread. {@code context} is the file the developer is in, when there is one. */
    public static void run(Project project, LocalDatabase.Command command, @Nullable VirtualFile context) {
        LqmLocalSettings.Values settings = LqmLocalSettings.of(project).snapshot();
        List<Path> roots = roots(project, context);
        String changelog = changelog(settings, roots, project, context);
        LqmToolWindow.show(project, LqmToolWindow.LOCAL_TAB);
        LqmConsole console = LqmConsole.of(project);
        if (changelog == null) {
            console.error("Não encontrei o changelog principal: informe-o em Settings → Tools → LiquiManager → Banco local "
                    + "(por exemplo db/changelog/db.changelog-master.xml), ou rode a ação com um changelog aberto.");
            return;
        }
        if (settings.url == null || settings.url.isBlank()) {
            console.error("Informe a URL JDBC do seu banco local em Settings → Tools → LiquiManager → Banco local.");
            return;
        }
        if (command.writes() && Messages.showYesNoDialog(project,
                command.label + "?\n\nBanco: " + settings.url + "\nChangelog: " + changelog
                        + (settings.contexts.isBlank() ? "" : "\nContextos: " + settings.contexts),
                "LiquiManager · Banco local", Messages.getQuestionIcon()) != Messages.YES) {
            return;
        }
        String password = LqmLocalSettings.of(project).password();
        LocalDatabase.Target target = new LocalDatabase.Target(settings.url.trim(), settings.user, password, changelog, roots, settings.contexts);
        ProgressManager.getInstance().run(new Task.Backgroundable(project, "LiquiManager: " + command.label, false) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                console.title(command.label + " · " + target.url() + " · " + changelog);
                List<String> shared = new ArrayList<>();
                Optional<LqmApi> api = LqmRemote.of(project).api();
                if (api.isPresent()) {
                    try {
                        shared.addAll(api.get().connectionUrls());
                    } catch (IOException e) {
                        console.error("Aviso: não consegui conferir no LiquiManager se este banco é de um ambiente (" + e.getMessage()
                                + "). Sigo só com a regra do banco local.");
                    }
                }
                Optional<String> refused = LocalDatabase.refusal(target.url(), shared);
                if (refused.isPresent()) {
                    console.error("Recusado: " + refused.get() + ".");
                    LqmNotify.warn(project, "Banco local recusado: " + refused.get() + ".");
                    return;
                }
                LocalDatabase.Outcome outcome = LocalDatabase.run(command, target);
                if (outcome.ok()) {
                    console.out(outcome.output().isBlank() ? "(nada a mostrar)" : outcome.output());
                    if (command == LocalDatabase.Command.UPDATE_SQL) {
                        ApplicationManager.getApplication().invokeLater(() -> FileEditorManager.getInstance(project)
                                .openFile(new LightVirtualFile("update-sql.sql", outcome.output()), true));
                    }
                    if (command.writes()) {
                        LqmNotify.info(project, command.label + ": concluído.");
                    }
                } else {
                    console.error(outcome.output());
                    LqmNotify.error(project, command.label + " falhou: veja a aba Banco local da janela LiquiManager.");
                }
            }
        });
    }

    /** The module's source and resource roots of the file in hand, or every source root of the project. */
    static List<Path> roots(Project project, @Nullable VirtualFile context) {
        List<VirtualFile> roots = new ArrayList<>();
        Module module = context == null ? null : ProjectFileIndex.getInstance(project).getModuleForFile(context);
        if (module != null) {
            roots.addAll(List.of(ModuleRootManager.getInstance(module).getSourceRoots(false)));
        } else {
            roots.addAll(List.of(ProjectRootManager.getInstance(project).getContentSourceRoots()));
        }
        List<Path> out = new ArrayList<>();
        for (VirtualFile root : roots) {
            Path path = root.getFileSystem().getNioPath(root);
            if (path != null && !out.contains(path)) {
                out.add(path);
            }
        }
        return out;
    }

    private static String changelog(LqmLocalSettings.Values settings, List<Path> roots, Project project, @Nullable VirtualFile context) {
        if (settings.changelog != null && !settings.changelog.isBlank()) {
            return settings.changelog.trim();
        }
        for (Path root : roots) {
            for (String master : MASTERS) {
                if (Files.isRegularFile(root.resolve(master))) {
                    return master;
                }
            }
        }
        if (context != null && LqmEditorBanner.isChangelog(context)) {
            VirtualFile root = ProjectFileIndex.getInstance(project).getSourceRootForFile(context);
            return root == null ? null : VfsUtilCore.getRelativePath(context, root, '/');
        }
        return null;
    }
}

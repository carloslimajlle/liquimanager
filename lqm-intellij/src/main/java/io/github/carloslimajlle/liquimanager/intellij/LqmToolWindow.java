package io.github.carloslimajlle.liquimanager.intellij;

import java.awt.BorderLayout;
import java.net.URI;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import javax.swing.JPanel;

import org.jetbrains.annotations.NotNull;

import com.fasterxml.jackson.databind.JsonNode;
import com.intellij.icons.AllIcons;
import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentFactory;

import io.github.carloslimajlle.liquimanager.intellij.core.ChangelogFormat;
import io.github.carloslimajlle.liquimanager.intellij.core.ChangesetLocator;
import io.github.carloslimajlle.liquimanager.intellij.core.LocalDatabase;

/** The LiquiManager window: the project's changesets per environment, its operations, what waits for the developer, and the local database. */
public final class LqmToolWindow implements ToolWindowFactory, DumbAware {

    public static final String ID = "LiquiManager";
    public static final String CHANGESETS_TAB = "Changesets";
    public static final String OPERATIONS_TAB = "Operações";
    public static final String PENDING_TAB = "Pendências";
    public static final String LOCAL_TAB = "Banco local";

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd/MM HH:mm", Locale.ROOT).withZone(ZoneId.systemDefault());

    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow window) {
        add(window, CHANGESETS_TAB, new LqmTablePanel(project, LqmToolWindow::changesets, LqmToolWindow::openChangeset));
        add(window, OPERATIONS_TAB, new LqmTablePanel(project, LqmToolWindow::operations,
                (p, api, id, key) -> BrowserUtil.browse(URI.create(api.link().web() + "/operations/" + key))));
        add(window, PENDING_TAB, new LqmTablePanel(project, LqmToolWindow::pending,
                (p, api, id, key) -> BrowserUtil.browse(URI.create(api.link().web() + "/"))));
        Content local = ContentFactory.getInstance().createContent(localPanel(project), LOCAL_TAB, false);
        window.getContentManager().addContent(local);
    }

    private static void add(ToolWindow window, String name, LqmTablePanel panel) {
        Content content = ContentFactory.getInstance().createContent(panel, name, false);
        Disposer.register(content, panel);
        window.getContentManager().addContent(content);
    }

    /** Opens the window on a tab. From the UI thread. */
    public static void show(Project project, String tab) {
        ToolWindow window = ToolWindowManager.getInstance(project).getToolWindow(ID);
        if (window == null) {
            return;
        }
        window.activate(() -> {
            Content content = window.getContentManager().findContent(tab);
            if (content != null) {
                window.getContentManager().setSelectedContent(content);
            }
        }, false);
    }

    // ------------------------------------------------------------------ changesets

    static LqmTablePanel.Table changesets(io.github.carloslimajlle.liquimanager.intellij.core.LqmApi api, java.util.UUID projectId)
            throws java.io.IOException {
        JsonNode page = api.changesets(projectId, 200);
        List<String> envs = new ArrayList<>();
        page.path("environments").forEach(e -> envs.add(e.asText()));
        List<String> columns = new ArrayList<>(List.of("Changeset", "Autor", "Release", "Arquivo"));
        columns.addAll(envs);
        List<Object[]> rows = new ArrayList<>();
        List<Object> keys = new ArrayList<>();
        for (JsonNode cs : page.path("content")) {
            List<Object> row = new ArrayList<>(List.of(cs.path("changesetId").asText(), cs.path("author").asText(),
                    cs.path("release").asText(""), cs.path("filePath").asText()));
            for (String env : envs) {
                row.add(cell(find(cs.path("environments"), env)));
            }
            rows.add(row.toArray());
            keys.add(new String[] {cs.path("changesetId").asText(), cs.path("author").asText(), cs.path("filePath").asText()});
        }
        return new LqmTablePanel.Table(columns, rows, keys);
    }

    private static Optional<JsonNode> find(JsonNode states, String env) {
        for (JsonNode state : states) {
            if (env.equals(state.path("environment").asText())) {
                return Optional.of(state);
            }
        }
        return Optional.empty();
    }

    private static String cell(Optional<JsonNode> state) {
        if (state.isEmpty() || state.get().path("status").isMissingNode()) {
            return "—";
        }
        String status = state.get().path("status").asText();
        String symbol = switch (status) {
            case "EXECUTED" -> "✓";
            case "FAILED" -> "✗ falhou";
            case "ROLLED_BACK" -> "↺ desfeito";
            default -> status.toLowerCase(Locale.ROOT);
        };
        String at = state.get().path("deployedAt").asText(null);
        return at == null ? symbol : symbol + " " + when(at);
    }

    /** Double-click on a changeset: the file at the changeset, when the project has it. */
    private static void openChangeset(Project project, io.github.carloslimajlle.liquimanager.intellij.core.LqmApi api,
                                      java.util.UUID projectId, Object key) {
        String[] k = (String[]) key;
        for (VirtualFile root : ProjectRootManager.getInstance(project).getContentSourceRoots()) {
            VirtualFile file = root.findFileByRelativePath(k[2]);
            if (file == null) {
                continue;
            }
            int offset = 0;
            try {
                String text = VfsUtilCore.loadText(file);
                Optional<ChangelogFormat> format = ChangelogFormat.detect(file.getName(), text);
                if (format.isPresent()) {
                    offset = ChangesetLocator.locate(format.get(), text, k[0], k[1]).map(ChangesetLocator.Span::start).orElse(0);
                }
            } catch (java.io.IOException e) {
                // open at the top
            }
            FileEditorManager.getInstance(project).openTextEditor(new OpenFileDescriptor(project, file, offset), true);
            return;
        }
        LqmNotify.warn(project, k[2] + " não está neste projeto (talvez em outra branch).");
    }

    // ------------------------------------------------------------------ operations and pending

    static LqmTablePanel.Table operations(io.github.carloslimajlle.liquimanager.intellij.core.LqmApi api, java.util.UUID projectId)
            throws java.io.IOException {
        JsonNode page = api.operations(100);
        JsonNode content = page.has("content") ? page.path("content") : page;
        List<Object[]> rows = new ArrayList<>();
        List<Object> keys = new ArrayList<>();
        for (JsonNode op : content) {
            rows.add(new Object[] {when(op.path("startedAt").asText(null)), op.path("command").asText(), op.path("environment").asText(""),
                    op.path("status").asText(), op.path("changesetCount").asInt(0) + (op.hasNonNull("changeset") ? " · " + op.path("changeset").asText() : ""),
                    op.path("executedBy").asText(""), op.path("connection").asText("")});
            keys.add(op.path("id").asText());
        }
        return new LqmTablePanel.Table(List.of("Quando", "Comando", "Ambiente", "Status", "Changesets", "Por", "Conexão"), rows, keys);
    }

    static LqmTablePanel.Table pending(io.github.carloslimajlle.liquimanager.intellij.core.LqmApi api, java.util.UUID projectId)
            throws java.io.IOException {
        JsonNode body = api.pending();
        List<Object[]> rows = new ArrayList<>();
        List<Object> keys = new ArrayList<>();
        for (JsonNode item : body.path("items")) {
            String kind = switch (item.path("kind").asText()) {
                case "PROMOTION" -> "Promoção";
                case "ROLLBACK" -> "Rollback";
                case "EXCEPTION" -> "Exceção de política";
                case "ACCESS" -> "Pedido de acesso";
                default -> item.path("kind").asText();
            };
            String what = item.hasNonNull("changeset") ? item.path("changeset").asText()
                    : item.hasNonNull("release") ? item.path("release").asText() : item.path("check").asText("");
            rows.add(new Object[] {kind, item.path("environment").asText(""), what, item.path("requestedBy").asText(""),
                    when(item.path("at").asText(null))});
            keys.add(item.path("id").asText());
        }
        return new LqmTablePanel.Table(List.of("O quê", "Ambiente", "Sobre", "Pedido por", "Quando"), rows, keys);
    }

    private static String when(String iso) {
        if (iso == null || iso.isBlank()) {
            return "";
        }
        try {
            return WHEN.format(Instant.parse(iso));
        } catch (RuntimeException e) {
            return iso;
        }
    }

    // ------------------------------------------------------------------ local database

    private static JPanel localPanel(Project project) {
        JPanel panel = new JPanel(new BorderLayout());
        DefaultActionGroup group = new DefaultActionGroup();
        group.add(DumbAwareAction.create(LocalDatabase.Command.STATUS.label, AllIcons.Actions.ShowAsTree,
                e -> LqmLocalRunner.run(project, LocalDatabase.Command.STATUS, current(project))));
        group.add(DumbAwareAction.create(LocalDatabase.Command.UPDATE_SQL.label, AllIcons.Actions.ShowCode,
                e -> LqmLocalRunner.run(project, LocalDatabase.Command.UPDATE_SQL, current(project))));
        group.add(DumbAwareAction.create(LocalDatabase.Command.UPDATE.label, AllIcons.Actions.Execute,
                e -> LqmLocalRunner.run(project, LocalDatabase.Command.UPDATE, current(project))));
        group.add(DumbAwareAction.create(LocalDatabase.Command.ROLLBACK_ONE.label, AllIcons.Actions.Rollback,
                e -> LqmLocalRunner.run(project, LocalDatabase.Command.ROLLBACK_ONE, current(project))));
        ActionToolbar toolbar = ActionManager.getInstance().createActionToolbar("LiquiManager.Local", group, false);
        toolbar.setTargetComponent(panel);
        panel.add(toolbar.getComponent(), BorderLayout.WEST);
        panel.add(LqmConsole.of(project).view().getComponent(), BorderLayout.CENTER);
        return panel;
    }

    private static VirtualFile current(Project project) {
        VirtualFile[] open = FileEditorManager.getInstance(project).getSelectedFiles();
        return open.length == 0 ? null : open[0];
    }
}

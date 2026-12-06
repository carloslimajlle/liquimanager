package io.github.carloslimajlle.liquimanager.intellij;

import java.awt.BorderLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.table.DefaultTableModel;

import com.intellij.icons.AllIcons;
import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.JBUI;

import io.github.carloslimajlle.liquimanager.intellij.actions.LqmLoginAction;
import io.github.carloslimajlle.liquimanager.intellij.core.LqmApi;
import io.github.carloslimajlle.liquimanager.intellij.core.ProjectLink;

/** A tab of the LiquiManager window that lists something from the server: a toolbar, a line of status, a table. */
final class LqmTablePanel extends JPanel implements Disposable {

    /** What a tab shows: columns, rows, and a key per row for the double-click. */
    record Table(List<String> columns, List<Object[]> rows, List<Object> keys) {
    }

    /** Loads a tab's table. Runs on a pooled thread. */
    @FunctionalInterface
    interface Loader {
        Table load(LqmApi api, UUID projectId) throws IOException;
    }

    /** What a double-click on a row does, given the row's key. Runs on the UI thread. */
    @FunctionalInterface
    interface Opener {
        void open(Project project, LqmApi api, UUID projectId, Object key);
    }

    private final Project project;
    private final Loader loader;
    private final Opener opener;
    private final JBLabel status = new JBLabel("", SwingConstants.LEFT);
    private final JBTable table = new JBTable();
    private volatile List<Object> keys = List.of();
    private volatile LqmApi api;
    private volatile UUID projectId;
    private final LqmAuth.Listener onSession = this::reload;

    LqmTablePanel(Project project, Loader loader, Opener opener) {
        super(new BorderLayout());
        this.project = project;
        this.loader = loader;
        this.opener = opener;

        DefaultActionGroup group = new DefaultActionGroup();
        group.add(DumbAwareAction.create("Atualizar", AllIcons.Actions.Refresh, e -> reload()));
        group.add(DumbAwareAction.create("Entrar no LiquiManager", AllIcons.General.User, e -> LqmLoginAction.login(project)));
        group.add(DumbAwareAction.create("Abrir no navegador", AllIcons.General.Web, e -> {
            if (api != null && projectId != null) {
                BrowserUtil.browse(LqmApi.webPage(api.link(), projectId));
            }
        }));
        ActionToolbar toolbar = ActionManager.getInstance().createActionToolbar("LiquiManager.Table", group, true);
        toolbar.setTargetComponent(this);

        JPanel top = new JPanel(new BorderLayout());
        top.add(toolbar.getComponent(), BorderLayout.WEST);
        status.setBorder(JBUI.Borders.empty(0, 8));
        top.add(status, BorderLayout.CENTER);
        add(top, BorderLayout.NORTH);

        table.setAutoCreateRowSorter(true);
        table.getEmptyText().setText("Nada para mostrar");
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if (event.getClickCount() == 2 && table.getSelectedRow() >= 0 && api != null) {
                    int row = table.convertRowIndexToModel(table.getSelectedRow());
                    if (row < keys.size()) {
                        opener.open(project, api, projectId, keys.get(row));
                    }
                }
            }
        });
        add(new JBScrollPane(table), BorderLayout.CENTER);
        LqmAuth.get().addListener(onSession);
        reload();
    }

    void reload() {
        LqmRemote remote = LqmRemote.of(project);
        ProjectLink.Found found = remote.found();
        if (found.link() == null) {
            show(found.problem() != null ? found.problem()
                    : "Projeto não ligado a um LiquiManager: Tools → LiquiManager → Ligar este projeto.", null);
            return;
        }
        Optional<LqmApi> remoteApi = remote.api();
        if (remoteApi.isEmpty()) {
            show("Entre no LiquiManager para ver os dados do projeto " + found.link().project() + ".", null);
            return;
        }
        show("Carregando…", null);
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                Optional<UUID> id = remote.projectId(remoteApi.get());
                if (id.isEmpty()) {
                    show("O projeto \"" + found.link().project() + "\" não existe no LiquiManager, ou você não tem acesso a ele.", null);
                    return;
                }
                Table loaded = loader.load(remoteApi.get(), id.get());
                api = remoteApi.get();
                projectId = id.get();
                show(found.link().project() + " · " + loaded.rows().size() + " linha(s) · " + found.link().server(), loaded);
            } catch (IOException e) {
                show(e.getMessage(), null);
            }
        });
    }

    private void show(String text, Table loaded) {
        ApplicationManager.getApplication().invokeLater(() -> {
            status.setText(text);
            if (loaded != null) {
                DefaultTableModel model = new DefaultTableModel(loaded.columns().toArray(), 0) {
                    @Override
                    public boolean isCellEditable(int row, int column) {
                        return false;
                    }
                };
                loaded.rows().forEach(model::addRow);
                keys = loaded.keys();
                table.setModel(model);
            } else if (!"Carregando…".equals(text)) {
                keys = List.of();
                table.setModel(new DefaultTableModel());
            }
        });
    }

    @Override
    public void dispose() {
        LqmAuth.get().removeListener(onSession);
    }
}

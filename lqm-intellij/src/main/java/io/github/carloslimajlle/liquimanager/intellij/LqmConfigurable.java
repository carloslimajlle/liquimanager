package io.github.carloslimajlle.liquimanager.intellij;

import java.awt.FlowLayout;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;

import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.Nullable;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.ui.TitledSeparator;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBPasswordField;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.UIUtil;

import io.github.carloslimajlle.liquimanager.intellij.actions.LqmLinkProjectAction;
import io.github.carloslimajlle.liquimanager.intellij.actions.LqmLoginAction;
import io.github.carloslimajlle.liquimanager.intellij.core.Dialects;
import io.github.carloslimajlle.liquimanager.intellij.core.PolicySource;
import io.github.carloslimajlle.liquimanager.intellij.core.ProjectLink;

/** Settings → Tools → LiquiManager: how changelogs are judged, the server, and the developer's own database. */
public final class LqmConfigurable implements Configurable {

    private final Project project;
    private ComboBox<String> dialect;
    private JBTextField environment;
    private JBCheckBox production;
    private JBLabel server;
    private JBTextField localUrl;
    private JBTextField localUser;
    private JBPasswordField localPassword;
    private JBTextField changelog;
    private JBTextField contexts;
    private boolean passwordTouched;
    private final LqmAuth.Listener authListener = () -> ApplicationManager.getApplication().invokeLater(() -> {
        if (server != null) {
            server.setText(serverText());
        }
    });

    public LqmConfigurable(Project project) {
        this.project = project;
    }

    @Override
    public @Nls String getDisplayName() {
        return "LiquiManager";
    }

    @Override
    public @Nullable JComponent createComponent() {
        dialect = new ComboBox<>(Dialects.ALL.toArray(String[]::new));
        environment = new JBTextField();
        production = new JBCheckBox("Ambiente de produção (regras mais rígidas e bloqueio a partir de CRITICAL)");
        JBLabel source = hint(sourceText());

        server = new JBLabel(serverText());
        LqmAuth.get().addListener(authListener);
        JButton login = new JButton("Entrar");
        login.addActionListener(e -> LqmLoginAction.login(project));
        JButton logout = new JButton("Sair");
        logout.addActionListener(e -> LqmRemote.of(project).link().ifPresent(link ->
                ApplicationManager.getApplication().executeOnPooledThread(() -> {
                    LqmAuth.get().logout(link);
                    LqmNotify.refreshEditors(project);
                    ApplicationManager.getApplication().invokeLater(() -> {
                        if (server != null) {
                            server.setText(serverText());
                        }
                    });
                })));
        JButton link = new JButton("Ligar este projeto…");
        link.addActionListener(e -> new LqmLinkProjectAction().actionPerformed(
                com.intellij.openapi.actionSystem.AnActionEvent.createFromDataContext("LiquiManager.Settings", null,
                        dataId -> com.intellij.openapi.actionSystem.CommonDataKeys.PROJECT.is(dataId) ? project : null)));
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        buttons.add(login);
        buttons.add(logout);
        buttons.add(link);

        localUrl = new JBTextField();
        localUrl.getEmptyText().setText("jdbc:postgresql://localhost:5432/meu_banco");
        localUser = new JBTextField();
        localPassword = new JBPasswordField();
        localPassword.getDocument().addDocumentListener(new com.intellij.ui.DocumentAdapter() {
            @Override
            protected void textChanged(javax.swing.event.DocumentEvent e) {
                passwordTouched = true;
            }
        });
        changelog = new JBTextField();
        changelog.getEmptyText().setText("db/changelog/db.changelog-master.xml (encontrado sozinho)");
        contexts = new JBTextField();
        contexts.getEmptyText().setText("todos");

        JPanel panel = FormBuilder.createFormBuilder()
                .addComponent(new TitledSeparator("Avaliação no editor"))
                .addLabeledComponent("Dialeto do banco:", dialect)
                .addLabeledComponent("Ambiente:", environment)
                .addComponent(production)
                .addComponent(source)
                .addComponent(new TitledSeparator("Servidor"))
                .addComponent(server)
                .addComponent(buttons)
                .addComponent(hint("<html>Ligado e conectado, o editor usa o pacote de políticas do projeto e mostra em que ambiente cada "
                        + "changeset está. A ligação fica em " + ProjectLink.FILE + " (faça commit); o login é seu, pelo SSO.</html>"))
                .addComponent(new TitledSeparator("Banco local"))
                .addLabeledComponent("URL JDBC:", localUrl)
                .addLabeledComponent("Usuário:", localUser)
                .addLabeledComponent("Senha:", localPassword)
                .addLabeledComponent("Changelog:", changelog)
                .addLabeledComponent("Contextos:", contexts)
                .addComponent(hint("<html>Só um banco deste computador (localhost), e nunca um que o LiquiManager conheça como conexão de "
                        + "um ambiente: DEV, HML e PRD recebem as mudanças pela esteira. A senha fica no Password Safe; o resto, "
                        + "no workspace do projeto (fora do Git). Suporta PostgreSQL e SQL Server.</html>"))
                .addComponentFillVertically(new JPanel(), 0)
                .getPanel();
        reset();
        return panel;
    }

    private static JBLabel hint(String text) {
        JBLabel label = new JBLabel(text);
        label.setForeground(UIUtil.getContextHelpForeground());
        return label;
    }

    private String sourceText() {
        String broken = LqmInstall.problem();
        if (broken != null) {
            return "<html>Instalação incompleta: " + broken + "</html>";
        }
        if (LqmRemote.of(project).status() == LqmRemote.Status.CONNECTED) {
            return "Pacote de políticas: o do projeto no LiquiManager.";
        }
        String base = project.getBasePath();
        boolean own = base != null && Files.isRegularFile(Path.of(base).resolve(PolicySource.PROJECT_FILE));
        return own ? "Pacote de políticas: " + PolicySource.PROJECT_FILE + " deste projeto."
                : "Pacote de políticas: o padrão do LiquiManager (entre no servidor para usar o do projeto).";
    }

    private String serverText() {
        LqmRemote remote = LqmRemote.of(project);
        ProjectLink.Found found = remote.found();
        if (found.problem() != null) {
            return "<html>" + found.problem() + "</html>";
        }
        if (found.link() == null) {
            return "Projeto não ligado a um LiquiManager.";
        }
        ProjectLink link = found.link();
        String who = LqmAuth.get().signedIn(link) ? "conectado como " + LqmAuth.get().username(link) : "não conectado";
        return "<html>" + link.server() + " · projeto <b>" + link.project() + "</b> · " + who + "</html>";
    }

    @Override
    public boolean isModified() {
        LqmSettings.Values saved = LqmSettings.of(project).getState();
        LqmLocalSettings.Values local = LqmLocalSettings.of(project).getState();
        return !Objects.equals(saved.dialect, dialect.getSelectedItem())
                || !Objects.equals(saved.environment, environment.getText().trim())
                || saved.production != production.isSelected()
                || !Objects.equals(local.url, localUrl.getText().trim())
                || !Objects.equals(local.user, localUser.getText().trim())
                || !Objects.equals(local.changelog, changelog.getText().trim())
                || !Objects.equals(local.contexts, contexts.getText().trim())
                || passwordTouched;
    }

    @Override
    public void apply() {
        LqmSettings.Values saved = LqmSettings.of(project).getState();
        saved.dialect = (String) dialect.getSelectedItem();
        String env = environment.getText().trim();
        saved.environment = env.isEmpty() ? "DEV" : env;
        saved.production = production.isSelected();

        LqmLocalSettings settings = LqmLocalSettings.of(project);
        LqmLocalSettings.Values local = settings.getState();
        local.url = localUrl.getText().trim();
        local.user = localUser.getText().trim();
        local.changelog = changelog.getText().trim();
        local.contexts = contexts.getText().trim();
        if (passwordTouched) {
            String password = new String(localPassword.getPassword());
            ApplicationManager.getApplication().executeOnPooledThread(() -> settings.password(password));
            passwordTouched = false;
        }
        // Open changelogs are judged again under the new settings.
        LqmNotify.refreshEditors(project);
    }

    @Override
    public void reset() {
        LqmSettings.Values saved = LqmSettings.of(project).getState();
        dialect.setSelectedItem(saved.dialect);
        environment.setText(saved.environment);
        production.setSelected(saved.production);
        LqmLocalSettings.Values local = LqmLocalSettings.of(project).getState();
        localUrl.setText(local.url);
        localUser.setText(local.user);
        changelog.setText(local.changelog);
        contexts.setText(local.contexts);
        localPassword.setText("");
        localPassword.getEmptyText().setText("(guardada no Password Safe; digite para trocar)");
        passwordTouched = false;
        server.setText(serverText());
    }

    @Override
    public void disposeUIResources() {
        LqmAuth auth = LqmAuth.get();
        if (auth != null) {
            auth.removeListener(authListener);
        }
        dialect = null;
        environment = null;
        production = null;
        server = null;
        localUrl = null;
        localUser = null;
        localPassword = null;
        changelog = null;
        contexts = null;
    }
}

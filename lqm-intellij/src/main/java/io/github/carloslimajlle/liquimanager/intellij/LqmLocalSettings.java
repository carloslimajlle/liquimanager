package io.github.carloslimajlle.liquimanager.intellij;

import com.intellij.credentialStore.CredentialAttributes;
import com.intellij.credentialStore.CredentialAttributesKt;
import com.intellij.credentialStore.Credentials;
import com.intellij.ide.passwordSafe.PasswordSafe;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.components.StoragePathMacros;
import com.intellij.openapi.project.Project;

/**
 * The developer's own database for the local actions. Personal, so it lives in the workspace file (never committed), and the password
 * in the Password Safe.
 */
@Service(Service.Level.PROJECT)
@State(name = "LiquiManagerLocalDatabase", storages = @Storage(StoragePathMacros.WORKSPACE_FILE))
public final class LqmLocalSettings implements PersistentStateComponent<LqmLocalSettings.Values> {

    public static final class Values {
        /** JDBC URL of a database on this machine. */
        public String url = "";
        public String user = "";
        /** The changelog to run, relative to a source root; blank finds db/changelog/db.changelog-master.*. */
        public String changelog = "";
        /** Liquibase contexts; blank runs every context. */
        public String contexts = "";

        Values copy() {
            Values out = new Values();
            out.url = url;
            out.user = user;
            out.changelog = changelog;
            out.contexts = contexts;
            return out;
        }
    }

    private final Project project;
    private Values values = new Values();

    public LqmLocalSettings(Project project) {
        this.project = project;
    }

    public static LqmLocalSettings of(Project project) {
        return project.getService(LqmLocalSettings.class);
    }

    @Override
    public Values getState() {
        return values;
    }

    @Override
    public void loadState(Values state) {
        values = state;
    }

    public Values snapshot() {
        return values.copy();
    }

    public String password() {
        Credentials stored = PasswordSafe.getInstance().get(attributes());
        return stored == null ? null : stored.getPasswordAsString();
    }

    public void password(String password) {
        PasswordSafe.getInstance().set(attributes(), password == null || password.isEmpty() ? null : new Credentials(values.user, password));
    }

    private CredentialAttributes attributes() {
        return new CredentialAttributes(CredentialAttributesKt.generateServiceName("LiquiManager banco local", project.getLocationHash()));
    }
}

package io.github.carloslimajlle.liquimanager.intellij;

import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.project.Project;

/**
 * Per-project choices of the plugin, kept in {@code .idea/liquimanager.xml}: a file the team may commit, so everyone
 * on the project judges changelogs the same way.
 */
@Service(Service.Level.PROJECT)
@State(name = "LiquiManagerSettings", storages = @Storage("liquimanager.xml"))
public final class LqmSettings implements PersistentStateComponent<LqmSettings.Values> {

    /** Public fields with defaults: the form IntelliJ serializes. */
    public static final class Values {
        /** The dialect the SQL of each changeset is generated for: mssql, postgresql, oracle or mysql. */
        public String dialect = "mssql";
        /** The environment the checks are told about; the pipeline's MR job judges for DEV. */
        public String environment = "DEV";
        /** Turns on the stricter rules, and the CRITICAL threshold of the default package. */
        public boolean production;

        Values copy() {
            Values out = new Values();
            out.dialect = dialect;
            out.environment = environment;
            out.production = production;
            return out;
        }
    }

    private Values values = new Values();

    public static LqmSettings of(Project project) {
        return project.getService(LqmSettings.class);
    }

    @Override
    public Values getState() {
        return values;
    }

    @Override
    public void loadState(Values state) {
        values = state;
    }

    /** A copy, safe to read from a background thread while the settings page writes. */
    public Values snapshot() {
        return values.copy();
    }
}

package io.github.carloslimajlle.liquimanager.intellij.core;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Which LiquiManager a repository belongs to: {@code .lqm/project.json}, committed with the code so every developer of the
 * project is linked the same way. It holds addresses and names, never a credential.
 *
 * <pre>{"server": "https://lqm.empresa.com", "project": "clientes", "sso": "https://sso.empresa.com/realms/liquimanager"}</pre>
 *
 * @param server   the LiquiManager address, without {@code /api/v1}
 * @param project  the project's slug, the one the pipeline reports with
 * @param sso      the OIDC issuer the developer signs in with
 * @param clientId the issuer's client for the plugin; {@code lqm-intellij} when left out
 * @param workspace the workspace's slug; the default workspace when left out
 * @param web      the web interface's address, when it is not {@code server} (locally the SPA runs on its own port)
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ProjectLink(String server, String project, String sso, String clientId, String workspace, String web) {

    public static final String FILE = ".lqm/project.json";
    public static final String DEFAULT_CLIENT = "lqm-intellij";

    private static final ObjectMapper JSON = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    /** What was found at a project's root: the link, or why there is none. Both null when the file does not exist. */
    public record Found(ProjectLink link, String problem) {
    }

    public ProjectLink {
        server = trimSlash(server);
        sso = trimSlash(sso);
        clientId = clientId == null || clientId.isBlank() ? DEFAULT_CLIENT : clientId.trim();
        workspace = workspace == null || workspace.isBlank() ? null : workspace.trim();
        project = project == null ? null : project.trim();
        web = web == null || web.isBlank() ? server : trimSlash(web);
    }

    public ProjectLink(String server, String project, String sso, String clientId, String workspace) {
        this(server, project, sso, clientId, workspace, null);
    }

    public static Found find(Path projectRoot) {
        if (projectRoot == null) {
            return new Found(null, null);
        }
        Path file = projectRoot.resolve(FILE);
        if (!Files.isRegularFile(file)) {
            return new Found(null, null);
        }
        try {
            ProjectLink link = JSON.readValue(file.toFile(), ProjectLink.class);
            String problem = link.problem();
            return problem == null ? new Found(link, null) : new Found(null, FILE + ": " + problem);
        } catch (IOException e) {
            return new Found(null, FILE + " não pôde ser lido: " + e.getMessage());
        }
    }

    /** The API's base, {@code <server>/api/v1}. */
    public URI api() {
        return URI.create(server + "/api/v1");
    }

    /** Where the credentials of this link are kept: one sign-in per issuer, shared by every project on it. */
    public String credentialKey() {
        return sso + "|" + clientId;
    }

    private String problem() {
        if (server == null || !(server.startsWith("http://") || server.startsWith("https://"))) {
            return "\"server\" precisa ser um endereço http(s)";
        }
        if (project == null || project.isBlank()) {
            return "\"project\" (o slug do projeto no LiquiManager) é obrigatório";
        }
        if (sso == null || !(sso.startsWith("http://") || sso.startsWith("https://"))) {
            return "\"sso\" (o emissor OIDC, por exemplo https://sso/realms/liquimanager) é obrigatório";
        }
        return null;
    }

    private static String trimSlash(String value) {
        if (value == null) {
            return null;
        }
        String out = value.trim();
        while (out.endsWith("/")) {
            out = out.substring(0, out.length() - 1);
        }
        return out;
    }
}

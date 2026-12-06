package io.github.carloslimajlle.liquimanager.intellij.core;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import io.github.carloslimajlle.liquimanager.client.EffectivePolicies;

/**
 * The LiquiManager API as the signed-in developer sees it. Every call carries the developer's token: what comes back is what their
 * bindings let them see, never more than the web interface would show them.
 */
public final class LqmApi {

    /** An answer that is not a 2xx. {@link #status} 401 means the developer has to sign in (again). */
    public static final class ApiException extends IOException {
        private final int status;

        public ApiException(int status, String message) {
            super(message);
            this.status = status;
        }

        public int status() {
            return status;
        }

        public boolean needsLogin() {
            return status == 401;
        }
    }

    /** A changeset of the open file, with the checksum Liquibase computes for its text now. */
    public record ChangesetRef(String id, String author, String filePath, String checksum) {
    }

    /** Where one changeset is, in one environment. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EnvState(String environment, String status, Instant deployedAt, String connection, String appliedChecksum,
                           boolean edited, int databases) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ChangesetState(String id, String author, String filePath, List<EnvState> states) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Environment(String code, String name, boolean production) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record States(List<Environment> environments, List<ChangesetState> changesets) {
    }

    /** Gives the current access token, or null when the developer is not signed in. */
    @FunctionalInterface
    public interface TokenSource {
        String accessToken() throws IOException;
    }

    private static final ObjectMapper JSON = new ObjectMapper().registerModule(new JavaTimeModule())
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final ProjectLink link;
    private final TokenSource tokens;
    private final HttpClient http;

    public LqmApi(ProjectLink link, TokenSource tokens, HttpClient http) {
        this.link = link;
        this.tokens = tokens;
        this.http = http;
    }

    public LqmApi(ProjectLink link, TokenSource tokens) {
        this(link, tokens, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
    }

    public ProjectLink link() {
        return link;
    }

    /** The project's id from its slug; empty when the project does not exist or the developer cannot see it. */
    public Optional<UUID> projectId() throws IOException {
        JsonNode list = get("/projects?q=" + encode(link.project()));
        for (JsonNode project : list) {
            if (link.project().equalsIgnoreCase(project.path("slug").asText())) {
                return Optional.of(UUID.fromString(project.path("id").asText()));
            }
        }
        return Optional.empty();
    }

    /** The package the pipeline would evaluate for the project in {@code env}. */
    public EffectivePolicies policies(UUID project, String env) throws IOException {
        return JSON.treeToValue(get("/projects/" + project + "/ide/policies?env=" + encode(env)), EffectivePolicies.class);
    }

    public States states(UUID project, List<ChangesetRef> changesets) throws IOException {
        JsonNode body = JSON.valueToTree(Map.of("changesets", changesets));
        return JSON.treeToValue(send("POST", "/projects/" + project + "/ide/changesets", body), States.class);
    }

    /** The project's changesets with their status per environment, newest first (the screen's table). */
    public JsonNode changesets(UUID project, int size) throws IOException {
        return get("/projects/" + project + "/changesets?size=" + size);
    }

    /** The project's latest operations, newest first. */
    public JsonNode operations(int size) throws IOException {
        return get("/operations?project=" + encode(link.project()) + "&size=" + size);
    }

    /** What waits for the developer to decide. */
    public JsonNode pending() throws IOException {
        return get("/me/pending");
    }

    /** The JDBC URLs of every connection LiquiManager knows: shared databases, which the plugin never writes to. */
    public List<String> connectionUrls() throws IOException {
        List<String> out = new ArrayList<>();
        for (JsonNode connection : get("/connections")) {
            String url = connection.path("jdbcUrl").asText(null);
            if (url != null) {
                out.add(url);
            }
        }
        return out;
    }

    /** The web interface's page for a project, to open in the browser. */
    public static URI webPage(ProjectLink link, UUID project) {
        return URI.create(link.web() + "/projects/" + project);
    }

    private JsonNode get(String path) throws IOException {
        return send("GET", path, null);
    }

    private JsonNode send(String method, String path, JsonNode body) throws IOException {
        String token = tokens.accessToken();
        if (token == null) {
            throw new ApiException(401, "não conectado ao LiquiManager");
        }
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(link.api() + path))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/json");
        if (link.workspace() != null) {
            request.header("X-LQM-Workspace", link.workspace());
        }
        if (body == null) {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            request.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        }
        HttpResponse<String> response;
        try {
            response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrompido", e);
        }
        if (response.statusCode() / 100 != 2) {
            throw new ApiException(response.statusCode(), describe(response));
        }
        return response.body() == null || response.body().isBlank() ? JSON.nullNode() : JSON.readTree(response.body());
    }

    private static String describe(HttpResponse<String> response) {
        String detail = null;
        try {
            JsonNode problem = JSON.readTree(response.body());
            detail = problem.path("detail").asText(problem.path("title").asText(null));
        } catch (IOException | RuntimeException e) {
            // not a problem document
        }
        return switch (response.statusCode()) {
            case 401 -> "a sessão do LiquiManager expirou: entre de novo";
            case 403 -> "sem permissão no LiquiManager" + (detail == null ? "" : ": " + detail);
            case 404 -> "não encontrado no LiquiManager" + (detail == null ? "" : ": " + detail);
            default -> "o LiquiManager respondeu HTTP " + response.statusCode() + (detail == null ? "" : ": " + detail);
        };
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}

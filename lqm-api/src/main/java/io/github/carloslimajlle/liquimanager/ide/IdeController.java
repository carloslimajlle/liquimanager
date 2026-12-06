package io.github.carloslimajlle.liquimanager.ide;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.carloslimajlle.liquimanager.catalog.WorkspaceContext;
import io.github.carloslimajlle.liquimanager.common.Api;
import io.github.carloslimajlle.liquimanager.common.LqmException;
import io.github.carloslimajlle.liquimanager.policies.PolicyResolver;

/**
 * What the IDE plugin asks, signed in as the developer (the user chain, not a service token).
 *
 * <p>The same answers the pipeline gets ({@code /policies/effective}, {@code /policies/checksum-check}), under a project the
 * caller can see: a binding scoped to the project is enough, and nobody hands a service token to a laptop.
 */
@RestController
@RequestMapping(Api.V1 + "/projects/{projectId}/ide")
class IdeController {

    private final JdbcClient jdbc;
    private final WorkspaceContext workspaces;
    private final PolicyResolver policies;

    IdeController(JdbcClient jdbc, WorkspaceContext workspaces, PolicyResolver policies) {
        this.jdbc = jdbc;
        this.workspaces = workspaces;
        this.policies = policies;
    }

    /** The package the pipeline would evaluate for this project in {@code env}: the shape of {@code /policies/effective}. */
    @GetMapping("/policies")
    Map<String, Object> policies(@RequestHeader(value = WorkspaceContext.HEADER, required = false) String ws,
                                 @PathVariable UUID projectId,
                                 @RequestParam String env,
                                 @RequestParam(required = false) String changelog) {
        UUID workspace = workspaces.resolve(ws);
        String slug = slugOf(workspace, projectId);
        PolicyResolver.Effective effective = policies.resolve(workspace, slug, env, changelog, Instant.now());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("package", effective.packageName());
        body.put("etag", effective.etag());
        body.put("blockThreshold", effective.blockThreshold());
        body.put("checks", effective.checks());
        body.put("exceptions", effective.exceptions());
        return body;
    }

    record Item(String id, String author, String filePath, String checksum) {
    }

    record StateRequest(List<Item> changesets) {
    }

    /**
     * For the changesets of the file open in the editor: where each one is, environment by environment, and whether the text in the
     * editor still matches what ran ({@code edited}: the checksum differs, so the next deploy fails with a validation error).
     * One entry per environment, with the worst status among its databases (FAILED, then EXECUTED, then the rest), as the matrix shows.
     */
    @PostMapping("/changesets")
    Map<String, Object> changesets(@RequestHeader(value = WorkspaceContext.HEADER, required = false) String ws,
                                   @PathVariable UUID projectId,
                                   @RequestBody StateRequest body) {
        UUID workspace = workspaces.resolve(ws);
        slugOf(workspace, projectId);

        List<Map<String, Object>> environments = jdbc.sql("""
                select code, name, is_production from environment where workspace_id = :ws order by sort_order, code
                """).param("ws", workspace).query().listOfRows().stream().map(r -> {
                    Map<String, Object> env = new LinkedHashMap<>();
                    env.put("code", r.get("code"));
                    env.put("name", r.get("name"));
                    env.put("production", r.get("is_production"));
                    return env;
                }).toList();

        Map<String, List<Map<String, Object>>> byKey = new HashMap<>();
        for (Map<String, Object> r : jdbc.sql("""
                select cs.cs_id, cs.author, cs.file_path, s.status, s.applied_checksum, s.deployed_at, c.slug as connection, e.code as environment
                  from changeset_state s
                  join changeset cs on cs.id = s.changeset_id
                  join changelog cl on cl.id = cs.changelog_id
                  join db_connection c on c.id = s.db_connection_id
                  join environment e on e.id = c.environment_id
                 where cl.project_id = :project
                """).param("project", projectId).query().listOfRows()) {
            byKey.computeIfAbsent(key((String) r.get("cs_id"), (String) r.get("author"), (String) r.get("file_path")),
                    k -> new ArrayList<>()).add(r);
        }

        List<Map<String, Object>> out = new ArrayList<>();
        List<Item> asked = body == null || body.changesets() == null ? List.of() : body.changesets();
        for (Item item : asked) {
            Map<String, Map<String, Object>> perEnv = new LinkedHashMap<>();
            for (Map<String, Object> row : byKey.getOrDefault(key(item.id(), item.author(), item.filePath()), List.of())) {
                String env = (String) row.get("environment");
                String status = (String) row.get("status");
                Map<String, Object> state = perEnv.computeIfAbsent(env, k -> {
                    Map<String, Object> s = new LinkedHashMap<>();
                    s.put("environment", k);
                    s.put("edited", false);
                    s.put("databases", 0);
                    return s;
                });
                state.put("databases", (int) state.get("databases") + 1);
                if (rank(status) > rank((String) state.get("status"))) {
                    state.put("status", status);
                }
                if ("EXECUTED".equals(status)) {
                    Instant at = row.get("deployed_at") == null ? null : ((Timestamp) row.get("deployed_at")).toInstant();
                    Instant before = (Instant) state.get("deployedAt");
                    if (at != null && (before == null || at.isAfter(before))) {
                        state.put("deployedAt", at);
                        state.put("connection", row.get("connection"));
                    }
                    String applied = (String) row.get("applied_checksum");
                    if (applied != null) {
                        state.put("appliedChecksum", applied);
                        if (item.checksum() != null && !applied.equals(item.checksum())) {
                            state.put("edited", true);
                        }
                    }
                }
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", item.id());
            entry.put("author", item.author());
            entry.put("filePath", item.filePath());
            entry.put("states", new ArrayList<>(perEnv.values()));
            out.add(entry);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("environments", environments);
        result.put("changesets", out);
        return result;
    }

    /** FAILED is what a row has to say first, then EXECUTED; anything else (rolled back, pending) only when nothing worse is known. */
    private static int rank(String status) {
        if (status == null) {
            return -1;
        }
        return switch (status) {
            case "FAILED" -> 3;
            case "EXECUTED" -> 2;
            case "ROLLED_BACK" -> 1;
            default -> 0;
        };
    }

    private String slugOf(UUID workspace, UUID projectId) {
        return jdbc.sql("select slug from project where id = :id and workspace_id = :ws")
                .param("id", projectId).param("ws", workspace).query(String.class).optional()
                .orElseThrow(() -> LqmException.notFound("project " + projectId));
    }

    /** Liquibase's identity of a changeset, with the path spelled the way every reporter spells it. */
    static String key(String id, String author, String filePath) {
        String path = filePath == null ? "" : filePath.replace('\\', '/').replaceFirst("^classpath:", "").replaceFirst("^/+", "");
        return id + "::" + (author == null ? "" : author) + "::" + path;
    }
}

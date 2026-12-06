package io.github.carloslimajlle.liquimanager.ide;

import static io.github.carloslimajlle.liquimanager.TestPayloads.changeset;
import static io.github.carloslimajlle.liquimanager.TestPayloads.payloadAt;
import static io.github.carloslimajlle.liquimanager.TestPayloads.uniqueUrl;
import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.carloslimajlle.liquimanager.AbstractDatabaseTest;
import io.github.carloslimajlle.liquimanager.access.RbacRules;
import tools.jackson.databind.JsonNode;

/** What the IDE plugin asks as the signed-in developer: the effective package, and where the open file's changesets are. */
class IdeIntegrationTest extends AbstractDatabaseTest {

    private static final String API = "/api/v1";

    private UUID ingest(String project, String env, String changesets) {
        HttpResponse<String> response = call("POST", API + "/ingest/operations", serviceToken("ingest"),
                payloadAt(env, UUID.randomUUID(), project, unique(env.toLowerCase()), uniqueUrl(), "update", "SUCCESS",
                        Instant.now().minusSeconds(30), changesets));
        assertThat(response.statusCode()).as(response.body()).isIn(200, 202);
        return jdbc.sql("select id from project where slug = :s").param("s", project).query(UUID.class).single();
    }

    private JsonNode states(UUID projectId, String checksum) {
        String body = """
                {"changesets":[
                  {"id":"A-1","author":"p.ricardo","filePath":"db/changelog/work/A-1.xml","checksum":"%s"},
                  {"id":"A-2","author":"p.ricardo","filePath":"db/changelog/work/A-2.xml","checksum":"9:new"}]}
                """.formatted(checksum);
        HttpResponse<String> response = post(API + "/projects/" + projectId + "/ide/changesets", body);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json(response);
    }

    @Test
    @DisplayName("each changeset comes back with its status per environment, and edited when the editor's checksum is not the one that ran")
    void stateByEnvironment() {
        String project = unique("ide");
        UUID projectId = ingest(project, "DEV", changeset("A-1", "EXECUTED"));
        ingest(project, "HML", changeset("A-1", "EXECUTED"));

        JsonNode same = states(projectId, "9:abc");
        assertThat(same.get("environments").toString()).contains("\"DEV\"").contains("\"HML\"");
        JsonNode a1 = same.get("changesets").get(0);
        assertThat(a1.get("states")).hasSize(2);
        for (JsonNode state : a1.get("states")) {
            assertThat(state.get("status").asString()).isEqualTo("EXECUTED");
            assertThat(state.get("edited").asBoolean()).isFalse();
            assertThat(state.get("appliedChecksum").asString()).isEqualTo("9:abc");
            assertThat(state.has("deployedAt")).isTrue();
        }
        assertThat(same.get("changesets").get(1).get("states")).as("A-2 never ran anywhere").isEmpty();

        JsonNode edited = states(projectId, "9:zzz");
        for (JsonNode state : edited.get("changesets").get(0).get("states")) {
            assertThat(state.get("edited").asBoolean()).as("the editor holds another text than the one that ran").isTrue();
        }
    }

    @Test
    @DisplayName("the effective package has the shape of /policies/effective, and an unknown project is a 404")
    void policies() {
        UUID projectId = ingest(unique("idepol"), "DEV", changeset("A-1", "EXECUTED"));
        JsonNode effective = json(get(API + "/projects/" + projectId + "/ide/policies?env=DEV"));
        assertThat(effective.get("package").asString()).isNotBlank();
        assertThat(effective.get("blockThreshold").asInt()).isBetween(0, 4);
        assertThat(effective.get("checks").size()).isPositive();

        assertThat(get(API + "/projects/" + UUID.randomUUID() + "/ide/policies?env=DEV").statusCode()).isEqualTo(404);
    }

    @Test
    @DisplayName("asking where changesets are only reads: it needs view, not workspace administration")
    void readOnlyPermission() {
        assertThat(RbacRules.required("POST", "/projects/" + UUID.randomUUID() + "/ide/changesets").permission()).isEqualTo("assignment:view");
        assertThat(RbacRules.required("GET", "/projects/" + UUID.randomUUID() + "/ide/policies").permission()).isEqualTo("assignment:view");
    }
}

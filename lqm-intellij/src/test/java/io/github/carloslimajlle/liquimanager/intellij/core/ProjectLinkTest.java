package io.github.carloslimajlle.liquimanager.intellij.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;

public class ProjectLinkTest {

    private static Path root(String json) throws Exception {
        Path root = Files.createTempDirectory("lqm-link");
        if (json != null) {
            Files.createDirectories(root.resolve(".lqm"));
            Files.writeString(root.resolve(ProjectLink.FILE), json);
        }
        return root;
    }

    @Test
    public void readsTheLinkWithDefaults() throws Exception {
        ProjectLink.Found found = ProjectLink.find(root("""
                {"server": "http://localhost:8080/", "project": " clientes ", "sso": "http://localhost:8081/realms/liquimanager/"}"""));
        assertNull(found.problem());
        ProjectLink link = found.link();
        assertEquals("http://localhost:8080", link.server());
        assertEquals("clientes", link.project());
        assertEquals("http://localhost:8081/realms/liquimanager", link.sso());
        assertEquals("lqm-intellij", link.clientId());
        assertNull(link.workspace());
        assertEquals("http://localhost:8080/api/v1", link.api().toString());
    }

    @Test
    public void noFileIsNoLinkAndNoProblem() throws Exception {
        ProjectLink.Found found = ProjectLink.find(root(null));
        assertNull(found.link());
        assertNull(found.problem());
    }

    @Test
    public void anIncompleteFileSaysWhatIsMissing() throws Exception {
        ProjectLink.Found found = ProjectLink.find(root("{\"server\": \"http://x\", \"sso\": \"http://sso\"}"));
        assertNull(found.link());
        assertTrue(found.problem(), found.problem().contains("\"project\""));
        assertTrue(ProjectLink.find(root("{not json")).problem().contains("não pôde ser lido"));
    }

    @Test
    public void pkceChallengeIsTheRfcExample() {
        // base64url(SHA-256(verifier)) without padding, computed apart (Python hashlib) for this verifier
        assertEquals("MtA4XxFEVXlVbCwsFJAj0aSKOzMTo7-SKd2ZPXiHw44", OidcLogin.challenge("dBjftJeZ4CVP-mJ92K9bW0aFpsJ1vBwOMR2Hc1Cm3gk"));
    }
}

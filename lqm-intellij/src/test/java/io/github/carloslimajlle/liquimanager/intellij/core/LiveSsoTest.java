package io.github.carloslimajlle.liquimanager.intellij.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * The sign-in against a real Keycloak, the local one of deploy/ (realm liquimanager, client lqm-intellij), with a scripted
 * browser in place of the developer's. Skipped when that Keycloak is not running.
 */
public class LiveSsoTest {

    static final String SSO = System.getProperty("lqm.liveSso", "http://localhost:8081/realms/liquimanager");
    static final String SERVER = System.getProperty("lqm.liveServer", "http://localhost:8080");
    static final String USER = "admin.lqm";
    static final String PASSWORD = "lqm-dev-2026"; // the local realm's development password (deploy/keycloak/README.md)

    @BeforeClass
    public static void keycloakIsUp() {
        Assume.assumeTrue("Keycloak local fora do ar", reachable(SSO + "/.well-known/openid-configuration"));
    }

    /** Signs in as {@link #USER} the way the developer would, the browser played by an HTTP client with cookies. */
    static OidcLogin.Tokens signIn() throws Exception {
        // Keycloak marks its session cookie Secure; a real browser sends it to http://localhost anyway (a secure context), the JDK's
        // cookie handler does not. So the scripted browser keeps its cookies by hand.
        java.util.Map<String, String> cookies = new java.util.LinkedHashMap<>();
        HttpClient browser = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(5)).build();
        return new OidcLogin().login(SSO, ProjectLink.DEFAULT_CLIENT, authorize -> {
            try {
                HttpResponse<String> login = browser.send(withCookies(HttpRequest.newBuilder(authorize), cookies).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                keep(login, cookies);
                Matcher action = Pattern.compile("action=\"([^\"]+)\"").matcher(login.body());
                if (!action.find()) {
                    fail("a página de login do Keycloak não tem formulário: " + login.statusCode());
                }
                String form = "username=" + URLEncoder.encode(USER, StandardCharsets.UTF_8)
                        + "&password=" + URLEncoder.encode(PASSWORD, StandardCharsets.UTF_8) + "&credentialId=";
                HttpResponse<String> posted = browser.send(withCookies(HttpRequest.newBuilder(URI.create(action.group(1).replace("&amp;", "&"))), cookies)
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
                String back = posted.headers().firstValue("Location").orElseThrow(() -> new AssertionError("sem redirect: " + posted.statusCode()));
                assertTrue(back, back.startsWith("http://127.0.0.1:"));
                browser.send(HttpRequest.newBuilder(URI.create(back)).GET().build(), HttpResponse.BodyHandlers.ofString());
            } catch (IOException | InterruptedException e) {
                throw new AssertionError(e);
            }
        }, () -> false);
    }

    private static HttpRequest.Builder withCookies(HttpRequest.Builder request, java.util.Map<String, String> cookies) {
        if (!cookies.isEmpty()) {
            request.header("Cookie", String.join("; ", cookies.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).toList()));
        }
        return request;
    }

    private static void keep(HttpResponse<?> response, java.util.Map<String, String> cookies) {
        for (String header : response.headers().allValues("Set-Cookie")) {
            String pair = header.split(";", 2)[0];
            int eq = pair.indexOf('=');
            if (eq > 0) {
                cookies.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
            }
        }
    }

    @Test
    public void signsInThroughTheBrowserAndRefreshes() throws Exception {
        OidcLogin.Tokens tokens = signIn();
        assertNotNull(tokens.accessToken());
        assertNotNull("sem refresh token o desenvolvedor entraria de novo a cada 15 minutos", tokens.refreshToken());
        assertEquals(USER, tokens.username());
        assertTrue(tokens.fresh());
        assertTrue("o token precisa levar a audiência da API", String.valueOf(OidcLogin.claim(tokens.accessToken(), "aud")).contains("lqm-api")
                || tokens.accessToken().contains("bHFtLWFwa")); // aud may be an array: checked again by the API call below

        OidcLogin.Tokens refreshed = new OidcLogin().refresh(SSO, ProjectLink.DEFAULT_CLIENT, tokens.refreshToken());
        assertNotNull(refreshed.accessToken());
        assertNotEquals(tokens.accessToken(), refreshed.accessToken());
        assertEquals(USER, refreshed.username());
    }

    @Test
    public void theApiAcceptsTheDevelopersToken() throws Exception {
        Assume.assumeTrue("API local fora do ar", reachable(SERVER + "/actuator/health"));
        OidcLogin.Tokens tokens = signIn();
        LqmApi api = new LqmApi(new ProjectLink(SERVER, "projeto-que-nao-existe", SSO, null, null), tokens::accessToken);
        assertTrue(api.projectId().isEmpty());
        api.pending(); // 200 with the developer's token

        LqmApi anonymous = new LqmApi(new ProjectLink(SERVER, "x", SSO, null, null), () -> null);
        try {
            anonymous.pending();
            fail("sem token não pode responder");
        } catch (LqmApi.ApiException e) {
            assertTrue(e.needsLogin());
        }
    }

    static boolean reachable(String url) {
        try {
            HttpResponse<Void> response = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()
                    .send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3)).GET().build(), HttpResponse.BodyHandlers.discarding());
            return response.statusCode() == 200;
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }
}

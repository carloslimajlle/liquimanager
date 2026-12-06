package io.github.carloslimajlle.liquimanager.intellij.core;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

/**
 * Signing in as a native app (RFC 8252): Authorization Code with PKCE through the system browser, back to a port the plugin
 * opens on 127.0.0.1 for the length of the sign-in. No secret, no password typed into the IDE: the developer signs in on the
 * company's SSO page, with whatever second factor it asks.
 */
public final class OidcLogin {

    /** What a sign-in or a refresh gives. {@code refreshToken} may be null when the issuer gives none. */
    public record Tokens(String accessToken, String refreshToken, Instant expiresAt, String username) {

        /** Whether the access token still has a minute in it. */
        public boolean fresh() {
            return accessToken != null && expiresAt != null && Instant.now().plusSeconds(60).isBefore(expiresAt);
        }
    }

    /** Thrown when the issuer answers no: a refused sign-in, an expired refresh token. */
    public static final class LoginException extends Exception {
        public LoginException(String message) {
            super(message);
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Duration WAIT = Duration.ofMinutes(5);

    private final HttpClient http;

    public OidcLogin(HttpClient http) {
        this.http = http;
    }

    public OidcLogin() {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build());
    }

    /**
     * Signs in: opens a port on 127.0.0.1, hands the authorization address to {@code browser} (the IDE opens it), waits for the SSO
     * to send the browser back with a code, and trades the code for tokens. Gives up after five minutes or when {@code cancelled}.
     */
    public Tokens login(String issuer, String clientId, Consumer<URI> browser, BooleanSupplier cancelled)
            throws IOException, LoginException, InterruptedException {
        JsonNode discovery = discover(issuer);
        String verifier = random(48);
        String state = random(16);
        CompletableFuture<Map<String, String>> answer = new CompletableFuture<>();

        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/callback", exchange -> {
            Map<String, String> query = query(exchange.getRequestURI().getRawQuery());
            boolean ok = state.equals(query.get("state")) && query.containsKey("code");
            String page = ok
                    ? "<h2>LiquiManager</h2><p>Login concluído. Pode fechar esta aba e voltar ao IntelliJ.</p>"
                    : "<h2>LiquiManager</h2><p>O login não foi concluído: " + escape(query.getOrDefault("error_description",
                            query.getOrDefault("error", "resposta inesperada"))) + "</p>";
            byte[] bytes = ("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>LiquiManager</title></head><body style=\"font-family:sans-serif\">"
                    + page + "</body></html>").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
            // Only the answer to OUR request counts; a stray request to the port (a favicon, a scanner) does not end the wait.
            if (query.containsKey("state")) {
                answer.complete(query);
            }
        });
        server.start();
        try {
            String redirect = "http://127.0.0.1:" + server.getAddress().getPort() + "/callback";
            URI authorize = URI.create(discovery.path("authorization_endpoint").asText() + "?" + form(Map.of(
                    "client_id", clientId,
                    "redirect_uri", redirect,
                    "response_type", "code",
                    "scope", "openid profile",
                    "state", state,
                    "code_challenge", challenge(verifier),
                    "code_challenge_method", "S256")));
            browser.accept(authorize);

            Map<String, String> query = await(answer, cancelled);
            if (!state.equals(query.get("state"))) {
                throw new LoginException("a resposta do SSO não corresponde a este login");
            }
            if (!query.containsKey("code")) {
                throw new LoginException("o SSO recusou o login: " + query.getOrDefault("error_description", query.getOrDefault("error", "?")));
            }
            Map<String, String> body = new LinkedHashMap<>();
            body.put("grant_type", "authorization_code");
            body.put("code", query.get("code"));
            body.put("redirect_uri", redirect);
            body.put("client_id", clientId);
            body.put("code_verifier", verifier);
            return token(discovery.path("token_endpoint").asText(), body);
        } finally {
            server.stop(0);
        }
    }

    /** A new access token from a refresh token. A refusal means the developer has to sign in again. */
    public Tokens refresh(String issuer, String clientId, String refreshToken) throws IOException, LoginException, InterruptedException {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("grant_type", "refresh_token");
        body.put("refresh_token", refreshToken);
        body.put("client_id", clientId);
        Tokens tokens = token(discover(issuer).path("token_endpoint").asText(), body);
        // Some issuers do not rotate the refresh token: keep the one that still works.
        return tokens.refreshToken() == null ? new Tokens(tokens.accessToken(), refreshToken, tokens.expiresAt(), tokens.username()) : tokens;
    }

    /** Ends the session at the issuer too, so the refresh token stops working everywhere. Best effort. */
    public void logout(String issuer, String clientId, String refreshToken) {
        try {
            String endpoint = discover(issuer).path("end_session_endpoint").asText(null);
            if (endpoint == null || refreshToken == null) {
                return;
            }
            post(endpoint, Map.of("client_id", clientId, "refresh_token", refreshToken));
        } catch (IOException | RuntimeException e) {
            // Forgetting the tokens locally is what matters; the issuer's session expires on its own.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private Tokens token(String endpoint, Map<String, String> body) throws IOException, LoginException, InterruptedException {
        HttpResponse<String> response = post(endpoint, body);
        JsonNode json = JSON.readTree(response.body());
        if (response.statusCode() != 200) {
            throw new LoginException(json.path("error_description").asText(json.path("error").asText("HTTP " + response.statusCode())));
        }
        String access = json.path("access_token").asText(null);
        String refresh = json.path("refresh_token").asText(null);
        Instant expires = Instant.now().plusSeconds(json.path("expires_in").asLong(300));
        return new Tokens(access, refresh, expires, claim(access, "preferred_username"));
    }

    private HttpResponse<String> post(String endpoint, Map<String, String> body) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form(body)))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode discover(String issuer) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(issuer + "/.well-known/openid-configuration"))
                .timeout(Duration.ofSeconds(10)).GET().build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("o SSO em " + issuer + " não respondeu (HTTP " + response.statusCode() + ")");
        }
        return JSON.readTree(response.body());
    }

    private static Map<String, String> await(CompletableFuture<Map<String, String>> answer, BooleanSupplier cancelled)
            throws LoginException, InterruptedException {
        Instant deadline = Instant.now().plus(WAIT);
        while (Instant.now().isBefore(deadline)) {
            if (cancelled.getAsBoolean()) {
                throw new LoginException("login cancelado");
            }
            try {
                return answer.get(250, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                // keep waiting
            } catch (ExecutionException e) {
                throw new LoginException(e.getCause().getMessage());
            }
        }
        throw new LoginException("o login não foi concluído em 5 minutos");
    }

    /** A claim of a JWT, read without checking the signature: only to show who is signed in, never to decide anything. */
    public static String claim(String jwt, String name) {
        if (jwt == null) {
            return null;
        }
        String[] parts = jwt.split("\\.");
        if (parts.length < 2) {
            return null;
        }
        try {
            JsonNode payload = JSON.readTree(Base64.getUrlDecoder().decode(parts[1]));
            return payload.path(name).asText(null);
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }

    static String challenge(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String random(int bytes) {
        byte[] buffer = new byte[bytes];
        RANDOM.nextBytes(buffer);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buffer);
    }

    static Map<String, String> query(String raw) {
        Map<String, String> out = new HashMap<>();
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            String key = URLDecoder.decode(eq < 0 ? pair : pair.substring(0, eq), StandardCharsets.UTF_8);
            String value = eq < 0 ? "" : URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
            out.put(key, value);
        }
        return out;
    }

    private static String form(Map<String, String> values) {
        StringBuilder out = new StringBuilder();
        values.forEach((k, v) -> {
            if (!out.isEmpty()) {
                out.append('&');
            }
            out.append(URLEncoder.encode(k, StandardCharsets.UTF_8)).append('=').append(URLEncoder.encode(v, StandardCharsets.UTF_8));
        });
        return out.toString();
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}

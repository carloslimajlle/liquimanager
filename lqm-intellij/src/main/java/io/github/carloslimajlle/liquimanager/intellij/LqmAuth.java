package io.github.carloslimajlle.liquimanager.intellij;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import com.intellij.credentialStore.CredentialAttributes;
import com.intellij.credentialStore.CredentialAttributesKt;
import com.intellij.credentialStore.Credentials;
import com.intellij.ide.BrowserUtil;
import com.intellij.ide.passwordSafe.PasswordSafe;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.ProgressIndicator;

import io.github.carloslimajlle.liquimanager.intellij.core.OidcLogin;
import io.github.carloslimajlle.liquimanager.intellij.core.ProjectLink;

/**
 * The developer's session with each SSO. The refresh token lives in the IDE's Password Safe (the OS keychain), the access token only
 * in memory. One sign-in per issuer: every project linked to the same LiquiManager shares it.
 */
@Service(Service.Level.APP)
public final class LqmAuth {

    /** Told when somebody signs in or out, so editors and the tool window can ask again. */
    public interface Listener {
        void changed();
    }

    private static final Logger LOG = Logger.getInstance(LqmAuth.class);

    /** What the Password Safe holds for a link, read once off the UI thread: the safe may be the OS keychain, which is slow. */
    private record Stored(String username, String refreshToken) {
    }

    private static final Stored NOTHING = new Stored(null, null);

    private final OidcLogin oidc = new OidcLogin();
    private final Map<String, OidcLogin.Tokens> sessions = new ConcurrentHashMap<>();
    private final Map<String, Stored> stored = new ConcurrentHashMap<>();
    private final java.util.Set<String> reading = ConcurrentHashMap.newKeySet();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    public static LqmAuth get() {
        return ApplicationManager.getApplication().getService(LqmAuth.class);
    }

    public void addListener(Listener listener) {
        listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    /** Signs in through the browser. Blocks until the SSO answers: call it from a background task. */
    public String login(ProjectLink link, ProgressIndicator indicator) throws IOException, OidcLogin.LoginException, InterruptedException {
        LOG.info("LiquiManager: login em " + link.sso() + " (client " + link.clientId() + "), abrindo o navegador");
        OidcLogin.Tokens tokens;
        try {
            tokens = oidc.login(link.sso(), link.clientId(), uri -> BrowserUtil.browse(uri), indicator::isCanceled);
        } catch (IOException | OidcLogin.LoginException | RuntimeException e) {
            LOG.warn("LiquiManager: o login falhou: " + e.getMessage(), e);
            throw e;
        }
        LOG.info("LiquiManager: conectado como " + tokens.username());
        remember(link, tokens);
        fire();
        return tokens.username();
    }

    public void logout(ProjectLink link) {
        OidcLogin.Tokens tokens = sessions.remove(link.credentialKey());
        String refresh = tokens != null ? tokens.refreshToken() : storedRefresh(link);
        PasswordSafe.getInstance().set(attributes(link), null);
        stored.put(link.credentialKey(), NOTHING);
        oidc.logout(link.sso(), link.clientId(), refresh);
        fire();
    }

    /**
     * A valid access token, refreshed when it is about to expire; null when the developer is not signed in or the SSO no longer
     * accepts the refresh token (the session ended, the password changed). Does network I/O: never on the UI thread.
     */
    public String accessToken(ProjectLink link) throws IOException {
        OidcLogin.Tokens tokens = sessions.get(link.credentialKey());
        if (tokens != null && tokens.fresh()) {
            return tokens.accessToken();
        }
        String refresh = tokens != null ? tokens.refreshToken() : storedRefresh(link);
        if (refresh == null) {
            return null;
        }
        try {
            OidcLogin.Tokens renewed = oidc.refresh(link.sso(), link.clientId(), refresh);
            remember(link, renewed);
            return renewed.accessToken();
        } catch (OidcLogin.LoginException e) {
            // The SSO said no: forget it, so the editor asks to sign in instead of failing on every keystroke.
            LOG.info("LiquiManager: o SSO recusou o refresh token (" + e.getMessage() + "); é preciso entrar de novo");
            sessions.remove(link.credentialKey());
            PasswordSafe.getInstance().set(attributes(link), null);
            stored.put(link.credentialKey(), NOTHING);
            fire();
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrompido", e);
        }
    }

    /** Who is signed in, as far as this session knows; null when nobody (or the Password Safe has not been read yet). */
    public String username(ProjectLink link) {
        OidcLogin.Tokens tokens = sessions.get(link.credentialKey());
        if (tokens != null) {
            return tokens.username();
        }
        return storedOf(link).username();
    }

    /**
     * Whether there is a session to use, without touching the network. On the UI thread it answers from what was already read
     * and reads the Password Safe in the background, telling the listeners when it knows.
     */
    public boolean signedIn(ProjectLink link) {
        return sessions.containsKey(link.credentialKey()) || storedOf(link).refreshToken() != null;
    }

    private Stored storedOf(ProjectLink link) {
        Stored known = stored.get(link.credentialKey());
        if (known != null) {
            return known;
        }
        if (ApplicationManager.getApplication().isDispatchThread() || ApplicationManager.getApplication().isReadAccessAllowed()) {
            // The UI thread and read actions (editor banners, highlighting) must not wait for the OS keychain.
            if (reading.add(link.credentialKey())) {
                ApplicationManager.getApplication().executeOnPooledThread(() -> {
                    try {
                        read(link);
                    } catch (RuntimeException e) {
                        LOG.warn("LiquiManager: não foi possível ler o Password Safe: " + e.getMessage(), e);
                        stored.put(link.credentialKey(), NOTHING);
                    } finally {
                        reading.remove(link.credentialKey());
                    }
                    fire();
                });
            }
            return NOTHING;
        }
        return read(link);
    }

    private Stored read(ProjectLink link) {
        Credentials credentials = PasswordSafe.getInstance().get(attributes(link));
        Stored value = credentials == null || credentials.getPasswordAsString() == null ? NOTHING
                : new Stored(credentials.getUserName(), credentials.getPasswordAsString());
        stored.put(link.credentialKey(), value);
        return value;
    }

    private void remember(ProjectLink link, OidcLogin.Tokens tokens) {
        sessions.put(link.credentialKey(), tokens);
        if (tokens.refreshToken() != null) {
            PasswordSafe.getInstance().set(attributes(link), new Credentials(tokens.username(), tokens.refreshToken()));
            stored.put(link.credentialKey(), new Stored(tokens.username(), tokens.refreshToken()));
        }
    }

    private String storedRefresh(ProjectLink link) {
        Stored known = stored.get(link.credentialKey());
        return known != null ? known.refreshToken() : read(link).refreshToken();
    }

    private static CredentialAttributes attributes(ProjectLink link) {
        return new CredentialAttributes(CredentialAttributesKt.generateServiceName("LiquiManager", link.credentialKey()));
    }

    private void fire() {
        for (Listener listener : listeners) {
            listener.changed();
        }
    }
}

package io.github.carloslimajlle.liquimanager.intellij;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.ui.EditorNotifications;

import io.github.carloslimajlle.liquimanager.client.EffectivePolicies;
import io.github.carloslimajlle.liquimanager.intellij.core.LqmApi;
import io.github.carloslimajlle.liquimanager.intellij.core.ProjectLink;

/**
 * This project's LiquiManager, when {@code .lqm/project.json} links it to one: the API as the signed-in developer, with short caches
 * so typing in a changelog does not call the server on every keystroke.
 */
@Service(Service.Level.PROJECT)
public final class LqmRemote implements Disposable {

    /** What the editor can say about the link right now. */
    public enum Status { NOT_LINKED, BROKEN_LINK, SIGNED_OUT, CONNECTED, UNREACHABLE, NO_PROJECT }

    private static final Logger LOG = Logger.getInstance(LqmRemote.class);

    private static final Duration POLICY_TTL = Duration.ofMinutes(2);
    private static final Duration PROJECT_TTL = Duration.ofMinutes(10);

    private record Cached<T>(T value, Instant at) {
        boolean fresh(Duration ttl) {
            return at.plus(ttl).isAfter(Instant.now());
        }
    }

    private final Project project;
    private final Map<String, Cached<EffectivePolicies>> policies = new ConcurrentHashMap<>();
    private volatile Cached<Optional<UUID>> projectId;
    private volatile String lastProblem;
    private final LqmAuth.Listener onSession = this::sessionChanged;

    public LqmRemote(Project project) {
        this.project = project;
        LqmAuth.get().addListener(onSession);
    }

    @Override
    public void dispose() {
        LqmAuth auth = LqmAuth.get();
        if (auth != null) {
            // While the plugin is being unloaded the application service may already be gone.
            auth.removeListener(onSession);
        }
    }

    /** Signed in or out, or the Password Safe was read: ask the server again and redraw the editors. */
    private void sessionChanged() {
        forget();
        ApplicationManager.getApplication().invokeLater(() -> {
            if (!project.isDisposed()) {
                DaemonCodeAnalyzer.getInstance(project).restart();
                EditorNotifications.getInstance(project).updateAllNotifications();
            }
        });
    }

    public static LqmRemote of(Project project) {
        return project.getService(LqmRemote.class);
    }

    public ProjectLink.Found found() {
        String base = project.getBasePath();
        return ProjectLink.find(base == null ? null : Path.of(base));
    }

    /** The link, when the project has a valid one. */
    public Optional<ProjectLink> link() {
        return Optional.ofNullable(found().link());
    }

    /** The API, when the project is linked and the developer signed in; empty otherwise. */
    public Optional<LqmApi> api() {
        return link().filter(l -> LqmAuth.get().signedIn(l)).map(l -> new LqmApi(l, () -> LqmAuth.get().accessToken(l)));
    }

    /** The project's id in LiquiManager, cached; empty when it does not exist there or the developer cannot see it. */
    public Optional<UUID> projectId(LqmApi api) throws IOException {
        Cached<Optional<UUID>> cached = projectId;
        if (cached != null && cached.fresh(PROJECT_TTL)) {
            return cached.value();
        }
        Optional<UUID> id = api.projectId();
        projectId = new Cached<>(id, Instant.now());
        return id;
    }

    /** The project's package from the server, cached for two minutes per environment; empty when it cannot be had now. */
    public Optional<EffectivePolicies> policies(String env) {
        Cached<EffectivePolicies> cached = policies.get(env);
        if (cached != null && cached.fresh(POLICY_TTL)) {
            return Optional.of(cached.value());
        }
        Optional<LqmApi> api = api();
        if (api.isEmpty()) {
            return Optional.empty();
        }
        try {
            Optional<UUID> id = projectId(api.get());
            if (id.isEmpty()) {
                lastProblem = "o projeto \"" + api.get().link().project() + "\" não existe no LiquiManager, ou você não tem acesso a ele";
                return Optional.empty();
            }
            EffectivePolicies fetched = api.get().policies(id.get(), env);
            policies.put(env, new Cached<>(fetched, Instant.now()));
            lastProblem = null;
            return Optional.of(fetched);
        } catch (IOException e) {
            lastProblem = e.getMessage();
            LOG.debug("LiquiManager: pacote do projeto indisponível: " + e.getMessage());
            // Fail-open, as the pipeline's collector: the last package known keeps judging while the server is away.
            return cached == null ? Optional.empty() : Optional.of(cached.value());
        }
    }

    /** Where the changesets are, per environment; empty when that cannot be asked now (and {@link #lastProblem} says why). */
    public Optional<LqmApi.States> states(List<LqmApi.ChangesetRef> changesets) {
        if (changesets.isEmpty()) {
            return Optional.empty();
        }
        Optional<LqmApi> api = api();
        if (api.isEmpty()) {
            return Optional.empty();
        }
        try {
            Optional<UUID> id = projectId(api.get());
            if (id.isEmpty()) {
                return Optional.empty();
            }
            LqmApi.States states = api.get().states(id.get(), changesets);
            lastProblem = null;
            return Optional.of(states);
        } catch (IOException e) {
            lastProblem = e.getMessage();
            LOG.debug("LiquiManager: estados dos changesets indisponíveis: " + e.getMessage());
            return Optional.empty();
        }
    }

    /** The last thing that went wrong talking to the server, or null. */
    public String lastProblem() {
        return lastProblem;
    }

    public Status status() {
        ProjectLink.Found found = found();
        if (found.problem() != null) {
            return Status.BROKEN_LINK;
        }
        if (found.link() == null) {
            return Status.NOT_LINKED;
        }
        return LqmAuth.get().signedIn(found.link()) ? Status.CONNECTED : Status.SIGNED_OUT;
    }

    /** Drops the caches: after a sign-in or out, and when the developer asks for a refresh. */
    public void forget() {
        policies.clear();
        projectId = null;
        lastProblem = null;
    }
}

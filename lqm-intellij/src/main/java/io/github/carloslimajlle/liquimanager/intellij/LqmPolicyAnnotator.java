package io.github.carloslimajlle.liquimanager.intellij;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import com.intellij.lang.annotation.AnnotationHolder;
import com.intellij.lang.annotation.ExternalAnnotator;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.xml.util.XmlStringUtil;

import io.github.carloslimajlle.liquimanager.intellij.core.ChangelogEvaluator;
import io.github.carloslimajlle.liquimanager.intellij.core.ChangelogFormat;
import io.github.carloslimajlle.liquimanager.intellij.core.ChangesetLocator;
import io.github.carloslimajlle.liquimanager.intellij.core.LqmApi;
import io.github.carloslimajlle.liquimanager.intellij.core.PolicySource;
import io.github.carloslimajlle.liquimanager.intellij.core.StateText;
import io.github.carloslimajlle.liquimanager.policy.Severity;

/**
 * Underlines, in the editor, what the LiquiManager policies say about the changelog being written.
 *
 * <p>An external annotator because the work is slow by editor standards (Liquibase parses the changelog and generates
 * SQL): IntelliJ calls {@link #collectInformation} under a read action, {@link #doAnnotate} on a background thread
 * once typing pauses, and {@link #apply} with the result. Only the first step touches the PSI.
 */
public final class LqmPolicyAnnotator
        extends ExternalAnnotator<LqmPolicyAnnotator.Input, LqmPolicyAnnotator.Result> implements DumbAware {

    private static final Logger LOG = Logger.getInstance(LqmPolicyAnnotator.class);

    /** What the background step needs, copied out of the PSI and the settings. */
    record Input(ChangelogFormat format, String text, String path, List<Path> roots, Path projectRoot,
                 LqmSettings.Values settings, Project project) {
    }

    /**
     * @param states      where this file's changesets are, per environment; null when the project is not linked to a LiquiManager,
     *                    the developer is not signed in, or the server could not be asked
     * @param remoteIssue why the server could not be asked, when it is linked and signed in; null otherwise
     */
    record Result(Input input, PolicySource.Loaded policies, ChangelogEvaluator.Evaluation evaluation,
                  @Nullable LqmApi.States states, @Nullable String remoteIssue) {

        Result(Input input, PolicySource.Loaded policies, ChangelogEvaluator.Evaluation evaluation) {
            this(input, policies, evaluation, null, null);
        }
    }

    @Override
    public @Nullable Input collectInformation(@NotNull PsiFile file, @NotNull Editor editor, boolean hasErrors) {
        // hasErrors is not a reason to skip: IntelliJ flags the dbchangelog namespace as an unregistered URI in most
        // projects, and the file is still a changelog Liquibase reads fine.
        return collectInformation(file);
    }

    @Override
    public @Nullable Input collectInformation(@NotNull PsiFile file) {
        VirtualFile virtualFile = file.getViewProvider().getVirtualFile();
        String text = file.getViewProvider().getContents().toString();
        Optional<ChangelogFormat> format = ChangelogFormat.detect(virtualFile.getName(), text);
        if (format.isEmpty()) {
            return null;
        }
        Project project = file.getProject();
        ProjectFileIndex index = ProjectFileIndex.getInstance(project);
        VirtualFile sourceRoot = index.getSourceRootForFile(virtualFile);
        VirtualFile base = sourceRoot != null ? sourceRoot : virtualFile.getParent();
        String relative = base == null ? null : VfsUtilCore.getRelativePath(virtualFile, base, '/');
        String path = relative != null ? relative : virtualFile.getName();

        // Includes are read from disk, so only roots that are directories on disk count.
        List<Path> roots = new ArrayList<>();
        addIfOnDisk(roots, relative != null ? base : null);
        // The other roots of the module share its classpath: an include written relative to the classpath may point
        // at any of them.
        Module module = index.getModuleForFile(virtualFile);
        if (module != null) {
            for (VirtualFile root : ModuleRootManager.getInstance(module).getSourceRoots(false)) {
                if (!root.equals(base)) {
                    addIfOnDisk(roots, root);
                }
            }
        }
        String basePath = project.getBasePath();
        return new Input(format.get(), text, path, roots, basePath == null ? null : Path.of(basePath),
                LqmSettings.of(project).snapshot(), project);
    }

    private static void addIfOnDisk(List<Path> roots, @Nullable VirtualFile directory) {
        if (directory == null) {
            return;
        }
        // getNioPath answers null for a file system with no disk behind it; toNioPath would throw.
        Path onDisk = directory.getFileSystem().getNioPath(directory);
        if (onDisk != null && !roots.contains(onDisk)) {
            roots.add(onDisk);
        }
    }

    @Override
    public @Nullable Result doAnnotate(Input input) {
        if (input == null) {
            return null;
        }
        String broken = LqmInstall.problem();
        if (broken != null) {
            // Nothing below may run: it would load the classes that are missing.
            return new Result(input, new PolicySource.Loaded(null, "", null),
                    new ChangelogEvaluator.Evaluation(List.of(), 0, null, broken));
        }
        LqmRemote remote = input.project().isDisposed() ? null : LqmRemote.of(input.project());
        boolean connected = remote != null && remote.status() == LqmRemote.Status.CONNECTED;
        String env = environment(input.settings());

        // Signed in: the project's own package, as the pipeline gets it. Otherwise (or when the server is away and nothing is
        // cached yet) the project file or the default package.
        PolicySource.Loaded policies = connected
                ? remote.policies(env)
                        .map(p -> new PolicySource.Loaded(p, "LiquiManager, projeto " + remote.link().map(l -> l.project()).orElse("?"), null))
                        .orElseGet(() -> PolicySource.load(input.projectRoot(), input.settings().production))
                : PolicySource.load(input.projectRoot(), input.settings().production);
        ChangelogEvaluator.Evaluation evaluation = ChangelogEvaluator.evaluate(new ChangelogEvaluator.Request(
                input.text(), input.path(), input.roots(), input.settings().dialect, input.settings().environment,
                input.settings().production, policies.policies()));
        LOG.debug("LiquiManager: avaliado " + input.path() + " (" + (remote == null ? "projeto fechado" : remote.status())
                + ", pacote " + policies.origin() + "): " + evaluation.items().size() + " achado(s)"
                + (evaluation.failed() ? ", erro: " + evaluation.error() : ""));
        if (!connected || evaluation.failed()) {
            return new Result(input, policies, evaluation);
        }
        LqmApi.States states = remote.states(evaluation.own()).orElse(null);
        LOG.debug("LiquiManager: estados de " + evaluation.own().size() + " changeset(s) "
                + (states == null ? "indisponíveis: " + remote.lastProblem() : "recebidos"));
        return new Result(input, policies, evaluation, states, states == null ? remote.lastProblem() : null);
    }

    @Override
    public void apply(@NotNull PsiFile file, Result result, @NotNull AnnotationHolder holder) {
        if (result == null) {
            return;
        }
        // The buffer may have moved on while the background step ran: positions are looked up in the text as it is now.
        String text = file.getViewProvider().getContents().toString();
        String environment = environment(result.input().settings());

        if (result.policies().problem() != null) {
            annotate(holder, text, HighlightSeverity.WEAK_WARNING, "LiquiManager: " + result.policies().problem(),
                    ChangesetLocator.firstLine(text), null);
        }
        ChangelogEvaluator.Evaluation evaluation = result.evaluation();
        if (result.remoteIssue() != null) {
            annotate(holder, text, HighlightSeverity.WEAK_WARNING, "LiquiManager: " + result.remoteIssue(),
                    ChangesetLocator.firstLine(text), null);
        }
        if (evaluation.failed()) {
            // Always shown: what Liquibase cannot read here, the pipeline cannot read either.
            annotate(holder, text, HighlightSeverity.WEAK_WARNING,
                    "LiquiManager não avaliou este changelog: " + evaluation.error(), ChangesetLocator.firstLine(text), null);
            return;
        }
        String footer = "Pacote: " + result.policies().policies().name() + " (" + result.policies().origin() + ")"
                + " · ambiente " + environment + " · bloqueia a partir de "
                + Severity.label(result.policies().policies().blockThreshold());
        for (ChangelogEvaluator.Item item : evaluation.items()) {
            ChangesetLocator.Span span = item.changesetId() == null ? ChangesetLocator.firstLine(text)
                    : ChangesetLocator.locate(result.input().format(), text, item.changesetId(), item.changesetAuthor())
                            .orElse(ChangesetLocator.firstLine(text));
            annotate(holder, text, severityOf(item.level()), item.describe(environment), span,
                    tooltip(item, othersOnTheSameChangeset(item, evaluation.items()), environment, footer));
        }
        if (result.states() != null) {
            annotateStates(holder, text, result.input().format(), result.states());
        }
    }

    /**
     * Where each changeset is: a mark in the gutter, and an error when the text in the editor is not the one that ran somewhere
     * (Liquibase refuses the next update with a checksum validation error, in that environment's pipeline).
     */
    private static void annotateStates(AnnotationHolder holder, String text, ChangelogFormat format, LqmApi.States states) {
        for (LqmApi.ChangesetState state : states.changesets()) {
            Optional<ChangesetLocator.Span> found = ChangesetLocator.locate(format, text, state.id(), state.author());
            if (found.isEmpty()) {
                continue;
            }
            ChangesetLocator.Span span = found.get();
            int start = Math.max(0, Math.min(span.start(), text.length()));
            int end = Math.max(start, Math.min(span.end(), text.length()));
            String tooltip = StateText.tooltip(state, states.environments(), XmlStringUtil::escapeString);
            if (!StateText.editedIn(state).isEmpty()) {
                holder.newAnnotation(HighlightSeverity.ERROR, StateText.editedMessage(state))
                        .range(new TextRange(start, end)).tooltip(tooltip).create();
            }
            holder.newSilentAnnotation(HighlightSeverity.INFORMATION).range(new TextRange(start, end))
                    .gutterIconRenderer(new LqmStateGutter(StateText.mark(state, states.environments()),
                            tooltip.replace("</b>", "</b><br>" + XmlStringUtil.escapeString(StateText.summary(state, states.environments())) + "<br>")))
                    .create();
        }
    }

    /**
     * IntelliJ hides a warning whose range an error covers, and every finding of a changeset sits on the same line.
     * Without this, a changeset with a blocker would show only the blocker, and the rest would surface one fix at a
     * time. The error's tooltip names them all.
     */
    private static List<ChangelogEvaluator.Item> othersOnTheSameChangeset(ChangelogEvaluator.Item item,
                                                                          List<ChangelogEvaluator.Item> all) {
        if (item.level() != ChangelogEvaluator.Level.BLOCKING) {
            return List.of();
        }
        return all.stream()
                .filter(other -> other != item)
                .filter(other -> Objects.equals(other.changesetId(), item.changesetId())
                        && Objects.equals(other.changesetAuthor(), item.changesetAuthor()))
                .sorted(Comparator.comparingInt(ChangelogEvaluator.Item::severity).reversed())
                .toList();
    }

    @Override
    public @Nullable String getPairedBatchInspectionShortName() {
        return LqmPolicyInspection.SHORT_NAME;
    }

    private static void annotate(AnnotationHolder holder, String text, HighlightSeverity severity, String message,
                                 ChangesetLocator.Span span, @Nullable String tooltip) {
        int start = Math.max(0, Math.min(span.start(), text.length()));
        int end = Math.max(start, Math.min(span.end(), text.length()));
        var builder = holder.newAnnotation(severity, message).range(new TextRange(start, end));
        if (tooltip != null) {
            builder = builder.tooltip(tooltip);
        }
        builder.create();
    }

    private static HighlightSeverity severityOf(ChangelogEvaluator.Level level) {
        return switch (level) {
            case BLOCKING -> HighlightSeverity.ERROR;
            case WARNING -> HighlightSeverity.WARNING;
            case NOTE -> HighlightSeverity.WEAK_WARNING;
        };
    }

    private static String tooltip(ChangelogEvaluator.Item item, List<ChangelogEvaluator.Item> others, String environment,
                                  String footer) {
        StringBuilder html = new StringBuilder("<html><b>LiquiManager · ")
                .append(Severity.label(item.severity())).append(" · ")
                .append(XmlStringUtil.escapeString(item.checkCode())).append("</b><br>")
                .append(XmlStringUtil.escapeString(item.message()));
        if (item.changesetId() != null) {
            html.append("<br>Changeset <code>").append(XmlStringUtil.escapeString(item.changesetId())).append("</code>");
        }
        if (item.level() == ChangelogEvaluator.Level.BLOCKING) {
            html.append("<br><b>A esteira bloqueia o deploy em ").append(XmlStringUtil.escapeString(environment))
                    .append(".</b>");
        }
        if (!others.isEmpty()) {
            html.append("<br><br>Também neste changeset:");
            for (ChangelogEvaluator.Item other : others) {
                html.append("<br>• ").append(Severity.label(other.severity())).append(' ')
                        .append(XmlStringUtil.escapeString(other.checkCode())).append(": ")
                        .append(XmlStringUtil.escapeString(other.message()));
            }
        }
        return html.append("<br><i>").append(XmlStringUtil.escapeString(footer)).append("</i></html>").toString();
    }

    private static String environment(LqmSettings.Values settings) {
        return settings.environment == null || settings.environment.isBlank() ? "DEV" : settings.environment.trim();
    }
}

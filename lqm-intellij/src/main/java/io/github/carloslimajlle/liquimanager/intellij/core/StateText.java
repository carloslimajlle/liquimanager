package io.github.carloslimajlle.liquimanager.intellij.core;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** How the editor words where a changeset is: a line for the gutter, a message when it was edited after it ran. */
public final class StateText {

    /** What the gutter shows for a changeset. */
    /** The gutter mark; EDITED wins over everything, since it is the one that breaks the next deploy. */
    public enum Mark { NOWHERE, SOME, PRODUCTION, FAILED, EDITED }

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm", Locale.ROOT)
            .withZone(ZoneId.systemDefault());

    private StateText() {
    }

    /** {@code DEV ✓ · HML ✓ · PRD —}, every environment of the workspace in its order. */
    public static String summary(LqmApi.ChangesetState state, List<LqmApi.Environment> environments) {
        Map<String, LqmApi.EnvState> by = byEnvironment(state);
        List<String> parts = new ArrayList<>();
        for (LqmApi.Environment env : environments) {
            LqmApi.EnvState s = by.get(env.code());
            parts.add(env.code() + " " + symbol(s));
        }
        return String.join(" · ", parts);
    }

    public static Mark mark(LqmApi.ChangesetState state, List<LqmApi.Environment> environments) {
        boolean failed = false;
        boolean executed = false;
        boolean production = false;
        boolean edited = false;
        Map<String, Boolean> prod = environments.stream().collect(Collectors.toMap(LqmApi.Environment::code, LqmApi.Environment::production, (a, b) -> a));
        for (LqmApi.EnvState s : state.states()) {
            edited |= s.edited();
            if ("FAILED".equals(s.status())) {
                failed = true;
            }
            if ("EXECUTED".equals(s.status())) {
                executed = true;
                production |= prod.getOrDefault(s.environment(), false);
            }
        }
        return edited ? Mark.EDITED : failed ? Mark.FAILED : production ? Mark.PRODUCTION : executed ? Mark.SOME : Mark.NOWHERE;
    }

    /** The environments where the text that ran is not the editor's: empty when nothing was edited after running. */
    public static List<String> editedIn(LqmApi.ChangesetState state) {
        return state.states().stream().filter(LqmApi.EnvState::edited).map(LqmApi.EnvState::environment).toList();
    }

    public static String editedMessage(LqmApi.ChangesetState state) {
        return "LiquiManager · este changeset já rodou em " + String.join(", ", editedIn(state))
                + " e foi alterado depois: o próximo deploy falha na validação do checksum. Não edite um changeset aplicado; crie um novo.";
    }

    /** The gutter's tooltip, in HTML: one line per environment. */
    public static String tooltip(LqmApi.ChangesetState state, List<LqmApi.Environment> environments, Function<String, String> escape) {
        Map<String, LqmApi.EnvState> by = byEnvironment(state);
        StringBuilder html = new StringBuilder("<html><b>LiquiManager · ").append(escape.apply(state.id())).append("</b>");
        for (LqmApi.Environment env : environments) {
            LqmApi.EnvState s = by.get(env.code());
            html.append("<br>").append(escape.apply(env.code())).append(": ").append(escape.apply(describe(s)));
        }
        return html.append("</html>").toString();
    }

    static String describe(LqmApi.EnvState s) {
        if (s == null || s.status() == null) {
            return "ainda não aplicado";
        }
        String what = switch (s.status()) {
            case "EXECUTED" -> "aplicado";
            case "FAILED" -> "falhou";
            case "ROLLED_BACK" -> "desfeito (rollback)";
            default -> s.status().toLowerCase(Locale.ROOT);
        };
        StringBuilder out = new StringBuilder(what);
        if (s.deployedAt() != null) {
            out.append(" em ").append(WHEN.format(s.deployedAt()));
        }
        if (s.connection() != null) {
            out.append(" (").append(s.connection()).append(s.databases() > 1 ? " e mais " + (s.databases() - 1) : "").append(')');
        }
        if (s.edited()) {
            out.append(" — o texto no editor não é o que rodou");
        }
        return out.toString();
    }

    private static String symbol(LqmApi.EnvState s) {
        if (s == null || s.status() == null) {
            return "—";
        }
        return switch (s.status()) {
            case "EXECUTED" -> s.edited() ? "✎" : "✓";
            case "FAILED" -> "✗";
            case "ROLLED_BACK" -> "↺";
            default -> "…";
        };
    }

    private static Map<String, LqmApi.EnvState> byEnvironment(LqmApi.ChangesetState state) {
        return state.states().stream().collect(Collectors.toMap(LqmApi.EnvState::environment, Function.identity(), (a, b) -> a));
    }
}

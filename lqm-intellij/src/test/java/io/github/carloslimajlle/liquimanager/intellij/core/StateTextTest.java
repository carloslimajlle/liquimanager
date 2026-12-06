package io.github.carloslimajlle.liquimanager.intellij.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.time.Instant;
import java.util.List;

import org.junit.Test;

public class StateTextTest {

    private static final List<LqmApi.Environment> ENVS = List.of(
            new LqmApi.Environment("DEV", "Desenvolvimento", false),
            new LqmApi.Environment("HML", "Homologação", false),
            new LqmApi.Environment("PRD", "Produção", true));

    private static LqmApi.EnvState state(String env, String status, boolean edited) {
        return new LqmApi.EnvState(env, status, Instant.parse("2026-12-05T14:30:00Z"), env.toLowerCase() + "-core", "9:abc", edited, 1);
    }

    @Test
    public void everyEnvironmentInItsOrder() {
        LqmApi.ChangesetState cs = new LqmApi.ChangesetState("SUP-1-001", "ana", "db/x.xml",
                List.of(state("HML", "EXECUTED", false), state("DEV", "EXECUTED", false)));
        assertEquals("DEV ✓ · HML ✓ · PRD —", StateText.summary(cs, ENVS));
        assertEquals(StateText.Mark.SOME, StateText.mark(cs, ENVS));
        assertTrue(StateText.editedIn(cs).isEmpty());
        String tooltip = StateText.tooltip(cs, ENVS, s -> s);
        assertTrue(tooltip, tooltip.contains("PRD: ainda não aplicado") && tooltip.contains("DEV: aplicado em") && tooltip.contains("dev-core"));
    }

    @Test
    public void productionFailureAndEdits() {
        assertEquals(StateText.Mark.PRODUCTION, StateText.mark(new LqmApi.ChangesetState("A", "a", "f",
                List.of(state("PRD", "EXECUTED", false))), ENVS));
        assertEquals(StateText.Mark.FAILED, StateText.mark(new LqmApi.ChangesetState("A", "a", "f",
                List.of(state("PRD", "EXECUTED", false), state("HML", "FAILED", false))), ENVS));
        assertEquals(StateText.Mark.NOWHERE, StateText.mark(new LqmApi.ChangesetState("A", "a", "f", List.of()), ENVS));

        LqmApi.ChangesetState edited = new LqmApi.ChangesetState("A", "a", "f",
                List.of(state("DEV", "EXECUTED", true), state("HML", "EXECUTED", true)));
        assertEquals(List.of("DEV", "HML"), StateText.editedIn(edited));
        assertEquals(StateText.Mark.EDITED, StateText.mark(edited, ENVS));
        assertEquals(StateText.Mark.EDITED, StateText.mark(new LqmApi.ChangesetState("A", "a", "f",
                List.of(state("DEV", "EXECUTED", true), state("HML", "FAILED", false))), ENVS));
        assertEquals("DEV ✎ · HML ✎ · PRD —", StateText.summary(edited, ENVS));
        assertTrue(StateText.editedMessage(edited).contains("já rodou em DEV, HML"));
    }
}

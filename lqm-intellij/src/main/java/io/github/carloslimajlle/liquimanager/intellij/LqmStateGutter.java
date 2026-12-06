package io.github.carloslimajlle.liquimanager.intellij;

import java.util.Objects;

import javax.swing.Icon;

import org.jetbrains.annotations.NotNull;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.editor.markup.GutterIconRenderer;
import com.intellij.openapi.project.DumbAware;

import io.github.carloslimajlle.liquimanager.intellij.core.StateText;

/** The mark beside a changeset: where it is, per environment, in the tooltip. */
final class LqmStateGutter extends GutterIconRenderer implements DumbAware {

    private final StateText.Mark mark;
    private final String tooltip;

    LqmStateGutter(StateText.Mark mark, String tooltip) {
        this.mark = mark;
        this.tooltip = tooltip;
    }

    @Override
    public @NotNull Icon getIcon() {
        return switch (mark) {
            case EDITED -> AllIcons.General.Warning;
            case FAILED -> AllIcons.RunConfigurations.TestFailed;
            case PRODUCTION -> AllIcons.General.GreenCheckmark;
            case SOME -> AllIcons.General.InspectionsOKEmpty;
            case NOWHERE -> AllIcons.General.Information;
        };
    }

    @Override
    public String getTooltipText() {
        return tooltip;
    }

    @Override
    public @NotNull Alignment getAlignment() {
        return Alignment.LEFT;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof LqmStateGutter that && mark == that.mark && Objects.equals(tooltip, that.tooltip);
    }

    @Override
    public int hashCode() {
        return Objects.hash(mark, tooltip);
    }
}

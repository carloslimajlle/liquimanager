package io.github.carloslimajlle.liquimanager.intellij;

import org.jetbrains.annotations.NotNull;

import com.intellij.codeInspection.LocalInspectionTool;
import com.intellij.codeInspection.ex.ExternalAnnotatorBatchInspection;

/**
 * The inspection the annotator is paired with. It gives the checks a switch in Settings → Editor → Inspections, and
 * lets Code → Inspect Code run them over the whole project. The work is the annotator's.
 */
public final class LqmPolicyInspection extends LocalInspectionTool implements ExternalAnnotatorBatchInspection {

    public static final String SHORT_NAME = "LiquiManagerPolicies";

    @Override
    public @NotNull String getShortName() {
        return SHORT_NAME;
    }
}

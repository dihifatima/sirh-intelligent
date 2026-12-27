package ma.sirh.backend.search.v2.retrieval;

import static org.assertj.core.api.Assertions.*;
import static ma.sirh.backend.search.v2.retrieval.Plans.condition;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

class SqlPlanCompilerTest {
    SqlPlanCompiler compiler = new SqlPlanCompiler();
    LocalDate day = LocalDate.of(2026, 1, 1);
    SqlRetrievalRequest request = SqlRetrievalRequest.defaults(day);

    @Test void compileLePlanComplet() {
        var compiled = compiler.compile(Plans.ready(), request);
        assertThat(compiled.deferredToSemantic()).isFalse();
        assertThat(compiled.mainQuerySql()).contains("reliable_facts", "dur_0", "sa_0_st", "cv_certifications");
        assertThat(compiled.atomBindings()).hasSize(8);
        assertThat(compiled.durationCteIndices()).containsKey("r4");
    }

    @ParameterizedTest @ValueSource(strings = {"gt", "lte", "lt"})
    void comparateursDeDuree(String comparison) {
        var plan = Plans.with(p -> condition(p, 3).put("comparison", comparison)
                .put("subject_skill_key", "java"));
        assertThat(compiler.compile(plan, request).mainQuerySql()).contains("SKILL_TIME_UNPROVEN");
    }

    @Test void variantesDeConditions() {
        var plan = Plans.with(p -> {
            condition(p, 0).putNull("city_key");
            condition(p, 0).put("country_key", "raw:x");
            condition(p, 1).put("match_mode", "practical_capability").put("role_family", "dev")
                    .putArray("allowed_role_signals").add("s");
            condition(p, 2).put("allow_declared", true).put("version_constraint", "17");
            condition(p, 4).put("cefr_comparison", "eq");
            condition(p, 5).put("field_text", "info_%");
        });
        assertThat(compiler.compile(plan, request).mainQuerySql())
                .contains("ROLE_SIGNAL_ONLY", "VERSION_VERIFICATION_REQUIRED", "EDUCATION_REVIEW");
    }

    @Test void competenceExclueSenioriteEtLanguesSansCefr() {
        var exclude = Plans.with(p -> {
            ((com.fasterxml.jackson.databind.node.ObjectNode) p.at("/atoms/2")).put("polarity", "exclude");
            condition(p, 4).putNull("cefr_level");
            condition(p, 4).put("descriptive_level", "courant");
        });
        assertThat(compiler.compile(exclude, request).mainQuerySql())
                .contains("NEGATIVE_ABSENCE_UNPROVEN", "DESCRIPTIVE_LANGUAGE_REVIEW");
        var senior = Plans.with(p -> {
            condition(p, 2).put("seniority_text", "senior");
            condition(p, 4).putNull("cefr_level");
        });
        assertThat(compiler.compile(senior, request).mainQuerySql()).contains("SENIORITY_VERIFICATION_REQUIRED");
    }

    @Test void fenetreVisibiliteEtPreuves() {
        var plan = Plans.ready();
        assertThat(compiler.compileForWindow(plan, day, 10, 0, 5, Set.of(1L)).mainQuerySql()).contains("c.id IN");
        assertThat(compiler.compileForWindow(plan, day, 10, 0, 5, Set.of()).mainQuerySql()).contains("WHERE FALSE");
        assertThat(compiler.compileEvidenceLookup(plan, day, List.of(1L)).mainQuerySql()).contains("SEMANTIC_ONLY");
        assertThatIllegalArgumentException().isThrownBy(() -> compiler.compileEvidenceLookup(plan, day, List.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> compiler.compileEvidenceLookup(plan, day, null));
    }

    @Test void eligibiliteSemantique() {
        var structured = compiler.buildEligibilityCtesForSemantic(Plans.ready(), day, new MapSqlParameterSource(), null);
        assertThat(structured.hasStructuredBranchStates()).isTrue();
        var semantic = compiler.buildEligibilityCtesForSemantic(
                Plans.semanticOnly(), day, new MapSqlParameterSource(), Set.of(2L));
        assertThat(semantic.hasStructuredBranchStates()).isFalse();
    }

    @Test void cas_limites() {
        assertThat(compiler.compile(Plans.semanticOnly(), request).deferredToSemantic()).isTrue();
        assertThatIllegalArgumentException().isThrownBy(() -> compiler.compile(Plans.ready(), null));
        assertThatIllegalArgumentException().isThrownBy(() -> compiler.compile(null, request));
        assertThatIllegalArgumentException().isThrownBy(() -> compiler.compile(Plans.clarification(), request));
        assertThat(SqlPlanCompiler.kleeneAndSql(List.of("a", "b"))).contains("'C'");
        assertThat(SqlPlanCompiler.kleeneOrSql(List.of("a", "b"))).contains("'S'");
    }
}

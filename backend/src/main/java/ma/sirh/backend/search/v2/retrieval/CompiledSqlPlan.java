package ma.sirh.backend.search.v2.retrieval;

import java.util.List;
import java.util.Map;
import ma.sirh.backend.search.v2.planning.SearchPlanV2;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

/**
 * Output of {@link SqlPlanCompiler}: parameterized PostgreSQL query template,
 * typed parameter bindings, and internal index maps (never exposing external IDs
 * inside SQL syntax).
 */
public record CompiledSqlPlan(
        boolean deferredToSemantic,
        SearchPlanV2 plan,
        String mainQuerySql,
        MapSqlParameterSource parameters,
        List<AtomBinding> atomBindings,
        List<SharedActivityBinding> sharedActivityBindings,
        List<GroupBinding> requiredGroupBindings,
        List<GroupBinding> preferenceGroupBindings,
        Map<String, Integer> durationCteIndices) {

    public record AtomBinding(int index, SearchPlanV2.Atom atom) {}

    public record SharedActivityBinding(
            int index,
            SearchPlanV2.SharedActivityConstraint constraint,
            List<Integer> atomIndices) {}

    public record BranchBinding(
            int branchIndex,
            List<Integer> atomIndices,
            List<Integer> sharedActivityIndices) {}

    public record GroupBinding(
            int index,
            boolean preference,
            SearchPlanV2.CriterionGroup group,
            List<BranchBinding> branches) {}

    public static CompiledSqlPlan deferred(SearchPlanV2 plan) {
        return new CompiledSqlPlan(
                true,
                plan,
                null,
                new MapSqlParameterSource(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                Map.of());
    }
}

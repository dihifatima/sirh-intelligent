package ma.sirh.backend.search.v2.retrieval;

import ma.sirh.backend.search.v2.planning.SearchPlanV2;
import ma.sirh.backend.search.v2.planning.SearchPlanV2Client;
import org.springframework.stereotype.Service;

/** Coordinates validated structured SQL retrieval. */
@Service
public class SqlRetrievalCoordinator {
    private final SearchPlanV2Client plannerClient;
    private final SqlPlanCompiler compiler;
    private final SqlRetrievalRepository repository;

    public SqlRetrievalCoordinator(
            SearchPlanV2Client plannerClient,
            SqlPlanCompiler compiler,
            SqlRetrievalRepository repository) {
        this.plannerClient = plannerClient;
        this.compiler = compiler;
        this.repository = repository;
    }

    /**
     * Plan-only entry point: runs entirely offline with zero FastAPI / network calls.
     */
    public SqlRetrievalResult retrieve(SearchPlanV2 plan, SqlRetrievalRequest request) {
        if (plan == null) {
            throw new IllegalArgumentException("SearchPlanV2 is required");
        }
        if (request == null) {
            throw new IllegalArgumentException("SqlRetrievalRequest is required");
        }
        plan.validate(null);

        if ("needs_clarification".equals(plan.status())) {
            return new SqlRetrievalResult(
                    plan.schemaVersion(),
                    request.asOf(),
                    SqlRetrievalResult.Status.CLARIFICATION_REQUIRED,
                    plan,
                    plan.clarification(),
                    SqlRetrievalResult.BucketPage.empty(request.hitPage(), request.hitSize()),
                    SqlRetrievalResult.BucketPage.empty(request.unresolvedPage(), request.unresolvedSize()),
                    plan.semanticHints(),
                    0);
        }

        CompiledSqlPlan compiled = compiler.compile(plan, request);
        if (compiled.deferredToSemantic()) {
            return new SqlRetrievalResult(
                    plan.schemaVersion(),
                    request.asOf(),
                    SqlRetrievalResult.Status.DEFERRED_TO_SEMANTIC,
                    plan,
                    null,
                    SqlRetrievalResult.BucketPage.empty(request.hitPage(), request.hitSize()),
                    SqlRetrievalResult.BucketPage.empty(request.unresolvedPage(), request.unresolvedSize()),
                    plan.semanticHints(),
                    0);
        }

        return repository.execute(compiled, request);
    }

    /**
     * Optional text entry point: invokes STEP 05 planner ONCE outside any DB transaction,
     * then delegates directly to {@link #retrieve(SearchPlanV2, SqlRetrievalRequest)}.
     */
    public SqlRetrievalResult planAndRetrieve(String query, SqlRetrievalRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("SqlRetrievalRequest is required");
        }
        SearchPlanV2 plan = plannerClient.prepareSearchV2(query);
        return retrieve(plan, request);
    }
}

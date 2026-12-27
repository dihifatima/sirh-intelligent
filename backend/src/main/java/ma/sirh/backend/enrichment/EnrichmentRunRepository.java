package ma.sirh.backend.enrichment;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Owns enrichment run ledger queries and lifecycle updates. */
@Repository
class EnrichmentRunRepository {
    private final JdbcTemplate jdbc;

    EnrichmentRunRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Integer countToday() {
        return jdbc.queryForObject(
                "SELECT count(*) FROM enrichment_runs WHERE started_at >= current_date AND provider = 'APIFY'",
                Integer.class);
    }

    long createQueued(String query, String location, int limit, String username) {
        return jdbc.queryForObject("""
                INSERT INTO enrichment_runs(status, provider, search_query, location, requested_profiles, created_by)
                VALUES ('QUEUED', 'APIFY', ?, ?, ?, ?) RETURNING id
                """, Long.class, query, location.isBlank() ? null : location, limit, username);
    }

    long createReplay(String apifyRunId, String query, String location, int requestedProfiles, String username) {
        return jdbc.queryForObject("""
                INSERT INTO enrichment_runs(
                    status, provider, search_query, location, requested_profiles, apify_run_id, cost_usd, created_by)
                VALUES ('QUEUED', 'APIFY_REPLAY', ?, ?, ?, ?, 0, ?) RETURNING id
                """, Long.class, query, location, Math.max(1, requestedProfiles), apifyRunId, username);
    }

    void markRunning(long id) {
        jdbc.update("UPDATE enrichment_runs SET status='RUNNING' WHERE id=?", id);
    }

    void recordApifyRunId(long id, String apifyRunId) {
        jdbc.update("UPDATE enrichment_runs SET apify_run_id=? WHERE id=?", apifyRunId, id);
    }

    void recordDataset(long id, int found, BigDecimal cost) {
        jdbc.update("UPDATE enrichment_runs SET found_profiles=?, cost_usd=? WHERE id=?", found, cost, id);
    }

    void complete(
            long id, String status, int found, int imported, int duplicates, int skipped,
            BigDecimal cost, String error, int missingIdentity, int missingEmail,
            int invalid, int failed, int notProcessed) {
        jdbc.update("""
                UPDATE enrichment_runs
                   SET status=?, found_profiles=?, imported_profiles=?, duplicate_profiles=?,
                       skipped_profiles=?, cost_usd=?, error=?, finished_at=now(),
                       missing_identity_profiles=?, missing_email_profiles=?, invalid_profiles=?,
                       failed_profiles=?, not_processed_profiles=?
                 WHERE id=?
                """, status, found, imported, duplicates, skipped, cost, error, missingIdentity, missingEmail, invalid, failed, notProcessed, id);
    }

    List<EnrichmentRunResponse> recent() {
        return jdbc.query("""
                SELECT id, status, provider, search_query, location, requested_profiles,
                       found_profiles, imported_profiles, duplicate_profiles, skipped_profiles,
                       cost_usd, apify_run_id, error, started_at, finished_at,
                       missing_identity_profiles, missing_email_profiles, invalid_profiles,
                       failed_profiles, not_processed_profiles
                  FROM enrichment_runs
                 ORDER BY started_at DESC
                 LIMIT 20
                """, this::mapRow);
    }

    EnrichmentRunResponse get(long id) {
        var rows = jdbc.query("""
                SELECT id, status, provider, search_query, location, requested_profiles,
                       found_profiles, imported_profiles, duplicate_profiles, skipped_profiles,
                       cost_usd, apify_run_id, error, started_at, finished_at,
                       missing_identity_profiles, missing_email_profiles, invalid_profiles,
                       failed_profiles, not_processed_profiles
                  FROM enrichment_runs
                 WHERE id = ?
                """, this::mapRow, id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private EnrichmentRunResponse mapRow(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new EnrichmentRunResponse(
                rs.getLong("id"),
                rs.getString("status"),
                rs.getString("provider"),
                rs.getString("search_query"),
                rs.getString("location"),
                rs.getInt("requested_profiles"),
                (Integer) rs.getObject("found_profiles"),
                (Integer) rs.getObject("imported_profiles"),
                (Integer) rs.getObject("duplicate_profiles"),
                (Integer) rs.getObject("skipped_profiles"),
                rs.getBigDecimal("cost_usd"),
                rs.getString("apify_run_id"),
                rs.getString("error"),
                rs.getObject("started_at", OffsetDateTime.class),
                rs.getObject("finished_at", OffsetDateTime.class),
                (Integer) rs.getObject("missing_identity_profiles"),
                (Integer) rs.getObject("missing_email_profiles"),
                (Integer) rs.getObject("invalid_profiles"),
                (Integer) rs.getObject("failed_profiles"),
                (Integer) rs.getObject("not_processed_profiles"));
    }

    void markFailed(long id, String message) {
        jdbc.update("UPDATE enrichment_runs SET status='FAILED', error=?, finished_at=now() WHERE id=?", message, id);
    }

}

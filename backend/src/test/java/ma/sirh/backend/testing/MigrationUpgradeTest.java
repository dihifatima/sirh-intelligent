package ma.sirh.backend.testing;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;

/** Only randomly named, newly created databases on the explicit QA server are migrated/dropped. */
class MigrationUpgradeTest {
    private static final String USER = System.getenv().getOrDefault("CANDIDATE_TEST_DATABASE_USER", "sirh");

    @FunctionalInterface
    interface Check {
        void verify(String url, String password, JdbcTemplate db);
    }

    private static JdbcTemplate jdbc(String url, String password) {
        return new JdbcTemplate(new DriverManagerDataSource(url, USER, password));
    }

    private static void temporaryDatabase(Check check) {
        String base = QaDatabaseGuard.requireUrl(System.getenv("CANDIDATE_TEST_DATABASE_URL"));
        String password = System.getenv("CANDIDATE_TEST_DATABASE_PASSWORD");
        assertNotNull(password, "Explicit QA test password required");
        assertFalse(password.isBlank());
        String name = "sirh_migration_test_" + UUID.randomUUID().toString().replace("-", "");
        JdbcTemplate admin = jdbc(base, password);
        admin.execute("CREATE DATABASE " + name);
        try {
            String url = base.substring(0, base.lastIndexOf('/') + 1) + name;
            check.verify(url, password, jdbc(url, password));
        } finally {
            // Only this test's own fresh database, never base or any pre-existing database.
            admin.execute("DROP DATABASE " + name + " WITH (FORCE)");
        }
    }

    private static Flyway flyway(String url, String password, String target) {
        return Flyway.configure().dataSource(url, USER, password)
                .locations("classpath:db/migration").target(target).load();
    }

    private static String vector(int dim) {
        return "[" + "0,".repeat(dim - 1) + "1]";
    }

    @Test
    void rejectsNonQaDatabaseBeforeConnection() {
        assertThrows(IllegalStateException.class, () -> QaDatabaseGuard.requireUrl(null));
        assertThrows(IllegalStateException.class, () -> QaDatabaseGuard.requireUrl("jdbc:postgresql://127.0.0.1:5434/sirh"));
        assertThrows(IllegalStateException.class, () -> QaDatabaseGuard.requireUrl("jdbc:postgresql://remote:5432/sirh_test"));
        assertEquals("jdbc:postgresql://127.0.0.1:55435/sirh_candidates_test",
                QaDatabaseGuard.requireUrl("jdbc:postgresql://127.0.0.1:55435/sirh_candidates_test"));
    }

    @Test
    void cleanInstallationReachesV11() {
        temporaryDatabase((url, password, db) -> {
            Flyway all = flyway(url, password, "11");
            all.migrate();
            all.validate();
            assertEquals("11", all.info().current().getVersion().getVersion());
            assertEquals(11, db.queryForObject("SELECT count(*) FROM flyway_schema_history WHERE success", Integer.class));
            assertEquals(5, db.queryForObject("""
                    SELECT count(*) FROM information_schema.columns
                    WHERE table_schema='public' AND table_name='enrichment_runs'
                    AND column_name IN ('missing_identity_profiles','missing_email_profiles','invalid_profiles',
                        'failed_profiles','not_processed_profiles')
                    """, Integer.class));
        });
    }

    @Test
    void v8UpgradePreservesLegacyCandidatesAndEvidenceWithoutInventingFacts() {
        temporaryDatabase((url, password, db) -> {
            Flyway v8 = flyway(url, password, "8");
            v8.migrate();
            assertEquals("8", v8.info().current().getVersion().getVersion());
            Long candidate = db.queryForObject("""
                    INSERT INTO candidates(full_name, pdf_sha256) VALUES ('Synthetic profile', ?)
                    RETURNING id
                    """, Long.class, "a".repeat(64));
            db.update("""
                    INSERT INTO candidate_events(candidate_id,type,title,evidence,source_page,source_block)
                    VALUES (?, 'EXPERIENCE','Java developer','Java developer',1,1)
                    """, candidate);
            db.update("""
                    INSERT INTO cv_analyses(candidate_id,profile,blocks,embedding_model,embedding_dimensions)
                    VALUES (?, '{}'::jsonb, '[{"id":1,"text":"Java developer","pages":[1]}]'::jsonb, 'test',4096)
                    """, candidate);
            db.update("""
                    INSERT INTO cv_passages(candidate_id,ordinal,section,text,page_refs,embedding)
                    VALUES (?,1,'experience','Java developer','[]'::jsonb,CAST(? AS vector))
                    """, candidate, vector(4096));
            Flyway v10 = flyway(url, password, "10");
            v10.migrate();
            assertEquals(1, db.queryForObject("SELECT count(*) FROM candidates WHERE id=?", Integer.class, candidate));
            assertEquals("Java developer", db.queryForObject("SELECT text FROM cv_passages WHERE candidate_id=?", String.class, candidate));
            assertEquals(1, db.queryForObject("SELECT count(*) FROM cv_analyses WHERE candidate_id=?", Integer.class, candidate));
            assertEquals(0, db.queryForObject("SELECT count(*) FROM cv_fact_sets WHERE candidate_id=?", Integer.class, candidate));
            assertNull(db.queryForObject("SELECT to_regclass('public.candidate_events')::text", String.class));
            Long run = db.queryForObject("""
                    INSERT INTO enrichment_runs(status,provider,requested_profiles,found_profiles,skipped_profiles)
                    VALUES ('SUCCEEDED','APIFY',10,10,6) RETURNING id
                    """, Long.class);
            Flyway v11 = flyway(url, password, "11");
            v11.migrate();
            v11.validate();
            assertEquals("11", v11.info().current().getVersion().getVersion());
            assertEquals(6, db.queryForObject("SELECT skipped_profiles FROM enrichment_runs WHERE id=?", Integer.class, run));
            assertNull(db.queryForObject("SELECT missing_email_profiles FROM enrichment_runs WHERE id=?", Integer.class, run));
        });
    }
}

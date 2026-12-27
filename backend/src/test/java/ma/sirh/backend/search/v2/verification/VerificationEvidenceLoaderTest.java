package ma.sirh.backend.search.v2.verification;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static ma.sirh.backend.search.v2.verification.VerificationEvidenceLoader.LoadStatus.*;
import java.sql.ResultSet;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

class VerificationEvidenceLoaderTest {
    @SuppressWarnings("unchecked")
    ObjectProvider<NamedParameterJdbcTemplate> provider = mock(ObjectProvider.class);
    NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
    VerificationEvidenceLoader loader = new VerificationEvidenceLoader(provider, Fx.MAPPER);
    static final String PROFILE = "{\"extraction_v2\":{\"draft\":{},\"normalized\":{}}}";

    static ResultSet row(long id, String profile, String fingerprint) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("id")).thenReturn(id);
        when(rs.getLong("candidate_id")).thenReturn(id);
        when(rs.getString("profile_json")).thenReturn(profile);
        when(rs.getString("blocks_json")).thenReturn(id == 3 ? "{" : "[]");
        when(rs.getString("source_fingerprint")).thenReturn(fingerprint);
        when(rs.getString("schema_version")).thenReturn("cv_v2.1");
        when(rs.getString("normalization_version")).thenReturn("1");
        when(rs.getString("rules_version")).thenReturn("1");
        when(rs.getString("projection_version")).thenReturn("1");
        return rs;
    }

    void rows(ResultSet... rows) {
        when(provider.getIfAvailable()).thenReturn(jdbc);
        doAnswer(call -> {
            RowCallbackHandler handler = call.getArgument(2);
            for (ResultSet rs : rows) handler.processRow(rs);
            return null;
        }).when(jdbc).query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));
    }

    String fingerprint() throws Exception {
        return loader.computeV2ExtractionFingerprint(Fx.MAPPER.readTree(PROFILE));
    }

    @Test void chargeEtClasse() throws Exception {
        rows(row(1, PROFILE, fingerprint()), row(2, null, null), row(3, "{}", "abc"), row(4, "{", null));
        var batch = loader.loadBatch(Arrays.asList(1L, 2L, 3L, 4L, 5L, 6L, null, 1L),
                Set.of(1L, 2L, 3L, 4L, 5L), Map.of(3L, "ancienne"));
        var result = batch.byCandidateId();
        assertThat(result.get(1L).status()).isEqualTo(LOADED);
        assertThat(result.get(1L).factsReliable()).isTrue();
        assertThat(result.get(2L).status()).isEqualTo(NO_ANALYSIS);
        assertThat(result.get(3L).status()).isEqualTo(STALE_REVISION);
        assertThat(result.get(4L).factsMissing()).isTrue();
        assertThat(result.get(5L).status()).isEqualTo(NOT_FOUND);
        assertThat(result.get(6L).status()).isEqualTo(UNAUTHORIZED);
    }

    @Test void empreintes() throws Exception {
        rows(row(1, PROFILE, null), row(2, "{}", null), row(3, "[]", null));
        assertThat(loader.captureFingerprints(List.of(1L, 2L, 3L))).hasSize(3).containsEntry(1L, fingerprint());
        for (String json : new String[] {"[]", "{}", "{\"extraction_v2\":{}}",
                "{\"extraction_v2\":{\"draft\":{}}}"}) {
            assertThat(loader.computeV2ExtractionFingerprint(Fx.MAPPER.readTree(json))).isNull();
        }
        assertThat(loader.computeProfileRevisionFingerprint(null)).hasSize(64);
    }

    @Test void casVidesEtSansBase() {
        assertThat(loader.loadBatch(null, null, null).byCandidateId()).isEmpty();
        assertThat(loader.loadBatch(List.of(1L), Set.of(), null).executedSqlStatements()).isZero();
        assertThat(loader.captureFingerprints(List.of())).isEmpty();
        assertThat(loader.captureFingerprints(List.of(1L))).isEmpty();
        assertThatIllegalStateException().isThrownBy(() -> loader.loadBatch(List.of(1L), null, null));
    }
}

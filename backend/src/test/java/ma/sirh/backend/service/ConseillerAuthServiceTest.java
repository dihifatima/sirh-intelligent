package ma.sirh.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;

@SuppressWarnings({"unchecked", "rawtypes"})
class ConseillerAuthServiceTest {

    private static final String USER = "conseiller";
    private static final String PASSWORD = "motdepasse-solide-123";
    private static final String INSERT = "INSERT INTO conseiller_accounts(username, password_hash) VALUES (?, ?)";
    private static final String UPDATE = "UPDATE conseiller_accounts SET password_hash = ? WHERE username = ?";

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PasswordEncoder passwords = mock(PasswordEncoder.class);
    private final JwtEncoder tokens = mock(JwtEncoder.class);

    @BeforeEach
    void setUp() {
        when(passwords.encode(anyString())).thenAnswer(invocation -> "enc:" + invocation.getArgument(0));
    }

    private ConseillerAuthService service(String user, String password, long expiration) {
        return new ConseillerAuthService(jdbc, passwords, tokens, user, password, expiration);
    }

    private void stubHashes(String... hashes) {
        when(jdbc.query(anyString(), any(RowMapper.class), any())).thenAnswer(invocation -> List.of(hashes));
    }

    @ParameterizedTest
    @ValueSource(longs = {59, 86401})
    void constructor_rejectsInvalidExpiration(long expiration) {
        assertThatThrownBy(() -> service(USER, PASSWORD, expiration))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Expiration JWT invalide");
    }

    @Test
    void constructor_requiresUsernameAndPasswordTogether() {
        assertThatThrownBy(() -> service(USER, "", 3600)).hasMessageContaining("Configurer ensemble");
        assertThatThrownBy(() -> service("", PASSWORD, 3600)).hasMessageContaining("Configurer ensemble");
        assertThatCode(() -> service("", "", 3600)).doesNotThrowAnyException();
    }

    @Test
    void expiration_returnsConfiguredValue() {
        assertThat(service(USER, PASSWORD, 7200).expiration()).isEqualTo(7200);
    }

    @Test
    void run_withoutConfiguredAccount_doesNothing() {
        service("", "", 3600).run(null);

        verifyNoInteractions(jdbc);
    }

    @Test
    void run_rejectsShortPassword() {
        ConseillerAuthService service = service(USER, "court", 3600);

        assertThatThrownBy(() -> service.run(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("au moins 12 caractères");
    }

    @Test
    void run_createsMissingAccount() {
        stubHashes();

        service(USER, PASSWORD, 3600).run(null);

        verify(jdbc).update(INSERT, USER, "enc:" + PASSWORD);
    }

    @Test
    void run_keepsUnchangedPassword() {
        stubHashes("hash1");
        when(passwords.matches(PASSWORD, "hash1")).thenReturn(true);

        service(USER, PASSWORD, 3600).run(null);

        verify(jdbc, never()).update(anyString(), any(), any());
    }

    @Test
    void run_updatesChangedPassword() {
        stubHashes("hash1");
        when(passwords.matches(PASSWORD, "hash1")).thenReturn(false);

        service(USER, PASSWORD, 3600).run(null);

        verify(jdbc).update(UPDATE, "enc:" + PASSWORD, USER);
    }

    @Test
    void login_success_buildsSignedToken() {
        stubHashes("hash1");
        when(passwords.matches(PASSWORD, "hash1")).thenReturn(true);
        Jwt jwt = Jwt.withTokenValue("jwt-token").header("alg", "HS256").claim("sub", USER).build();
        when(tokens.encode(any(JwtEncoderParameters.class))).thenReturn(jwt);

        String token = service(USER, PASSWORD, 3600).login(USER, PASSWORD);

        assertThat(token).isEqualTo("jwt-token");
        ArgumentCaptor<JwtEncoderParameters> captor = ArgumentCaptor.forClass(JwtEncoderParameters.class);
        verify(tokens).encode(captor.capture());
        var claims = captor.getValue().getClaims();
        assertThat(captor.getValue().getJwsHeader().getAlgorithm()).isEqualTo(MacAlgorithm.HS256);
        assertThat(claims.getClaimAsString("sub")).isEqualTo(USER);
        assertThat(claims.getClaimAsString("iss")).isEqualTo("sirh-backend");
        assertThat(claims.getClaimAsString("scope")).isEqualTo("conseiller");
        assertThat(Duration.between(claims.getIssuedAt(), claims.getExpiresAt()).getSeconds()).isEqualTo(3600);
    }

    @Test
    void login_rejectsNullOrOversizedInputs() {
        ConseillerAuthService service = service(USER, PASSWORD, 3600);

        assertThat(service.login(null, PASSWORD)).isNull();
        assertThat(service.login(USER, null)).isNull();
        assertThat(service.login("u".repeat(101), PASSWORD)).isNull();
        assertThat(service.login(USER, "p".repeat(1025))).isNull();
        verifyNoInteractions(tokens);
    }

    @Test
    void login_unknownAccount_returnsNull_butStillComparesAgainstDummyHash() {
        stubHashes();

        assertThat(service(USER, PASSWORD, 3600).login("inconnu", "x")).isNull();

        verify(passwords).matches(eq("x"), anyString());
        verifyNoInteractions(tokens);
    }

    @Test
    void login_wrongPassword_returnsNull() {
        stubHashes("hash1");
        when(passwords.matches("mauvais", "hash1")).thenReturn(false);

        assertThat(service(USER, PASSWORD, 3600).login(USER, "mauvais")).isNull();
        verifyNoInteractions(tokens);
    }

    @Test
    void login_duplicateAccounts_returnsNull() {
        stubHashes("hash1", "hash2");
        when(passwords.matches(anyString(), anyString())).thenReturn(true);

        assertThat(service(USER, PASSWORD, 3600).login(USER, PASSWORD)).isNull();
        verifyNoInteractions(tokens);
    }
}
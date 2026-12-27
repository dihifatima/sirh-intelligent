package ma.sirh.backend.auth;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.sql.ResultSet;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtEncoder;

class ConseillerAuthServiceTest {
    static final String PASSWORD = "motdepasse-long";
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    PasswordEncoder passwords = mock(PasswordEncoder.class);
    JwtEncoder tokens = mock(JwtEncoder.class);

    @BeforeEach void setUp() { when(passwords.encode(anyString())).thenReturn("hash"); }

    ConseillerAuthService service(String user, String pass) {
        return new ConseillerAuthService(jdbc, passwords, tokens, user, pass, 3600);
    }

    @SuppressWarnings("unchecked")
    void comptes(String... hashes) {
        when(jdbc.query(anyString(), any(RowMapper.class), any())).thenAnswer(call -> {
            RowMapper<String> mapper = call.getArgument(1);
            var result = new java.util.ArrayList<String>();
            for (String hash : hashes) {
                ResultSet rs = mock(ResultSet.class);
                when(rs.getString(1)).thenReturn(hash);
                result.add(mapper.mapRow(rs, 0));
            }
            return result;
        });
    }

    @ParameterizedTest @ValueSource(longs = {59, 86401})
    void expirationInvalide(long expiration) {
        assertThatIllegalArgumentException().isThrownBy(
                () -> new ConseillerAuthService(jdbc, passwords, tokens, "", "", expiration));
    }

    @Test void identifiantsIncomplets() {
        assertThatIllegalArgumentException().isThrownBy(() -> service("admin", ""));
    }

    @Test void runSansCompte() {
        service("", "").run(null);
        verifyNoInteractions(jdbc);
    }

    @Test void runMotDePasseCourt() {
        assertThatIllegalArgumentException().isThrownBy(() -> service("admin", "court").run(null));
    }

    @Test void runCreeLeCompte() {
        comptes();
        service("admin", PASSWORD).run(null);
        verify(jdbc).update(startsWith("INSERT"), eq("admin"), eq("hash"));
    }

    @Test void runMetAJourLeMotDePasse() {
        comptes("ancien");
        service("admin", PASSWORD).run(null);
        verify(jdbc).update(startsWith("UPDATE"), eq("hash"), eq("admin"));
    }

    @Test void runSansChangement() {
        comptes("ancien");
        when(passwords.matches(PASSWORD, "ancien")).thenReturn(true);
        service("admin", PASSWORD).run(null);
        verify(jdbc, never()).update(anyString(), any(), any());
    }

    @Test void loginRefuseEntreesInvalides() {
        var service = service("", "");
        assertThat(service.login(null, "p")).isNull();
        assertThat(service.login("u", null)).isNull();
        assertThat(service.login("u".repeat(101), "p")).isNull();
        assertThat(service.login("u", "p".repeat(1025))).isNull();
        verifyNoInteractions(jdbc);
    }

    @Test void loginCompteInconnu() {
        comptes();
        assertThat(service("", "").login("u", "p")).isNull();
        verify(passwords).matches("p", "hash");
    }

    @Test void loginMauvaisMotDePasse() {
        comptes("stored");
        assertThat(service("", "").login("u", "p")).isNull();
    }

    @Test void loginReussi() {
        comptes("stored");
        when(passwords.matches("p", "stored")).thenReturn(true);
        Jwt jwt = mock(Jwt.class);
        when(jwt.getTokenValue()).thenReturn("token");
        when(tokens.encode(any())).thenReturn(jwt);
        var service = service("", "");
        assertThat(service.login("u", "p")).isEqualTo("token");
        assertThat(service.expiration()).isEqualTo(3600);
    }
}

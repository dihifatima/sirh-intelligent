package ma.sirh.backend.auth;

import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

@Service
public class ConseillerAuthService implements ApplicationRunner {
    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwords;
    private final JwtEncoder tokens;
    private final String username;
    private final String password;
    private final long expiration;
    private final String dummyHash;
    public ConseillerAuthService(JdbcTemplate jdbc, PasswordEncoder passwords, JwtEncoder tokens,
            @Value("${security.conseiller.username:}") String username,
            @Value("${security.conseiller.password:}") String password,
            @Value("${security.jwt.expiration-seconds:3600}") long expiration) {
        if (expiration < 60 || expiration > 86400) throw new IllegalArgumentException("Expiration JWT invalide");
        if (username.isBlank() != password.isBlank()) throw new IllegalArgumentException("Configurer ensemble CONSEILLER_USERNAME et CONSEILLER_PASSWORD");
        this.jdbc = jdbc; this.passwords = passwords; this.tokens = tokens;
        this.username = username; this.password = password; this.expiration = expiration;
        this.dummyHash = passwords.encode(UUID.randomUUID().toString());
    }
    @Override public void run(ApplicationArguments args) {
        if (username.isBlank()) return;
        if (password.length() < 12 || password.getBytes(StandardCharsets.UTF_8).length > 72)
            throw new IllegalArgumentException("CONSEILLER_PASSWORD doit contenir au moins 12 caractères et au plus 72 octets UTF-8");
        var hashes = jdbc.query("SELECT password_hash FROM conseiller_accounts WHERE username = ?",
                (row, index) -> row.getString(1), username);
        if (hashes.isEmpty()) jdbc.update("INSERT INTO conseiller_accounts(username, password_hash) VALUES (?, ?)", username, passwords.encode(password));
        else if (!passwords.matches(password, hashes.getFirst()))
            jdbc.update("UPDATE conseiller_accounts SET password_hash = ? WHERE username = ?", passwords.encode(password), username);
    }
    public String login(String suppliedUsername, String suppliedPassword) {
        if (suppliedUsername == null || suppliedPassword == null) return null;
        if (suppliedUsername.length() > 100 || suppliedPassword.getBytes(StandardCharsets.UTF_8).length > 72) return null;
        var accounts = jdbc.query("SELECT password_hash FROM conseiller_accounts WHERE username = ? AND enabled = true",
                (row, index) -> row.getString(1), suppliedUsername);
        boolean matches = passwords.matches(suppliedPassword, accounts.size() == 1 ? accounts.getFirst() : dummyHash);
        if (accounts.size() != 1 || !matches) return null;
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder().issuer("sirh-backend").subject(suppliedUsername).issuedAt(now)
                .expiresAt(now.plusSeconds(expiration)).claim("scope", "conseiller").build();
        return tokens.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }
    public long expiration() { return expiration; }
}

package ma.sirh.backend.testing;

import java.util.regex.Pattern;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;

/** Fail closed before Flyway/JPA initialize if the caller did not select a local QA database. */
public final class QaDatabaseGuard implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    private static final Pattern TEST_DATABASE = Pattern.compile(
            "jdbc:postgresql://(?:127\\.0\\.0\\.1|localhost):[0-9]{1,5}/[a-zA-Z0-9_]*(?:test|qa)[a-zA-Z0-9_]*",
            Pattern.CASE_INSENSITIVE);

    public static String requireUrl(String url) {
        if (url == null || !TEST_DATABASE.matcher(url).matches())
            throw new IllegalStateException("CANDIDATE_TEST_DATABASE_URL must select an explicit loopback test/qa database");
        return url;
    }

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        requireUrl(context.getEnvironment().getProperty("CANDIDATE_TEST_DATABASE_URL"));
        if (context.getEnvironment().getProperty("CANDIDATE_TEST_DATABASE_PASSWORD", "").isBlank())
            throw new IllegalStateException("CANDIDATE_TEST_DATABASE_PASSWORD is required");
    }
}

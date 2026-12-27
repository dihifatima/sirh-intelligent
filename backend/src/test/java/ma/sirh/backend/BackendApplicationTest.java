package ma.sirh.backend;

import static org.mockito.Mockito.mockStatic;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;

class BackendApplicationTest {
    @Test void mainLancesSpring() {
        try (var spring = mockStatic(SpringApplication.class)) {
            String[] args = {};
            BackendApplication.main(args);
            spring.verify(() -> SpringApplication.run(BackendApplication.class, args));
        }
    }
}

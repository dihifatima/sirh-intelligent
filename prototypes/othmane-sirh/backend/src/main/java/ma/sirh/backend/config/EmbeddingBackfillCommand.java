package ma.sirh.backend.config;

import ma.sirh.backend.service.CandidateEmbeddingBackfill;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class EmbeddingBackfillCommand {
    @Bean
    @ConditionalOnProperty(name = "embedding.backfill.run", havingValue = "true")
    CommandLineRunner runEmbeddingBackfill(CandidateEmbeddingBackfill backfill) {
        return args -> {
            var report = backfill.run();
            System.out.println("Backfill embeddings : generated=" + report.generated() + " unchanged=" + report.unchanged());
        };
    }
}

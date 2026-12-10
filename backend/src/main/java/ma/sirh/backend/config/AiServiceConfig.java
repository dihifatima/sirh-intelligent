package ma.sirh.backend.config;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
public class AiServiceConfig {
    @Value("${ai.service.token:}")
    private String serviceToken;

    @Bean
    RestClient aiRestClient(@Value("${ai.service.url}") String url,
                            @Value("${ai.service.timeout-ms}") int timeoutMs) {
        return client(url, timeoutMs, timeoutMs);
    }

    @Bean("cvRestClient")
    RestClient cvRestClient(@Value("${ai.service.url}") String url,
                            @Value("${ai.service.cv-timeout-ms}") int timeoutMs) {
        return client(url, timeoutMs, 3000);
    }

    @Bean("searchRestClient")
    RestClient searchRestClient(@Value("${ai.service.url}") String url,
                               @Value("${ai.service.search-timeout-ms:180000}") int timeoutMs) {
        return client(url, timeoutMs, 3000);
    }

    @Bean("embedRestClient")
    RestClient embedRestClient(@Value("${ai.service.url}") String url,
                               @Value("${ai.service.embed-timeout-ms:120000}") int timeoutMs) {
        return client(url, timeoutMs, 3000);
    }

    private RestClient client(String url, int readTimeoutMs, int connectTimeoutMs) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(connectTimeoutMs));
        factory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        RestClient.Builder builder = RestClient.builder().baseUrl(url).requestFactory(factory);
        if (serviceToken != null && !serviceToken.isBlank())
            builder.defaultHeader("X-Service-Token", serviceToken);
        return builder.build();
    }
}

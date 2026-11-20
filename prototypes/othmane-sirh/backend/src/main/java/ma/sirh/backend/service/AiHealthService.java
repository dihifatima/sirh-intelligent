package ma.sirh.backend.service;

import java.net.SocketTimeoutException;
import ma.sirh.backend.dto.AiHealthResponse;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Service
public class AiHealthService {
    private final RestClient client;

    public AiHealthService(@Qualifier("aiRestClient") RestClient aiRestClient) {
        this.client = aiRestClient;
    }

    public AiHealthResponse check() {
        try {
            AiHealthResponse response = client.get().uri("/health").retrieve().body(AiHealthResponse.class);
            if (response != null && "UP".equals(response.status())) {
                return new AiHealthResponse("UP", "FastAPI disponible");
            }
            return new AiHealthResponse("DOWN", "Réponse de santé FastAPI invalide");
        } catch (RestClientException exception) {
            Throwable cause = exception;
            while (cause != null) {
                if (cause instanceof SocketTimeoutException) {
                    return new AiHealthResponse("DOWN", "Délai de réponse FastAPI dépassé");
                }
                cause = cause.getCause();
            }
            return new AiHealthResponse("DOWN", "FastAPI indisponible");
        }
    }
}

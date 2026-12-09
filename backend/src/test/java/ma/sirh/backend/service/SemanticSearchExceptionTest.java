package ma.sirh.backend.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SemanticSearchExceptionTest {

    @Test
    void exposesStatusAndMessage() {
        SemanticSearchException e = new SemanticSearchException(502, "Erreur IA");

        assertThat(e.status()).isEqualTo(502);
        assertThat(e).isInstanceOf(RuntimeException.class).hasMessage("Erreur IA");
    }
}
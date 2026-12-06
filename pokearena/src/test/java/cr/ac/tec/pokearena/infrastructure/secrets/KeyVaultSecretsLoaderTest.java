package cr.ac.tec.pokearena.infrastructure.secrets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.diagnostics.FailureAnalysis;

import com.azure.core.exception.HttpResponseException;
import com.azure.core.exception.ResourceNotFoundException;
import com.azure.core.http.HttpResponse;
import com.azure.identity.CredentialUnavailableException;

/**
 * Propósito: probar la lectura de los secretos del Key Vault sin un Key Vault real.
 * Responsabilidades: comprobar que cada secreto de {@link AzureSecret} llega a su propiedad de Spring y que cada
 * tipo de falla del SDK de Azure (sin credencial, sin permiso, secreto inexistente, vacío o red) se convierte en
 * un mensaje claro que nombra el secreto y nunca incluye un valor secreto.
 * Referencia: Fase 4 del Sprint 4 (Key Vault).
 */
@DisplayName("Secretos de Azure Key Vault (sin Azure)")
class KeyVaultSecretsLoaderTest {

    private static final String VAULT = "https://pokearena-prueba.vault.azure.net/";
    private static final String SENTINEL = "valor-secreto-que-no-debe-aparecer";
    private static final int FORBIDDEN = 403;

    @Test
    @DisplayName("Cada secreto llega a la propiedad de Spring que reemplaza")
    void mapsEverySecretToItsProperty() {
        Map<String, Object> properties = KeyVaultSecretsLoader.load(VAULT, name -> "valor de " + name);

        assertThat(properties).containsExactly(
                Map.entry("spring.datasource.password", "valor de pokearena-db-password"),
                Map.entry("app.security.jwt-secret", "valor de pokearena-jwt-secret"),
                Map.entry("app.identity.google.client-id", "valor de pokearena-google-client-id"));
    }

    @Test
    @DisplayName("Sin identidad administrada: mensaje sobre la credencial, con el secreto y la causa encadenada")
    void noManagedIdentity() {
        CredentialUnavailableException noIdentity = new CredentialUnavailableException("sin IMDS");

        KeyVaultSecretsException error = failure(name -> {
            throw noIdentity;
        });

        assertThat(error).hasMessageContaining("pokearena-db-password").hasMessageContaining(VAULT)
                .hasMessageContaining("identidad administrada").hasCause(noIdentity);
    }

    @Test
    @DisplayName("Secreto inexistente: lo nombra; los secretos ya leídos no aparecen en el mensaje")
    void missingSecret() {
        KeyVaultSecretsException error = failure(name -> {
            if (name.equals(AzureSecret.GOOGLE_CLIENT_ID.secretName())) {
                throw new ResourceNotFoundException("404", null);
            }
            return SENTINEL;
        });

        assertThat(error).hasMessageContaining("pokearena-google-client-id").hasMessageContaining("no existe");
        assertThat(error.getMessage()).doesNotContain(SENTINEL);
    }

    @Test
    @DisplayName("Sin permiso (403): mensaje sobre el permiso de la identidad")
    void forbidden() {
        HttpResponse response = mock(HttpResponse.class);
        when(response.getStatusCode()).thenReturn(FORBIDDEN);

        KeyVaultSecretsException error = failure(name -> {
            throw new HttpResponseException("Forbidden", response);
        });

        assertThat(error).hasMessageContaining("no tiene permiso");
    }

    @Test
    @DisplayName("Secreto vacío: detiene el arranque")
    void emptySecret() {
        KeyVaultSecretsException error = failure(name -> name.equals(AzureSecret.JWT_SECRET.secretName()) ? " " : SENTINEL);

        assertThat(error).hasMessageContaining("pokearena-jwt-secret").hasMessageContaining("vacío");
        assertThat(error.getMessage()).doesNotContain(SENTINEL);
    }

    @Test
    @DisplayName("Otra falla (red): mensaje de comunicación con el tipo de error")
    void unreachable() {
        KeyVaultSecretsException error = failure(name -> {
            throw new IllegalStateException("UnknownHost");
        });

        assertThat(error).hasMessageContaining("no se pudo comunicar").hasMessageContaining("IllegalStateException");
    }

    @Test
    @DisplayName("El analizador muestra la causa y qué revisar (URI, identidad, rol y secretos)")
    void failureAnalyzer() {
        KeyVaultSecretsException cause = failure(name -> {
            throw new CredentialUnavailableException("sin IMDS");
        });

        FailureAnalysis analysis = new KeyVaultFailureAnalyzer().analyze(new IllegalStateException(cause));

        assertThat(analysis.getDescription()).isEqualTo(cause.getMessage());
        assertThat(analysis.getAction()).contains("AZURE_KEY_VAULT_URI", "AZURE_CLIENT_ID", "Key Vault Secrets User",
                "pokearena-db-password", "pokearena-jwt-secret", "pokearena-google-client-id", ".env");
    }

    private static KeyVaultSecretsException failure(SecretReader reader) {
        return catchThrowableOfType(KeyVaultSecretsException.class, () -> KeyVaultSecretsLoader.load(VAULT, reader));
    }
}

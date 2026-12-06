package cr.ac.tec.pokearena.infrastructure.secrets;

import com.azure.core.exception.ClientAuthenticationException;
import com.azure.core.exception.HttpResponseException;
import com.azure.core.exception.ResourceNotFoundException;

/**
 * Propósito: error de arranque con el perfil {@code azure} cuando no se pueden leer los secretos del Key Vault.
 * Responsabilidades: decir en una frase qué falló (falta la URI, no hay credencial, falta permiso, no existe el
 * secreto, está vacío o no se pudo llegar al Key Vault) y cuál secreto. El mensaje nunca incluye un valor
 * secreto. {@link KeyVaultFailureAnalyzer} lo convierte en "APPLICATION FAILED TO START" con qué revisar.
 * Referencia: Fase 4 del Sprint 4 (Key Vault).
 *
 * <p>No es una {@code DomainException}: no es un error de una regla del juego sino de configuración, y ocurre
 * antes de que exista la API (igual que {@code InvalidJwtSecretException}).
 */
public class KeyVaultSecretsException extends RuntimeException {

    private static final int UNAUTHORIZED = 401;
    private static final int FORBIDDEN = 403;
    private static final String NO_CREDENTIAL = "no se obtuvo una credencial de la identidad administrada (¿la "
            + "aplicación corre en Azure con una identidad asignada?).";

    KeyVaultSecretsException(String message, Throwable cause) {
        super(message, cause);
    }

    static KeyVaultSecretsException missingVaultUri(String property, String variable) {
        return new KeyVaultSecretsException("El perfil azure está activo pero falta la dirección del Key Vault: "
                + "defina " + variable + " (propiedad " + property + ").", null);
    }

    static KeyVaultSecretsException invalidVaultUri(String vaultUri) {
        return new KeyVaultSecretsException("La dirección del Key Vault '" + vaultUri
                + "' no es válida: debe ser https://<nombre>.vault.azure.net/.", null);
    }

    /** No se obtuvo un token de la identidad administrada (fuera de Azure, o sin identidad asignada). */
    static KeyVaultSecretsException noCredential(String vaultUri, RuntimeException failure) {
        return new KeyVaultSecretsException("No se pudieron leer los secretos del Key Vault " + vaultUri + ": "
                + NO_CREDENTIAL, failure);
    }

    static KeyVaultSecretsException emptySecret(String vaultUri, AzureSecret secret) {
        return new KeyVaultSecretsException("El secreto '" + secret.secretName() + "' del Key Vault " + vaultUri
                + " está vacío.", null);
    }

    /** Clasifica la falla del SDK de Azure en un mensaje claro; la causa original queda encadenada. */
    static KeyVaultSecretsException readFailed(String vaultUri, AzureSecret secret, RuntimeException failure) {
        String what = "No se pudo leer el secreto '" + secret.secretName() + "' del Key Vault " + vaultUri + ": ";
        String why;
        if (failure instanceof ClientAuthenticationException) {
            // Incluye CredentialUnavailableException: no hay identidad administrada en este entorno.
            why = NO_CREDENTIAL;
        } else if (failure instanceof ResourceNotFoundException) {
            why = "el secreto no existe.";
        } else if (failure instanceof HttpResponseException http && http.getResponse() != null
                && (http.getResponse().getStatusCode() == UNAUTHORIZED
                        || http.getResponse().getStatusCode() == FORBIDDEN)) {
            why = "la identidad administrada no tiene permiso para leer secretos.";
        } else {
            why = "no se pudo comunicar con el Key Vault (" + failure.getClass().getSimpleName() + ").";
        }
        return new KeyVaultSecretsException(what + why, failure);
    }
}

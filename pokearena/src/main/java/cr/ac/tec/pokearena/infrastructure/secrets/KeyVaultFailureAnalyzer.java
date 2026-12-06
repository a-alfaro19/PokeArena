package cr.ac.tec.pokearena.infrastructure.secrets;

import java.util.Arrays;
import java.util.stream.Collectors;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * Propósito: mensaje claro cuando la aplicación no arranca con el perfil {@code azure} porque no pudo leer los
 * secretos del Key Vault.
 * Responsabilidades: mostrar la causa ({@link KeyVaultSecretsException}) y qué revisar, en lugar de una traza
 * larga del SDK de Azure. Se registra en {@code META-INF/spring.factories}, igual que
 * {@code JwtSecretFailureAnalyzer}.
 * Referencia: Fase 4 del Sprint 4 (Key Vault).
 */
public class KeyVaultFailureAnalyzer extends AbstractFailureAnalyzer<KeyVaultSecretsException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, KeyVaultSecretsException cause) {
        String secrets = Arrays.stream(AzureSecret.values()).map(AzureSecret::secretName)
                .collect(Collectors.joining(", "));
        return new FailureAnalysis(cause.getMessage(),
                "Con el perfil " + KeyVaultEnvironmentPostProcessor.PROFILE + " revise:\n"
                        + "  1. " + KeyVaultEnvironmentPostProcessor.VAULT_URI_VARIABLE
                        + " con la dirección del Key Vault (https://<nombre>.vault.azure.net/).\n"
                        + "  2. Que la aplicación corra en Azure con una identidad administrada; si es asignada por el "
                        + "usuario, AZURE_CLIENT_ID con su client id.\n"
                        + "  3. Que esa identidad tenga el rol \"Key Vault Secrets User\" en el Key Vault.\n"
                        + "  4. Que existan y no estén vacíos los secretos " + secrets + ".\n"
                        + "Para trabajar en local o en CI no active el perfil " + KeyVaultEnvironmentPostProcessor.PROFILE
                        + ": los secretos llegan por .env y variables de entorno.",
                cause);
    }
}

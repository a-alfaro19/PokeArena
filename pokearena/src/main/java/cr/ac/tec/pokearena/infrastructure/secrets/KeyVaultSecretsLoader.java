package cr.ac.tec.pokearena.infrastructure.secrets;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Propósito: leer todos los secretos de {@link AzureSecret} y devolverlos como propiedades de Spring.
 * Responsabilidades: pedir cada secreto al {@link SecretReader}, exigir que exista y no esté vacío, y convertir
 * cualquier falla en un {@link KeyVaultSecretsException} que nombra el secreto. Los tres son obligatorios: con
 * el perfil {@code azure} el Key Vault es la única fuente, y un secreto faltante debe detener el arranque en vez
 * de dejar la aplicación a medias.
 * Referencia: Fase 4 del Sprint 4 (Key Vault).
 */
final class KeyVaultSecretsLoader {

    private KeyVaultSecretsLoader() {
    }

    /**
     * @param vaultUri dirección del Key Vault, solo para los mensajes
     * @param reader   cómo leer un secreto
     * @return propiedad de Spring → valor, en el orden de {@link AzureSecret}
     */
    static Map<String, Object> load(String vaultUri, SecretReader reader) {
        Map<String, Object> properties = new LinkedHashMap<>();
        for (AzureSecret secret : AzureSecret.values()) {
            String value;
            try {
                value = reader.read(secret.secretName());
            } catch (RuntimeException failure) {
                throw KeyVaultSecretsException.readFailed(vaultUri, secret, failure);
            }
            if (value == null || value.isBlank()) {
                throw KeyVaultSecretsException.emptySecret(vaultUri, secret);
            }
            properties.put(secret.property(), value);
        }
        return Collections.unmodifiableMap(properties);
    }
}

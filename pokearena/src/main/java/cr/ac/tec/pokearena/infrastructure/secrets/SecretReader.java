package cr.ac.tec.pokearena.infrastructure.secrets;

/**
 * Propósito: leer un secreto por su nombre.
 * Responsabilidades: separar "qué secretos se leen y cómo se informan los errores"
 * ({@link KeyVaultSecretsLoader}) de "cómo se habla con Azure" (el {@code SecretClient} del SDK). Así la lógica
 * de los errores se prueba sin un Key Vault real.
 * Referencia: Fase 4 del Sprint 4 (Key Vault).
 */
@FunctionalInterface
public interface SecretReader {

    /**
     * @param secretName nombre del secreto en el Key Vault
     * @return su valor actual
     * @throws RuntimeException si no se pudo leer (credencial, permiso, secreto inexistente o red)
     */
    String read(String secretName);
}

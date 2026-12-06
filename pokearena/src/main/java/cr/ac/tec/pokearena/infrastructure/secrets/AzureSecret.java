package cr.ac.tec.pokearena.infrastructure.secrets;

/**
 * Propósito: los secretos que la aplicación lee de Azure Key Vault con el perfil {@code azure}.
 * Responsabilidades: unir el nombre de cada secreto en el Key Vault con la propiedad de Spring que reemplaza.
 * Las mismas propiedades se llenan en local y en CI con variables de entorno (ver {@code application.properties}),
 * así que el resto de la aplicación no sabe de dónde vino el valor.
 * Referencia: Fase 4 del Sprint 4 (Key Vault); sección 12 (configuración por variables de entorno).
 */
public enum AzureSecret {

    /** Contraseña de PostgreSQL; en local, {@code DB_PASSWORD}. */
    DB_PASSWORD("pokearena-db-password", "spring.datasource.password"),

    /** Secreto de firma de las credenciales propias (sección 5.2); en local, {@code APP_JWT_SECRET}. */
    JWT_SECRET("pokearena-jwt-secret", "app.security.jwt-secret"),

    /** Client id de Google (sección 8.1); en local, {@code APP_GOOGLE_CLIENT_ID}. */
    GOOGLE_CLIENT_ID("pokearena-google-client-id", "app.identity.google.client-id");

    private final String secretName;
    private final String property;

    AzureSecret(String secretName, String property) {
        this.secretName = secretName;
        this.property = property;
    }

    /** Nombre del secreto en el Key Vault. */
    public String secretName() {
        return secretName;
    }

    /** Propiedad de Spring que recibe el valor. */
    public String property() {
        return property;
    }
}

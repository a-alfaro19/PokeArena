package cr.ac.tec.pokearena.infrastructure.secrets;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Map;

import org.apache.commons.logging.Log;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import com.azure.core.credential.TokenCredential;
import com.azure.core.credential.TokenRequestContext;
import com.azure.core.http.HttpClient;
import com.azure.core.http.policy.ExponentialBackoffOptions;
import com.azure.core.http.policy.RetryOptions;
import com.azure.core.util.HttpClientOptions;
import com.azure.identity.ManagedIdentityCredential;
import com.azure.identity.ManagedIdentityCredentialBuilder;
import com.azure.security.keyvault.secrets.SecretClient;
import com.azure.security.keyvault.secrets.SecretClientBuilder;

/**
 * Propósito: con el perfil {@code azure}, leer los secretos de Azure Key Vault antes de crear cualquier bean.
 * Responsabilidades:
 * <ul>
 *   <li>Sin el perfil {@code azure} no hace nada: en local y en CI los secretos siguen llegando por {@code .env}
 *       y variables de entorno ({@code DB_PASSWORD}, {@code APP_JWT_SECRET}, {@code APP_GOOGLE_CLIENT_ID}).</li>
 *   <li>Con el perfil, se autentica con la <b>identidad administrada</b> (sin contraseñas ni archivos de
 *       credenciales), lee los secretos de {@link AzureSecret} y los agrega como la fuente de propiedades de
 *       mayor prioridad: el Key Vault manda sobre cualquier variable de entorno.</li>
 *   <li>Si algo falla, detiene el arranque con un {@link KeyVaultSecretsException} que explica qué falló;
 *       {@link KeyVaultFailureAnalyzer} lo muestra con qué revisar.</li>
 * </ul>
 * Referencia: Fase 4 del Sprint 4 (Key Vault); sección 12.
 *
 * <h2>Decisiones</h2>
 * <ul>
 *   <li>SDK de Azure directo y no Spring Cloud Azure: Spring Cloud Azure 7.x solo declara compatibilidad con
 *       Spring Boot 4.0.x y el proyecto usa 4.1.x. Son tres secretos leídos una vez al arrancar: el SDK alcanza.</li>
 *   <li>{@link ManagedIdentityCredential} y no {@code DefaultAzureCredential}: la cadena por defecto también
 *       probaría la sesión de la CLI de Azure o variables con secretos de cliente, y una máquina de desarrollo
 *       podría arrancar "en modo Azure" con credenciales personales sin que nadie lo note.</li>
 *   <li>Es un {@code EnvironmentPostProcessor} porque los secretos se necesitan antes que los beans: la
 *       conexión a PostgreSQL y el {@code JwtTokenService} leen sus propiedades al crearse. Corre después de
 *       {@link ConfigDataEnvironmentPostProcessor}, que es quien activa los perfiles y carga
 *       {@code application-azure.properties}.</li>
 *   <li>Reintentos y tiempos de espera configurables y cortos: fuera de Azure no hay identidad administrada, y el
 *       arranque debe fallar pronto, no quedarse esperando. La biblioteca de identidad (MSAL) tiene además sus
 *       propios reintentos contra el endpoint de identidad: en las pruebas, sin identidad, falla en unos 25 s.</li>
 * </ul>
 */
public class KeyVaultEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    /** Perfil que activa la lectura del Key Vault. Desactivado por defecto. */
    public static final String PROFILE = "azure";
    /** Nombre de la fuente de propiedades con los secretos (visible en /actuator/env si existiera). */
    public static final String PROPERTY_SOURCE_NAME = "azureKeyVault";

    static final String VAULT_URI_PROPERTY = "app.azure.key-vault.uri";
    static final String VAULT_URI_VARIABLE = "AZURE_KEY_VAULT_URI";
    static final String CLIENT_ID_PROPERTY = "app.azure.managed-identity.client-id";
    static final String TIMEOUT_PROPERTY = "app.azure.key-vault.timeout";
    static final String MAX_RETRIES_PROPERTY = "app.azure.key-vault.max-retries";
    static final String SCOPE_PROPERTY = "app.azure.key-vault.scope";

    private static final String HTTPS = "https";

    private final Log log;

    public KeyVaultEnvironmentPostProcessor(DeferredLogFactory logFactory) {
        this.log = logFactory.getLog(KeyVaultEnvironmentPostProcessor.class);
    }

    @Override
    public int getOrder() {
        return ConfigDataEnvironmentPostProcessor.ORDER + 1;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!environment.matchesProfiles(PROFILE)) {
            return;
        }
        String vaultUri = vaultUri(environment);
        Map<String, Object> secrets = KeyVaultSecretsLoader.load(vaultUri, secretReader(environment, vaultUri));
        environment.getPropertySources().addFirst(new MapPropertySource(PROPERTY_SOURCE_NAME, secrets));
        // Solo los nombres de las propiedades: nunca los valores.
        log.info("Secretos leídos del Key Vault " + vaultUri + " para " + secrets.keySet());
    }

    private static String vaultUri(ConfigurableEnvironment environment) {
        String vaultUri = environment.getProperty(VAULT_URI_PROPERTY, "").strip();
        if (vaultUri.isEmpty()) {
            throw KeyVaultSecretsException.missingVaultUri(VAULT_URI_PROPERTY, VAULT_URI_VARIABLE);
        }
        try {
            URI uri = new URI(vaultUri);
            if (!HTTPS.equals(uri.getScheme()) || uri.getHost() == null) {
                throw KeyVaultSecretsException.invalidVaultUri(vaultUri);
            }
        } catch (URISyntaxException e) {
            throw KeyVaultSecretsException.invalidVaultUri(vaultUri);
        }
        return vaultUri;
    }

    /** El cliente del SDK: identidad administrada, HttpClient del JDK y tiempos de espera configurados. */
    private static SecretReader secretReader(ConfigurableEnvironment environment, String vaultUri) {
        Binder binder = Binder.get(environment);
        Duration timeout = binder.bind(TIMEOUT_PROPERTY, Duration.class).orElseThrow(
                () -> new IllegalStateException("Falta " + TIMEOUT_PROPERTY + " en application-azure.properties"));
        int maxRetries = binder.bind(MAX_RETRIES_PROPERTY, Integer.class).orElseThrow(
                () -> new IllegalStateException("Falta " + MAX_RETRIES_PROPERTY + " en application-azure.properties"));
        String scope = binder.bind(SCOPE_PROPERTY, String.class).orElseThrow(
                () -> new IllegalStateException("Falta " + SCOPE_PROPERTY + " en application-azure.properties"));

        HttpClient http = HttpClient.createDefault(new HttpClientOptions()
                .setConnectTimeout(timeout).setResponseTimeout(timeout).setReadTimeout(timeout));

        ManagedIdentityCredentialBuilder credential = new ManagedIdentityCredentialBuilder()
                .httpClient(http).maxRetry(maxRetries);
        // Identidad asignada por el usuario: se indica su client id. Vacío = identidad asignada por el sistema.
        String clientId = environment.getProperty(CLIENT_ID_PROPERTY, "").strip();
        if (!clientId.isEmpty()) {
            credential.clientId(clientId);
        }

        ManagedIdentityCredential identity = credential.build();
        checkCredential(identity, scope, vaultUri);

        SecretClient client = new SecretClientBuilder()
                .vaultUrl(vaultUri)
                .credential(identity)
                .httpClient(http)
                .retryOptions(new RetryOptions(new ExponentialBackoffOptions().setMaxRetries(maxRetries)))
                .buildClient();
        return name -> client.getSecret(name).getValue();
    }

    /**
     * Pide un token a la identidad administrada ANTES de leer los secretos. El cliente de Key Vault primero
     * envía una solicitud sin token (para recibir el desafío de autenticación), así que sin este paso un
     * entorno sin identidad y un Key Vault inalcanzable darían el mismo error de red. Con él, la falta de
     * credenciales se informa como tal y no depende de que el Key Vault responda.
     */
    private static void checkCredential(TokenCredential identity, String scope, String vaultUri) {
        try {
            identity.getTokenSync(new TokenRequestContext().addScopes(scope));
        } catch (RuntimeException failure) {
            throw KeyVaultSecretsException.noCredential(vaultUri, failure);
        }
    }
}

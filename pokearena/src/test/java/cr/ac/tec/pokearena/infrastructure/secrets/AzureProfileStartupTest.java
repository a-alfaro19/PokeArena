package cr.ac.tec.pokearena.infrastructure.secrets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;

/**
 * Propósito: probar el arranque con y sin el perfil {@code azure}, con la configuración real
 * ({@code application.properties}, {@code application-azure.properties} y {@code spring.factories}).
 * Responsabilidades: comprobar que sin el perfil nada cambia (los secretos siguen llegando por variables de
 * entorno) y que con el perfil, sin dirección del Key Vault o sin identidad administrada, el arranque falla en
 * segundos con un mensaje claro.
 * Referencia: Fase 4 del Sprint 4 (Key Vault).
 *
 * <p>Arranca solo el entorno de Spring (una clase vacía, sin base ni servidor): el Key Vault se lee antes de
 * crear cualquier bean. No se prueba contra un Key Vault real.
 */
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Arranque con y sin el perfil azure")
class AzureProfileStartupTest {

    private static final String LOCAL_PASSWORD = "clave-local-de-prueba";
    /** Un Key Vault que no existe: sin identidad administrada, el arranque falla antes de intentar llegar a él. */
    private static final String FAKE_VAULT = "https://pokearena-prueba-inexistente.vault.azure.net/";
    /** Tope para el caso sin identidad: medido en unos 25 s, por los reintentos propios de MSAL contra IMDS. */
    private static final long MAX_SECONDS_WITHOUT_IDENTITY = 60;

    @Configuration(proxyBeanMethods = false)
    static class NoBeans {
    }

    @Test
    @DisplayName("Sin el perfil azure arranca, no consulta Azure y usa las variables de entorno")
    void withoutProfileUsesEnvironment() {
        try (ConfigurableApplicationContext context = app().run("--DB_PASSWORD=" + LOCAL_PASSWORD)) {
            assertThat(context.getEnvironment().getActiveProfiles()).doesNotContain(KeyVaultEnvironmentPostProcessor.PROFILE);
            assertThat(context.getEnvironment().getPropertySources()
                    .contains(KeyVaultEnvironmentPostProcessor.PROPERTY_SOURCE_NAME)).isFalse();
            assertThat(context.getEnvironment().getProperty("spring.datasource.password")).isEqualTo(LOCAL_PASSWORD);
        }
    }

    @Test
    @DisplayName("Con azure y sin AZURE_KEY_VAULT_URI no arranca y explica qué falta")
    void withProfileWithoutVaultUri(CapturedOutput output) {
        Throwable failure = catchThrowable(() -> app().profiles(KeyVaultEnvironmentPostProcessor.PROFILE)
                .run("--AZURE_KEY_VAULT_URI=").close());

        assertThat(failure).isInstanceOf(KeyVaultSecretsException.class)
                .hasMessageContaining("AZURE_KEY_VAULT_URI");
        // El FailureAnalyzer está registrado: Spring Boot muestra el mensaje claro y qué revisar.
        assertThat(output.getAll()).contains("APPLICATION FAILED TO START", "AZURE_KEY_VAULT_URI",
                "Key Vault Secrets User");
    }

    @Test
    @Timeout(value = MAX_SECONDS_WITHOUT_IDENTITY, unit = TimeUnit.SECONDS)
    @DisplayName("Con azure, con dirección pero sin identidad administrada, no arranca y explica que falta la credencial")
    void withProfileWithoutCredentials() {
        long start = System.nanoTime();

        Throwable failure = catchThrowable(() -> app().profiles(KeyVaultEnvironmentPostProcessor.PROFILE)
                .run("--AZURE_KEY_VAULT_URI=" + FAKE_VAULT, "--AZURE_CLIENT_ID=", "--AZURE_KEY_VAULT_TIMEOUT=PT2S",
                        "--AZURE_KEY_VAULT_MAX_RETRIES=0")
                .close());

        // Falla al pedir el token, antes de intentar llegar al Key Vault (que además no existe).
        assertThat(failure).isInstanceOf(KeyVaultSecretsException.class).hasMessageContaining(FAKE_VAULT)
                .hasMessageContaining("no se obtuvo una credencial de la identidad administrada");
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(
                Duration.ofSeconds(MAX_SECONDS_WITHOUT_IDENTITY));
    }

    private static SpringApplicationBuilder app() {
        return new SpringApplicationBuilder(NoBeans.class).web(WebApplicationType.NONE).bannerMode(Banner.Mode.OFF);
    }
}

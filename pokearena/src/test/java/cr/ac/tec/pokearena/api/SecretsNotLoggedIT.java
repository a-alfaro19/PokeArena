package cr.ac.tec.pokearena.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import com.nimbusds.jose.jwk.RSAKey;

import cr.ac.tec.pokearena.support.FakeGoogleIdentityServer;
import cr.ac.tec.pokearena.support.TestCards;
import cr.ac.tec.pokearena.support.TestPlayers;
import cr.ac.tec.pokearena.support.TestSecrets;
import tools.jackson.databind.json.JsonMapper;

/**
 * Propósito: demostrar que los logs nunca contienen secretos (Fase 2 del Sprint 4; sección 5.6: "No registres
 * tokens").
 * Responsabilidades: arrancar la aplicación con DEBUG en el código propio, en Spring Web (que imprime los
 * cuerpos de las solicitudes y respuestas) y en Hikari (que imprime su configuración), iniciar sesión con un
 * token de Google, usar el token emitido y enviar un token inválido, y comprobar que en toda la salida no
 * aparecen el idToken, el token de acceso, el secreto JWT ni la contraseña de la base.
 * Referencia: sección 5.6; Fase 2 del Sprint 4.
 *
 * <p>Usa su propio PostgreSQL, con una contraseña centinela única: la de las demás pruebas ("test") es una
 * palabra demasiado común para buscarla en la salida. Los niveles DEBUG se devuelven a su valor heredado al
 * terminar, para no llenar de ruido las pruebas que comparten la JVM.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "logging.level.cr.ac.tec.pokearena=DEBUG",
        "logging.level.org.springframework.web=DEBUG",
        "logging.level.com.zaxxer.hikari=DEBUG" })
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Los logs no contienen secretos")
class SecretsNotLoggedIT {

    private static final List<String> DEBUG_LOGGERS = List.of("cr.ac.tec.pokearena", "org.springframework.web",
            "com.zaxxer.hikari");
    private static final String CLIENT_ID = "pokearena-secretos.apps.googleusercontent.com";
    private static final String DB_PASSWORD = "CentinelaBD-" + UUID.randomUUID();
    private static final String JWT_SECRET = TestSecrets.randomJwtSecret();
    private static final String INVALID_ID_TOKEN = "idtoken-centinela-" + UUID.randomUUID();

    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("postgres:17-alpine")).withPassword(DB_PASSWORD);
    private static final FakeGoogleIdentityServer GOOGLE = FakeGoogleIdentityServer.start();
    private static final RSAKey GOOGLE_KEY = FakeGoogleIdentityServer.newKey();

    static {
        POSTGRES.start();
        GOOGLE.publish(GOOGLE_KEY);
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        // La contraseña llega por la misma propiedad que en producción (DB_PASSWORD -> spring.datasource.password).
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", () -> DB_PASSWORD);
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "3");
        registry.add("app.security.jwt-secret", () -> JWT_SECRET);
        registry.add("app.identity.google.client-id", () -> CLIENT_ID);
        registry.add("app.identity.google.jwks-uri", () -> GOOGLE.jwksUri().toString());
        registry.add("app.matchmaking.enabled", () -> false);
        registry.add("app.images.retry-interval", () -> "PT24H");
    }

    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();
    private final String subject = "secretos-" + UUID.randomUUID();

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @AfterEach
    void cleanUp() {
        List<UUID> ids = jdbc.queryForList(
                "SELECT player_id FROM player_identity WHERE provider = 'google' AND provider_subject = ?", UUID.class,
                subject);
        TestPlayers.delete(jdbc, ids);
        new TestCards(jdbc).reset();
    }

    @AfterAll
    static void restoreLevelsAndStop() {
        LoggingSystem logging = LoggingSystem.get(SecretsNotLoggedIT.class.getClassLoader());
        DEBUG_LOGGERS.forEach(logger -> logging.setLogLevel(logger, null));
        GOOGLE.close();
        POSTGRES.stop();
    }

    @Test
    @DisplayName("Ni el idToken, ni el token emitido, ni el secreto JWT, ni la contraseña de la base aparecen en los logs")
    void noSecretInLogs(CapturedOutput output) throws Exception {
        String idToken = FakeGoogleIdentityServer.token(GOOGLE_KEY, CLIENT_ID, Instant.now()).subject(subject).sign();

        HttpResponse<String> login = post("/api/v1/sesiones", Map.of("provider", "google", "idToken", idToken));
        assertThat(login.statusCode()).isEqualTo(200);
        String accessToken = json.readTree(login.body()).get("accessToken").asString();

        HttpResponse<String> decks = http.send(HttpRequest.newBuilder(uri("/api/v1/decks"))
                .header("Authorization", "Bearer " + accessToken).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(decks.statusCode()).isEqualTo(200);

        HttpResponse<String> rejected = post("/api/v1/sesiones",
                Map.of("provider", "google", "idToken", INVALID_ID_TOKEN));
        assertThat(rejected.statusCode()).isEqualTo(401);

        // La salida sí registró la actividad (si no, la prueba no demostraría nada)...
        assertThat(output).contains("Inicio de sesión playerId=").contains("Solicitud rechazada POST /api/v1/sesiones");
        // ...pero ningún secreto, ni completo ni por partes (la firma del JWT sola ya permitiría reconocerlo).
        String idTokenSignature = idToken.substring(idToken.lastIndexOf('.') + 1);
        String accessSignature = accessToken.substring(accessToken.lastIndexOf('.') + 1);
        assertThat(output.getAll())
                .doesNotContain(idToken).doesNotContain(idTokenSignature)
                .doesNotContain(accessToken).doesNotContain(accessSignature)
                .doesNotContain(INVALID_ID_TOKEN)
                .doesNotContain(JWT_SECRET)
                .doesNotContain(DB_PASSWORD);
    }

    private HttpResponse<String> post(String path, Map<String, String> body) throws Exception {
        return http.send(HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}

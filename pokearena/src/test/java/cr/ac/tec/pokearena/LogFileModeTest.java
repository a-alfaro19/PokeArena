package cr.ac.tec.pokearena;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.util.ContextInitializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Propósito: probar el modo de logs en archivo con la configuración real (Fase 2 del Sprint 4).
 * Responsabilidades: arrancar Spring Boot con {@code LOG_MODE=file} y un {@code LOG_DIR} temporal, y comprobar
 * que se activa el perfil {@code log-file}, que cada evento queda en el directorio dedicado como UNA línea JSON
 * con los campos del MDC ({@code requestId}, {@code playerId}) y que la consola no repite la línea.
 * Referencia: sección 5.6; {@code application-log-file.properties}.
 *
 * <p>Arranca solo la configuración y el sistema de logs (una clase vacía, sin base ni servidor). El sistema de
 * logs es global en la JVM: al terminar se vuelve a la configuración por defecto de Spring Boot, para que las
 * demás pruebas sigan escribiendo en la consola.
 */
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Modo de logs en archivo")
class LogFileModeTest {

    private static final String EVENT = "Evento de prueba del modo archivo";

    @Configuration(proxyBeanMethods = false)
    static class NoBeans {
    }

    /**
     * Vuelve al estado previo a Spring: {@code cleanUp} marca el sistema como NO inicializado, {@code reset}
     * detiene los appenders (cierra el archivo, que Windows no deja borrar abierto) y Logback se autoconfigura
     * con su consola por defecto. No se usa
     * {@code LoggingSystem.initialize}: dejaría la marca de "ya inicializado" y la siguiente aplicación de
     * Spring Boot de la JVM no aplicaría su propia configuración de logs.
     */
    @AfterEach
    void restoreDefaultLogging() throws Exception {
        LoggingSystem.get(getClass().getClassLoader()).cleanUp();
        LoggerContext logback = (LoggerContext) LoggerFactory.getILoggerFactory();
        logback.reset();
        new ContextInitializer(logback).autoConfig();
    }

    @Test
    @DisplayName("LOG_MODE=file escribe una línea JSON por evento en LOG_DIR, con requestId y playerId, y no en la consola")
    void writesJsonLinesToDedicatedDirectory(@TempDir Path logDir, CapturedOutput output) throws Exception {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(NoBeans.class)
                .web(WebApplicationType.NONE).bannerMode(Banner.Mode.OFF)
                .run("--LOG_MODE=file", "--LOG_DIR=" + logDir, "--HOSTNAME=prueba")) {
            assertThat(context.getEnvironment().getActiveProfiles()).contains("log-file");
            try (MDC.MDCCloseable request = MDC.putCloseable("requestId", "req-prueba");
                    MDC.MDCCloseable player = MDC.putCloseable("playerId", "jugador-prueba")) {
                LoggerFactory.getLogger("cr.ac.tec.pokearena.prueba").info(EVENT);
            }
        }

        Path file = logDir.resolve("prueba.log");
        assertThat(file).exists();
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        JsonMapper json = JsonMapper.builder().build();
        // Todas las líneas son JSON válido (apto para otra herramienta) y una de ellas es el evento.
        List<JsonNode> events = lines.stream().filter(line -> !line.isBlank()).map(json::readTree).toList();
        JsonNode event = events.stream().filter(node -> EVENT.equals(textOf(node, "message"))).findFirst()
                .orElseThrow(() -> new AssertionError("No se encontró el evento en " + lines));
        assertThat(textOf(event, "requestId")).isEqualTo("req-prueba");
        assertThat(textOf(event, "playerId")).isEqualTo("jugador-prueba");
        assertThat(textOf(event, "@timestamp")).isNotBlank();
        // La consola está apagada en modo archivo: el evento no se escribe dos veces.
        assertThat(output.getAll()).doesNotContain(EVENT);
    }

    @Test
    @DisplayName("Sin LOG_MODE el modo es consola: perfil log-console y ningún archivo")
    void consoleIsDefault(@TempDir Path logDir) throws Exception {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(NoBeans.class)
                .web(WebApplicationType.NONE).bannerMode(Banner.Mode.OFF)
                .run("--LOG_DIR=" + logDir)) {
            assertThat(context.getEnvironment().getActiveProfiles()).contains("log-console")
                    .doesNotContain("log-file");
        }
        try (Stream<Path> files = Files.list(logDir)) {
            assertThat(files).isEmpty();
        }
    }

    private static String textOf(JsonNode node, String field) {
        JsonNode value = node.findValue(field);
        return value == null ? null : value.asString();
    }
}

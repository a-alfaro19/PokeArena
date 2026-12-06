package cr.ac.tec.pokearena.api.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import cr.ac.tec.pokearena.infrastructure.config.JobLogContext;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Propósito: probar los identificadores de log de cada solicitud (sección 5.6; Fase 2 del Sprint 4).
 * Responsabilidades: comprobar que durante la solicitud el MDC tiene {@code requestId} y {@code correlationId},
 * que el {@code requestId} es propio de cada solicitud aunque el cliente repita su correlación, y que al
 * terminar el MDC queda limpio, incluido el {@code playerId} que agrega la autorización.
 * Referencia: sección 5.6.
 */
@DisplayName("Identificadores de log de la solicitud")
class CorrelationIdFilterTest {

    private final CorrelationIdFilter filter = new CorrelationIdFilter();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    @DisplayName("Sin encabezado, requestId y correlationId valen lo mismo y están en el MDC durante la solicitud")
    void withoutHeader() throws Exception {
        Map<String, String> seen = run(new MockHttpServletRequest("GET", "/api/v1/decks"));

        assertThat(seen.get(CorrelationIdFilter.MDC_REQUEST_ID)).isNotBlank();
        assertThat(seen.get(CorrelationIdFilter.MDC_KEY)).isEqualTo(seen.get(CorrelationIdFilter.MDC_REQUEST_ID));
    }

    @Test
    @DisplayName("Con X-Correlation-Id válido, la correlación es la del cliente y el requestId es nuevo en cada solicitud")
    void requestIdIsUniqueEvenWithSameCorrelation() throws Exception {
        Map<String, String> first = run(withHeader("cliente-123"));
        Map<String, String> second = run(withHeader("cliente-123"));

        assertThat(first.get(CorrelationIdFilter.MDC_KEY)).isEqualTo("cliente-123");
        assertThat(second.get(CorrelationIdFilter.MDC_KEY)).isEqualTo("cliente-123");
        assertThat(first.get(CorrelationIdFilter.MDC_REQUEST_ID))
                .isNotEqualTo(second.get(CorrelationIdFilter.MDC_REQUEST_ID));
    }

    @Test
    @DisplayName("Al terminar, el MDC queda sin requestId, correlationId ni playerId")
    void mdcIsClearedAfterRequest() throws Exception {
        run(new MockHttpServletRequest("GET", "/api/v1/decks"));

        assertThat(MDC.get(CorrelationIdFilter.MDC_REQUEST_ID)).isNull();
        assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
        assertThat(MDC.get(CorrelationIdFilter.MDC_PLAYER_ID)).isNull();
    }

    @Test
    @DisplayName("Las tareas programadas usan la misma clave requestId que las solicitudes HTTP")
    void jobsUseSameKey() {
        assertThat(JobLogContext.MDC_REQUEST_ID).isEqualTo(CorrelationIdFilter.MDC_REQUEST_ID);
        try (MDC.MDCCloseable context = JobLogContext.open("prueba")) {
            assertThat(MDC.get(CorrelationIdFilter.MDC_REQUEST_ID)).startsWith("prueba-");
        }
        assertThat(MDC.get(CorrelationIdFilter.MDC_REQUEST_ID)).isNull();
    }

    private static MockHttpServletRequest withHeader(String correlationId) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/decks");
        request.addHeader(CorrelationIdFilter.HEADER, correlationId);
        return request;
    }

    /** Ejecuta el filtro y devuelve lo que había en el MDC dentro de la cadena, con un playerId simulado. */
    private Map<String, String> run(MockHttpServletRequest request) throws Exception {
        Map<String, String> seen = new HashMap<>();
        HttpServlet servlet = new HttpServlet() {
            @Override
            protected void service(HttpServletRequest req, HttpServletResponse resp) {
                seen.put(CorrelationIdFilter.MDC_KEY, MDC.get(CorrelationIdFilter.MDC_KEY));
                seen.put(CorrelationIdFilter.MDC_REQUEST_ID, MDC.get(CorrelationIdFilter.MDC_REQUEST_ID));
                // Lo que haría AuthorizationInterceptor con una sesión válida.
                MDC.put(CorrelationIdFilter.MDC_PLAYER_ID, "jugador-1");
            }
        };
        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain(servlet));
        return seen;
    }
}

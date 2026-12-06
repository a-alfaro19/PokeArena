package cr.ac.tec.pokearena.api.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.event.Level;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import cr.ac.tec.pokearena.api.web.CorrelationIdFilter;
import cr.ac.tec.pokearena.domain.error.DomainException;
import cr.ac.tec.pokearena.domain.error.ErrorType;
import cr.ac.tec.pokearena.domain.error.IdempotencyConflictException;
import cr.ac.tec.pokearena.domain.error.LocationsUnavailableException;
import cr.ac.tec.pokearena.domain.error.ThumbnailGenerationException;
import cr.ac.tec.pokearena.support.SampleDomainErrors;

/**
 * Propósito: probar el manejador global sin servidor (complementa {@code ApiErrorHandlerIT}).
 * Responsabilidades: comprobar que cada error de dominio sale con su status del catálogo, su tipo y el
 * correlationId, y que una excepción inesperada (incluidas las señales internas que escaparan) sale como
 * INTERNAL_ERROR 500 con un detalle fijo que no revela el mensaje interno.
 * Referencia: sección 5.3 (formato único) y 5.6 (correlationId).
 */
@DisplayName("Manejador global de errores (sin servidor)")
class ApiErrorHandlerTest {

    private static final String CORRELATION_ID = "prueba-123";
    private static final String INTERNAL_DETAIL = "detalle interno que no debe salir";

    private final ApiErrorHandler handler = new ApiErrorHandler("5MB");

    @ParameterizedTest(name = "{0}")
    @EnumSource(ErrorType.class)
    @DisplayName("Cada error de dominio sale con su status, su tipo, su mensaje y el correlationId")
    void domainErrors(ErrorType type) {
        DomainException error = SampleDomainErrors.of(type);

        ResponseEntity<ApiError> response = handler.handleDomain(error, request());

        assertThat(response.getStatusCode()).isEqualTo(ApiErrorCatalog.of(type).status());
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(response.getHeaders().getFirst(CorrelationIdFilter.HEADER)).isEqualTo(CORRELATION_ID);
        ApiError body = response.getBody();
        assertThat(body.type()).isEqualTo(type.name());
        assertThat(body.status()).isEqualTo(response.getStatusCode().value());
        assertThat(body.detail()).isEqualTo(error.getMessage());
        assertThat(body.correlationId()).isEqualTo(CORRELATION_ID);
    }

    static Stream<RuntimeException> unexpected() {
        return Stream.of(
                new IllegalStateException(INTERNAL_DETAIL),
                new RuntimeException(INTERNAL_DETAIL),
                new IdempotencyConflictException(INTERNAL_DETAIL, null),
                new ThumbnailGenerationException(INTERNAL_DETAIL, null),
                new LocationsUnavailableException());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unexpected")
    @DisplayName("Una excepción inesperada o una señal interna que escapa es 500 INTERNAL_ERROR sin detalles internos")
    void unexpectedIsGenericInternalError(RuntimeException failure) {
        ResponseEntity<ApiError> response = handler.handleUnexpected(failure, request());

        assertThat(response.getStatusCode().value()).isEqualTo(500);
        ApiError body = response.getBody();
        assertThat(body.type()).isEqualTo(ApiErrorCatalog.HttpErrorType.INTERNAL_ERROR.name());
        assertThat(body.detail()).doesNotContain(INTERNAL_DETAIL).doesNotContain(failure.getClass().getSimpleName());
        assertThat(body.field()).isNull();
        assertThat(body.correlationId()).isEqualTo(CORRELATION_ID);
    }

    @Test
    @DisplayName("Niveles de log: WARN para 401, 403, clave reutilizada y 5xx de dominio; INFO para el resto")
    void logLevels() {
        assertThat(ApiErrorHandler.levelFor(ErrorType.NOT_AUTHENTICATED)).isEqualTo(Level.WARN);
        assertThat(ApiErrorHandler.levelFor(ErrorType.INVALID_IDENTITY_TOKEN)).isEqualTo(Level.WARN);
        assertThat(ApiErrorHandler.levelFor(ErrorType.FORBIDDEN)).isEqualTo(Level.WARN);
        assertThat(ApiErrorHandler.levelFor(ErrorType.IDEMPOTENCY_KEY_REUSED)).isEqualTo(Level.WARN);
        assertThat(ApiErrorHandler.levelFor(ErrorType.IDENTITY_PROVIDER_UNAVAILABLE)).isEqualTo(Level.WARN);
        assertThat(ApiErrorHandler.levelFor(ErrorType.INVALID_FIELD)).isEqualTo(Level.INFO);
        assertThat(ApiErrorHandler.levelFor(ErrorType.DECK_NOT_FOUND)).isEqualTo(Level.INFO);
        assertThat(ApiErrorHandler.levelFor(ErrorType.INSUFFICIENT_CUBES)).isEqualTo(Level.INFO);
    }

    @Test
    @DisplayName("Sin correlationId (el filtro no corrió) la respuesta sigue siendo válida y no inventa uno")
    void worksWithoutCorrelationId() {
        ResponseEntity<ApiError> response = handler.handleUnexpected(new RuntimeException(INTERNAL_DETAIL),
                new MockHttpServletRequest("GET", "/api/v1/algo"));

        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(response.getBody().correlationId()).isNull();
    }

    private static MockHttpServletRequest request() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/busquedas");
        request.setAttribute(CorrelationIdFilter.REQUEST_ATTRIBUTE, CORRELATION_ID);
        return request;
    }
}

package cr.ac.tec.pokearena.infrastructure.config;

import java.util.UUID;

import org.slf4j.MDC;

/**
 * Propósito: dar a cada ejecución de una tarea programada su propio {@code requestId} en el MDC (sección 5.6;
 * Fase 2 del Sprint 4: "requestId en todas las líneas").
 * Responsabilidades: generar el identificador {@code <tarea>-<uuid>}, ponerlo en el MDC durante la ejecución
 * y quitarlo al cerrar, para que el hilo del planificador no lo arrastre a la siguiente.
 * Referencia: sección 5.6.
 *
 * <p>La clave debe ser la misma que usa {@code api.web.CorrelationIdFilter.MDC_REQUEST_ID} para las
 * solicitudes HTTP. No se importa de allí porque la infraestructura no puede depender de la API (regla 4 de
 * 4.2); {@code JobLogContextTest} comprueba que ambas coinciden.
 */
public final class JobLogContext {

    /** Clave del MDC; igual a {@code CorrelationIdFilter.MDC_REQUEST_ID}. */
    public static final String MDC_REQUEST_ID = "requestId";

    private JobLogContext() {
    }

    /**
     * Abre el contexto de una ejecución. Uso: {@code try (var context = JobLogContext.open("matchmaking")) {...}}.
     *
     * @param job nombre corto de la tarea, que encabeza el identificador
     */
    public static MDC.MDCCloseable open(String job) {
        return MDC.putCloseable(MDC_REQUEST_ID, job + "-" + UUID.randomUUID());
    }
}

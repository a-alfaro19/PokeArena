package cr.ac.tec.pokearena.api.web;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Propósito: dar a cada solicitud sus identificadores de log (sección 5.6; Fase 2 del Sprint 4).
 * Responsabilidades: generar un {@code requestId} propio de esta solicitud; tomar {@code X-Correlation-Id}
 * si es válido o usar el mismo {@code requestId} como correlación; ponerlos en el MDC (así aparecen en cada
 * línea de log), en atributos de la solicitud (para el cuerpo de los errores) y el de correlación en el
 * encabezado de la respuesta. Al terminar limpia también {@link #MDC_PLAYER_ID}, que agrega la autorización.
 * Referencia: sección 5.6.
 *
 * <p>Decisiones:
 * <ul>
 *   <li>Es el primer filtro ({@code HIGHEST_PRECEDENCE}): todo lo que se registre después, incluida
 *       la seguridad, ya lleva el identificador.</li>
 *   <li>Un valor recibido solo se acepta si tiene caracteres seguros y una longitud acotada. Si no,
 *       se genera uno nuevo: así un cliente no puede inyectar texto en los logs.</li>
 *   <li>El identificador también se guarda como atributo de la solicitud porque el MDC se limpia al
 *       terminar el filtro, y el despacho de error de Tomcat ({@code /error}) ocurre después.</li>
 *   <li>Dos identificadores con roles distintos: {@code requestId} siempre lo genera el servidor y es único
 *       por solicitud (sirve para separar dos reintentos del mismo cliente); {@code correlationId} puede
 *       venir del cliente para seguir una operación a través de varias solicitudes. Sin encabezado, ambos
 *       valen lo mismo. El contrato ({@code ApiError.correlationId}) no cambia.</li>
 * </ul>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdFilter extends OncePerRequestFilter {

    /** Encabezado de entrada y de salida. */
    public static final String HEADER = "X-Correlation-Id";

    /** Clave en el MDC; es el nombre del campo en los logs JSON. */
    public static final String MDC_KEY = "correlationId";

    /** Clave en el MDC del identificador propio de la solicitud, generado por el servidor. */
    public static final String MDC_REQUEST_ID = "requestId";

    /**
     * Clave en el MDC del jugador autenticado. La pone {@code AuthorizationInterceptor} después de verificar
     * el token; este filtro la quita al terminar, para que no pase a otra solicitud del mismo hilo.
     */
    public static final String MDC_PLAYER_ID = "playerId";

    /** Atributo de la solicitud donde queda el {@code requestId}. */
    public static final String REQUEST_ID_ATTRIBUTE = CorrelationIdFilter.class.getName() + ".requestId";

    /** Atributo de la solicitud donde queda el identificador. */
    public static final String REQUEST_ATTRIBUTE = CorrelationIdFilter.class.getName() + ".correlationId";

    // Largo máximo aceptado de un identificador recibido; un UUID mide 36.
    private static final int MAX_LENGTH = 64;
    private static final Pattern SAFE_VALUE = Pattern.compile("[A-Za-z0-9._-]{1," + MAX_LENGTH + "}");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = UUID.randomUUID().toString();
        String correlationId = acceptOrDefault(request.getHeader(HEADER), requestId);

        // Se publica antes de seguir para que esté presente aunque la solicitud termine en error.
        request.setAttribute(REQUEST_ATTRIBUTE, correlationId);
        request.setAttribute(REQUEST_ID_ATTRIBUTE, requestId);
        response.setHeader(HEADER, correlationId);
        MDC.put(MDC_KEY, correlationId);
        MDC.put(MDC_REQUEST_ID, requestId);
        try {
            chain.doFilter(request, response);
        } finally {
            // El hilo vuelve al pool de Tomcat: no debe arrastrar los identificadores a otra solicitud.
            MDC.remove(MDC_KEY);
            MDC.remove(MDC_REQUEST_ID);
            MDC.remove(MDC_PLAYER_ID);
        }
    }

    /**
     * Devuelve el identificador de la solicitud, o {@code null} si el filtro no se ejecutó.
     */
    public static String currentId(HttpServletRequest request) {
        Object value = request.getAttribute(REQUEST_ATTRIBUTE);
        return value instanceof String id ? id : MDC.get(MDC_KEY);
    }

    /** Devuelve el {@code requestId} de la solicitud, o {@code null} si el filtro no se ejecutó. */
    public static String currentRequestId(HttpServletRequest request) {
        Object value = request.getAttribute(REQUEST_ID_ATTRIBUTE);
        return value instanceof String id ? id : MDC.get(MDC_REQUEST_ID);
    }

    private static String acceptOrDefault(String received, String fallback) {
        if (received != null && SAFE_VALUE.matcher(received).matches()) {
            return received;
        }
        return fallback;
    }
}

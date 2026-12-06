package cr.ac.tec.pokearena.domain.error;

/**
 * Propósito: señal interna de que las ubicaciones disponibles no alcanzan para preparar una partida
 * (sección 7.3; diagrama A.14, pasos 2 y 3).
 * Responsabilidades: avisar desde {@code LocationSelectionRules} a quien inició la partida, para que
 * revierta la transacción y decida cómo seguir.
 * Referencia: secciones 5.3 y 7.3.
 *
 * <p><b>Por qué no es una {@link DomainException}:</b> la misma causa tiene consecuencias distintas según
 * quién la vea, así que no tiene un único tipo ni status HTTP:
 * <ul>
 *   <li>Al aceptar el bot, {@code AcceptBotMatchUseCase} la traduce a {@code MATCH_PREPARATION_FAILED} (409).</li>
 *   <li>En el emparejador no llega a ningún cliente: {@code RunMatchmakingUseCase} marca el aviso en las dos
 *       búsquedas y las reintenta después de {@code app.matchmaking.failure-retry-delay}.</li>
 * </ul>
 * Si escapara sin traducirse sería un defecto, y el manejador global la informaría como INTERNAL_ERROR.
 * No lleva mensaje: nunca se muestra, y quien la atiende arma el suyo.
 */
public final class LocationsUnavailableException extends RuntimeException {
}

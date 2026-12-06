package cr.ac.tec.pokearena.api.dto;

import cr.ac.tec.pokearena.api.dto.SessionResponse.PlayerResponse;
import cr.ac.tec.pokearena.application.dto.LoginResult;

/**
 * Propósito: respuesta HTTP del inicio de sesión con proveedor (sección 8.1, paso 8).
 * Responsabilidades: entregar las credenciales propias, los datos del jugador, si fue su primer ingreso y
 * el estado de su colección inicial junto con su mensaje.
 * Referencia: sección 8.1, paso 8, y diagrama A.4 (mensaje 19).
 *
 * <p>Los campos de la sesión y {@code initialCollection} tienen la misma forma que {@link SessionResponse}
 * (credenciales de prueba), así la interfaz las trata igual.
 *
 * @param accessToken       token para {@code Authorization: Bearer}
 * @param tokenType         siempre {@code Bearer}
 * @param expiresIn         segundos de validez del token
 * @param player            jugador dueño de la sesión
 * @param firstLogin        {@code true} solo en el ingreso que creó la cuenta
 * @param initialCollection estado de la colección inicial y su mensaje
 */
public record LoginResponse(String accessToken, String tokenType, long expiresIn, PlayerResponse player,
        boolean firstLogin, InitialCollectionResponse initialCollection) {

    public static LoginResponse from(LoginResult result) {
        SessionResponse session = SessionResponse.from(result.session(), result.initialCollection());
        return new LoginResponse(session.accessToken(), session.tokenType(), session.expiresIn(), session.player(),
                result.firstLogin(), session.initialCollection());
    }

    /** El token de acceso nunca aparece en logs (Spring Web imprime el cuerpo en DEBUG). */
    @Override
    public String toString() {
        return "LoginResponse[tokenType=" + tokenType + ", expiresIn=" + expiresIn + ", player=" + player
                + ", firstLogin=" + firstLogin + ", initialCollection=" + initialCollection + "]";
    }
}

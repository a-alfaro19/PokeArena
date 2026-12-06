package cr.ac.tec.pokearena.application.usecase;

import cr.ac.tec.pokearena.application.dto.DevSessionResult;
import cr.ac.tec.pokearena.application.dto.Session;
import cr.ac.tec.pokearena.application.port.AuthenticatedUser;
import cr.ac.tec.pokearena.application.port.InitialCollectionDelivery;
import cr.ac.tec.pokearena.application.port.InitialCollectionStatus;
import cr.ac.tec.pokearena.application.port.TokenIssuer;
import cr.ac.tec.pokearena.domain.error.AuthorizationException;
import cr.ac.tec.pokearena.domain.model.Player;
import cr.ac.tec.pokearena.domain.model.PlayerAccount;
import cr.ac.tec.pokearena.domain.model.ProviderIdentity;
import cr.ac.tec.pokearena.domain.model.Role;

/**
 * Propósito: emitir credenciales de prueba para ADMIN o PLAYER (sección 5.2, solo perfil dev).
 * Responsabilidades: obtener un jugador REAL con proveedor {@code dev}, por la misma vía que el
 * inicio de sesión ({@link PlayerAccountService}), entregar la colección inicial al jugador de prueba
 * de rol PLAYER (también por la misma vía, sin impedir la sesión si falla), emitir sus credenciales e
 * informar el estado de la colección con el mismo significado que el inicio de sesión (sección 8.1, paso 8).
 * Referencia: secciones 5.2 y 8.1 (paso 6).
 *
 * <p>El rol del jugador de prueba no lo elige este caso de uso: sale de {@code app.admin.identities},
 * igual que para cualquier cuenta. El perfil dev declara {@code dev:dev-admin} como administrador.
 * Así se prueba la misma regla que usará el inicio de sesión con Google.
 */
public class IssueDevSessionUseCase {

    // Logger de Java (java.lang.System.Logger): la aplicación no depende de una biblioteca de logs;
    // Spring Boot lo redirige al mismo log, con el MDC (requestId, playerId).
    private static final System.Logger LOG = System.getLogger(IssueDevSessionUseCase.class.getName());

    /** Identificador en el proveedor dev del administrador de prueba. */
    public static final String DEV_ADMIN_SUBJECT = "dev-admin";

    /** Identificador en el proveedor dev del jugador de prueba. */
    public static final String DEV_PLAYER_SUBJECT = "dev-player";

    private final PlayerAccountService accounts;
    private final NonBlockingInitialCollection initialCollection;
    private final TokenIssuer tokenIssuer;

    public IssueDevSessionUseCase(PlayerAccountService accounts, InitialCollectionDelivery initialCollection,
            TokenIssuer tokenIssuer) {
        this.accounts = accounts;
        this.initialCollection = new NonBlockingInitialCollection(initialCollection);
        this.tokenIssuer = tokenIssuer;
    }

    /**
     * Abre una sesión de prueba.
     *
     * @return la sesión y el estado de la colección inicial; el estado es {@code null} para el
     *         administrador de prueba, que no recibe colección
     */
    public DevSessionResult execute(Role requestedRole) {
        // Cada rol pedido corresponde a una identidad fija del proveedor dev: así dos llamadas con el
        // mismo rol reutilizan el mismo jugador en lugar de crear otro.
        boolean admin = requestedRole == Role.ADMIN;
        ProviderIdentity identity = new ProviderIdentity(ProviderIdentity.DEV_PROVIDER,
                admin ? DEV_ADMIN_SUBJECT : DEV_PLAYER_SUBJECT);
        PlayerAccount account = accounts.findOrCreateAccount(identity,
                admin ? "Administrador de prueba" : "Jugador de prueba", null);
        Player player = account.player();

        // Si la configuración no le da a la identidad el rol pedido, no se entregan credenciales con un rol
        // distinto al solicitado: es un 403 (FORBIDDEN), y el mensaje dice qué configuración revisar.
        if (player.role() != requestedRole) {
            throw AuthorizationException.forbidden("La identidad de prueba " + identity.subject() + " tiene el rol "
                    + player.role() + " y se pidió " + requestedRole + ". Revise app.admin.identities del perfil dev.");
        }

        // El jugador de prueba recibe la colección inicial por la misma vía que el inicio de sesión, para
        // que las demostraciones del catálogo tengan cartas propias. Su resultado viaja en la respuesta,
        // igual que en el inicio de sesión (así la interfaz puede confirmar ALREADY_DELIVERED), y una falla
        // no impide abrir la sesión de prueba (PENDING_ERROR). El administrador de prueba no la recibe. Si la
        // cuenta ya la tiene DELIVERED, no se invoca la entrega (ALREADY_DELIVERED), igual que en el ingreso.
        InitialCollectionStatus collection = admin ? null : initialCollection.deliver(account);

        Session session = new Session(player, tokenIssuer.issue(new AuthenticatedUser(player.id(), player.role())));
        LOG.log(System.Logger.Level.INFO, () -> "Sesión de prueba emitida playerId=" + player.id() + " role="
                + player.role() + " initialCollection=" + collection);
        return new DevSessionResult(session, collection);
    }
}

package cr.ac.tec.pokearena.application.usecase;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import cr.ac.tec.pokearena.application.dto.IdempotentRequest;
import cr.ac.tec.pokearena.application.dto.IdempotentResult;
import cr.ac.tec.pokearena.application.dto.MatchSearchDetails;
import cr.ac.tec.pokearena.application.dto.StartMatchSearchCommand;
import cr.ac.tec.pokearena.application.port.Clock;
import cr.ac.tec.pokearena.application.port.UnitOfWork;
import cr.ac.tec.pokearena.domain.error.AuthenticationException;
import cr.ac.tec.pokearena.domain.error.DeckException;
import cr.ac.tec.pokearena.domain.error.IdempotencyConflictException;
import cr.ac.tec.pokearena.domain.error.MatchSearchException;
import cr.ac.tec.pokearena.domain.error.ValidationException;
import cr.ac.tec.pokearena.domain.model.MatchContext;
import cr.ac.tec.pokearena.domain.model.MatchSearch;
import cr.ac.tec.pokearena.domain.model.MatchmakingPlayer;
import cr.ac.tec.pokearena.domain.repository.ActiveMatchLookup;
import cr.ac.tec.pokearena.domain.repository.DeckRepository;
import cr.ac.tec.pokearena.domain.repository.MatchSearchRepository;
import cr.ac.tec.pokearena.domain.repository.PlayerCardRepository;
import cr.ac.tec.pokearena.domain.repository.PlayerRepository;
import cr.ac.tec.pokearena.domain.rule.BotOfferRules;
import cr.ac.tec.pokearena.domain.rule.DeckRules;
import cr.ac.tec.pokearena.domain.rule.MatchSearchRules;

/**
 * Propósito: caso de uso de la historia 4.1.1 "Buscar partida" (alta de una búsqueda clasificatoria).
 * Responsabilidades: orquestar, en el orden del diagrama A.9, la idempotencia, la validación de la solicitud y
 * del deck, la reutilización de una espera vigente, las reglas de entrada (partida activa y saldo de cubos) y
 * la inserción de la espera junto con su respuesta idempotente, resolviendo los conflictos con reintentos
 * simultáneos.
 * Referencia: Anexo A.9; secciones 5.4 (idempotencia) y 7.2.1 (apuesta máxima).
 *
 * <h2>Un método por responsabilidad (Refactory SP3)</h2>
 * {@link #execute} solo encadena los pasos de A.9; cada uno es un método con una sola responsabilidad:
 * <ol>
 *   <li>{@link #validate} (validación): {@code deckId} y contexto, en el orden de A.9.</li>
 *   <li>{@link #checkDeckPlayable} (consulta y regla de dominio): el deck es del jugador y sigue siendo jugable
 *       con su colección actual (UNA consulta {@code findOwnedCards}).</li>
 *   <li>{@link #reuseOpenSearch} (consulta): una espera vigente equivalente se devuelve con 200.</li>
 *   <li>{@link #replayIfAlreadyMatched} (regla de dominio): con partida activa, solo se repite una respuesta
 *       ya confirmada para esta clave; si no, ACTIVE_MATCH_EXISTS.</li>
 *   <li>{@link #eligiblePlayer} (consulta y regla de dominio): la cuenta existe y tiene los cubos mínimos.</li>
 *   <li>{@link #insertSearch} (persistencia): la espera y su respuesta en una transacción, y la resolución de
 *       los conflictos después del rollback.</li>
 * </ol>
 * El comportamiento observable no cambió; los nombres anteriores y nuevos están en
 * {@code docs/refactor-sp3-cambios.md}.
 */
public class StartMatchSearchUseCase {

    // Logger de Java (java.lang.System.Logger): la aplicación no depende de una biblioteca de logs;
    // Spring Boot lo redirige al mismo log, con el MDC (requestId, playerId).
    private static final System.Logger LOG = System.getLogger(StartMatchSearchUseCase.class.getName());
    private static final int EXISTING_SEARCH_STATUS = 200;
    private static final MatchContext CONTEXT = MatchContext.RANKED;

    private final IdempotencyGuard keys;
    private final DeckRepository decks;
    private final PlayerCardRepository cards;
    private final MatchSearchRepository searches;
    private final ActiveMatchLookup matches;
    private final PlayerRepository players;
    private final MatchSearchRules rules;
    private final BotOfferRules botOffer;
    private final UnitOfWork unitOfWork;
    private final Clock clock;
    private final long pollSeconds;

    public StartMatchSearchUseCase(IdempotencyGuard keys, DeckRepository decks, PlayerCardRepository cards,
            MatchSearchRepository searches, ActiveMatchLookup matches, PlayerRepository players, MatchSearchRules rules,
            BotOfferRules botOffer, UnitOfWork unitOfWork, Clock clock, Duration pollInterval) {
        this.keys = keys;
        this.decks = decks;
        this.cards = cards;
        this.searches = searches;
        this.matches = matches;
        this.players = players;
        this.rules = rules;
        this.botOffer = botOffer;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
        this.pollSeconds = MatchSearchDetails.pollSeconds(pollInterval);
    }

    public IdempotentResult<MatchSearchDetails> execute(IdempotentRequest request, StartMatchSearchCommand command) {
        // A.9: una respuesta ya confirmada se repite aunque después cambie el estado del jugador.
        var previous = keys.findPrevious(request, MatchSearchDetails.class);
        if (previous.isPresent()) {
            return previous.get();
        }

        // A.9: la sesión determina el titular y el deck se vuelve a validar con la colección actual.
        UUID playerId = request.key().userId();
        long deckId = validate(command);
        checkDeckPlayable(playerId, deckId);

        // A.9: atender una espera vigente antes de evaluar la partida activa o el saldo.
        var reused = reuseOpenSearch(request, playerId, deckId);
        if (reused.isPresent()) {
            return reused.get();
        }
        var replayed = replayIfAlreadyMatched(request, playerId);
        if (replayed.isPresent()) {
            return replayed.get();
        }
        MatchmakingPlayer player = eligiblePlayer(playerId);

        // A.9: confirmar la búsqueda y su respuesta juntas.
        return insertSearch(request, playerId, deckId, player);
    }

    /** Validación: se conserva el orden de A.9, el deck omitido tiene prioridad sobre el contexto inválido. */
    private static long validate(StartMatchSearchCommand command) {
        if (command.deckId() == null) {
            throw ValidationException.missingField("deckId", "Debes seleccionar un deck.");
        }
        if (command.deckId() < 1) {
            throw ValidationException.invalidField("deckId", "El identificador del deck debe ser positivo.", null);
        }
        if (!CONTEXT.name().equals(command.context())) {
            throw ValidationException.invalidField("context", "Selecciona el contexto clasificatorio.",
                    List.of(CONTEXT.name()));
        }
        return command.deckId();
    }

    /**
     * Consulta y regla de dominio: el deck existe y es del jugador (DECK_NOT_FOUND si no), y todas sus cartas
     * siguen en la colección (INVALID_DECK si no). Una sola consulta por las cartas poseídas.
     */
    private void checkDeckPlayable(UUID playerId, long deckId) {
        var deck = decks.findByIdAndPlayer(deckId, playerId)
                .orElseThrow(() -> DeckException.notFound("El deck no existe o no te pertenece."));
        var codes = deck.cardCodes();
        var owned = cards.findOwnedCards(playerId, codes).stream()
                .map(card -> card.stored().card().code().value()).toList();
        DeckRules.validateForPlay(codes, owned).ifPresent(reason -> {
            throw MatchSearchException.invalidDeck(reason);
        });
    }

    /** Consulta: si el jugador ya espera con el mismo deck, se devuelve esa espera (200), sin crear otra. */
    private Optional<IdempotentResult<MatchSearchDetails>> reuseOpenSearch(IdempotentRequest request, UUID playerId,
            long deckId) {
        return searches.findOpenByPlayer(playerId).map(open ->
                // Otro intento con esta clave pudo confirmar entre ambas lecturas.
                keys.findPrevious(request, MatchSearchDetails.class).orElseGet(() -> existing(open, deckId)));
    }

    /**
     * Regla de dominio: con una partida activa no se entra a otra búsqueda. La primera lectura de la clave pudo
     * ocurrir antes de que se confirmara el alta ya emparejada: si ahora hay respuesta, se repite.
     */
    private Optional<IdempotentResult<MatchSearchDetails>> replayIfAlreadyMatched(IdempotentRequest request,
            UUID playerId) {
        return matches.findActiveMatchId(playerId).map(active -> keys.findPrevious(request, MatchSearchDetails.class)
                .orElseThrow(() -> MatchSearchException.activeMatchExists(active)));
    }

    /**
     * Consulta y regla de dominio: los datos de emparejamiento del jugador y el saldo mínimo de cubos. La sesión
     * es válida pero si su cuenta ya no existe es un "no autenticado" (401), no un 500.
     */
    private MatchmakingPlayer eligiblePlayer(UUID playerId) {
        var player = players.findMatchmakingPlayer(playerId)
                .orElseThrow(() -> AuthenticationException.notAuthenticated(
                        "La cuenta de la sesión ya no existe. Inicia sesión de nuevo."));
        rules.checkCubes(player.cubeBalance());
        return player;
    }

    /**
     * Persistencia: la espera y su respuesta idempotente en una sola transacción. Los conflictos se resuelven
     * después del rollback, cuando ya es visible lo que confirmó la otra solicitud.
     */
    private IdempotentResult<MatchSearchDetails> insertSearch(IdempotentRequest request, UUID playerId, long deckId,
            MatchmakingPlayer player) {
        Instant now = clock.now();
        try {
            IdempotentResult<MatchSearchDetails> created = unitOfWork.execute(() -> {
                var waiting = searches.insertWaiting(playerId, deckId, CONTEXT, player.elo(), now)
                        .orElseThrow(OpenSearchConflict::new);
                // La espera anterior pudo liberar el índice al asignarse mientras este alta esperaba.
                // Comprobar la partida tras el insert evita dejar una nueva espera abierta en ese caso.
                matches.findActiveMatchId(playerId).ifPresent(matchId -> {
                    throw MatchSearchException.activeMatchExists(matchId);
                });
                var details = MatchSearchDetails.from(waiting, false, pollSeconds);
                keys.record(request, details);
                return IdempotentResult.executed(request, details);
            });
            // Sección 5.6: "búsqueda creada", después del commit.
            LOG.log(System.Logger.Level.INFO, () -> "Búsqueda creada searchId=" + created.body().id() + " playerId="
                    + playerId + " deckId=" + deckId + " elo=" + player.elo());
            return created;
        } catch (IdempotencyConflictException conflict) {
            return keys.resolveConflict(request, MatchSearchDetails.class);
        } catch (OpenSearchConflict conflict) {
            return keys.findPrevious(request, MatchSearchDetails.class).orElseGet(() ->
                    searches.findOpenByPlayer(playerId).map(search -> existing(search, deckId))
                            .orElseThrow(() -> closedWhileInserting(playerId)));
        } catch (MatchSearchException failure) {
            // Un reintento de la espera que se emparejó conserva su respuesta original.
            return keys.findPrevious(request, MatchSearchDetails.class).orElseThrow(() -> failure);
        }
    }

    private IdempotentResult<MatchSearchDetails> existing(MatchSearch search, long deckId) {
        // Reutilizar una espera equivalente preserva el deck y la hora originales.
        if (search.deckId() != deckId || search.context() != CONTEXT) {
            throw MatchSearchException.alreadyOpen(search.id(), search.deckId());
        }
        var details = MatchSearchDetails.from(search, botOffer.isAvailable(search, clock.now()), pollSeconds);
        LOG.log(System.Logger.Level.INFO, () -> "Búsqueda abierta reutilizada searchId=" + search.id() + " playerId="
                + search.playerId());
        return new IdempotentResult<>(EXISTING_SEARCH_STATUS, details, false);
    }

    /**
     * La espera que ocupaba {@code uq_match_search_open} se cerró entre el insert rechazado y la relectura.
     * Si se cerró porque se emparejó, el jugador ya tiene partida (ACTIVE_MATCH_EXISTS); si se canceló o
     * venció, se informa SEARCH_ALREADY_OPEN para que el cliente reintente. Ambos son 409 del contrato.
     */
    private MatchSearchException closedWhileInserting(UUID playerId) {
        return matches.findActiveMatchId(playerId)
                .map(MatchSearchException::activeMatchExists)
                .orElseGet(MatchSearchException::openSearchJustClosed);
    }

    /** Fuerza el rollback antes de consultar la búsqueda o la clave de la solicitud ganadora. */
    private static final class OpenSearchConflict extends RuntimeException {
    }
}

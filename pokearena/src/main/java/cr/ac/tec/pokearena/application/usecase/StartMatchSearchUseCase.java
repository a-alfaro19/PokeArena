package cr.ac.tec.pokearena.application.usecase;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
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
import cr.ac.tec.pokearena.domain.repository.ActiveMatchLookup;
import cr.ac.tec.pokearena.domain.repository.DeckRepository;
import cr.ac.tec.pokearena.domain.repository.MatchSearchRepository;
import cr.ac.tec.pokearena.domain.repository.PlayerCardRepository;
import cr.ac.tec.pokearena.domain.repository.PlayerRepository;
import cr.ac.tec.pokearena.domain.rule.BotOfferRules;
import cr.ac.tec.pokearena.domain.rule.DeckRules;
import cr.ac.tec.pokearena.domain.rule.MatchSearchRules;

/** Orquesta el alta clasificatoria y la recuperación de reintentos según A.9. */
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
        var deck = decks.findByIdAndPlayer(deckId, playerId)
                .orElseThrow(() -> DeckException.notFound("El deck no existe o no te pertenece."));
        var codes = deck.cardCodes();
        var owned = cards.findOwnedCards(playerId, codes).stream()
                .map(card -> card.stored().card().code().value()).toList();
        DeckRules.validateForPlay(codes, owned).ifPresent(reason -> {
            throw MatchSearchException.invalidDeck(reason);
        });

        // A.9: atender una espera vigente antes de evaluar la partida activa o el saldo.
        var open = searches.findOpenByPlayer(playerId);
        if (open.isPresent()) {
            // Otro intento con esta clave pudo confirmar entre ambas lecturas.
            return keys.findPrevious(request, MatchSearchDetails.class)
                    .orElseGet(() -> existing(open.get(), deckId));
        }
        var active = matches.findActiveMatchId(playerId);
        if (active.isPresent()) {
            // La primera lectura de la clave pudo ocurrir antes de que se confirmara el alta ya emparejada.
            return keys.findPrevious(request, MatchSearchDetails.class)
                    .orElseThrow(() -> MatchSearchException.activeMatchExists(active.get()));
        }
        // La sesión es válida pero su cuenta ya no existe: es un "no autenticado" (401), no un 500.
        var player = players.findMatchmakingPlayer(playerId)
                .orElseThrow(() -> AuthenticationException.notAuthenticated(
                        "La cuenta de la sesión ya no existe. Inicia sesión de nuevo."));
        rules.checkCubes(player.cubeBalance());
        Instant now = clock.now();

        // A.9: confirmar la búsqueda y su respuesta juntas. Resolver conflictos después del rollback.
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

    private static long validate(StartMatchSearchCommand command) {
        // Se conserva el orden de A.9: el deck omitido tiene prioridad sobre el contexto inválido.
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

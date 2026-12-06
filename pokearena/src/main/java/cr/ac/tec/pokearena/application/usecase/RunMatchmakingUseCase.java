package cr.ac.tec.pokearena.application.usecase;

import java.time.Instant;
import java.util.UUID;

import cr.ac.tec.pokearena.application.dto.MatchRequest;
import cr.ac.tec.pokearena.application.dto.MatchSeat;
import cr.ac.tec.pokearena.application.dto.MatchmakingSettings;
import cr.ac.tec.pokearena.application.port.Clock;
import cr.ac.tec.pokearena.application.port.StartMatch;
import cr.ac.tec.pokearena.application.port.UnitOfWork;
import cr.ac.tec.pokearena.domain.error.LocationsUnavailableException;
import cr.ac.tec.pokearena.domain.model.MatchContext;
import cr.ac.tec.pokearena.domain.model.MatchSearch;
import cr.ac.tec.pokearena.domain.repository.DeckRepository;
import cr.ac.tec.pokearena.domain.repository.MatchSearchRepository;
import cr.ac.tec.pokearena.domain.rule.EloWindowRules;

/**
 * Propósito: ejecutar un ciclo del emparejador (historias 4.1.1 y 4.1.2, diagrama A.10).
 * Responsabilidades: expirar las esperas inactivas, recorrer las esperas por antigüedad con un cursor y formar
 * como máximo {@code max-pairs-per-tick} parejas, cada una en su propia transacción. Registra en INFO las
 * búsquedas expiradas, la pareja formada y la partida creada (sección 5.6), siempre DESPUÉS del commit.
 * Referencia: Anexo A.10 y sección 5.6.
 */
public class RunMatchmakingUseCase {

    // Logger de Java (java.lang.System.Logger): la aplicación no depende de una biblioteca de logs;
    // Spring Boot lo redirige al mismo log, con el MDC (requestId del ciclo).
    private static final System.Logger LOG = System.getLogger(RunMatchmakingUseCase.class.getName());

    private final MatchSearchRepository searches;
    private final DeckRepository decks;
    private final StartMatch start;
    private final UnitOfWork transactions;
    private final Clock clock;
    private final MatchmakingSettings settings;
    private final EloWindowRules elo;

    public RunMatchmakingUseCase(MatchSearchRepository searches, DeckRepository decks, StartMatch start,
            UnitOfWork transactions, Clock clock, MatchmakingSettings settings) {
        this.searches = searches;
        this.decks = decks;
        this.start = start;
        this.transactions = transactions;
        this.clock = clock;
        this.settings = settings;
        this.elo = new EloWindowRules(settings.initialEloRange(), settings.eloRangeStep(),
                settings.eloRangeStepInterval(), settings.maxEloRange());
    }

    public void execute() {
        // A.10: cerrar las esperas vencidas antes de competir por los bloqueos de una pareja.
        Instant sweptAt = clock.now();
        int expired = searches.expireStale(sweptAt.minus(settings.inactivityTimeout()), sweptAt);
        if (expired > 0) {
            // Sección 5.6: "búsqueda expirada". Una línea por ciclo con la cantidad; nada si no hubo.
            LOG.log(System.Logger.Level.INFO, () -> "Búsquedas expiradas count=" + expired);
        }

        // A.10: avanzar por antigüedad dentro de este ciclo para que una espera sin rival no bloquee a otras.
        MatchSearch cursor = null;
        for (int attempt = 0; attempt < settings.maxPairsPerTick(); attempt++) {
            MatchSearch after = cursor;
            Instant now = clock.now();
            try {
                TickStep step = transactions.execute(() -> tryPair(now, after));
                if (step == null) {
                    return;
                }
                // La transacción de la pareja ya confirmó: recién ahora es cierto que la partida existe.
                if (step.pair() != null) {
                    logFormed(step.pair());
                }
                cursor = step.cursor();
            } catch (PairWithoutLocations failure) {
                // La preparación ya se revirtió. Un cierre concurrente tiene prioridad sobre el aviso.
                Instant retryAt = clock.now().plus(settings.failureRetryDelay());
                transactions.execute(() -> searches.markNotice(failure.first.id(), failure.second.id(), retryAt));
                LOG.log(System.Logger.Level.WARNING, () -> "Pareja sin ubicaciones disponibles firstSearchId="
                        + failure.first.id() + " secondSearchId=" + failure.second.id() + " retryAt=" + retryAt);
                cursor = failure.first;
            }
        }
    }

    private TickStep tryPair(Instant now, MatchSearch after) {
        // A.10: la pareja conserva los bloqueos hasta que el mismo UnitOfWork confirme la partida.
        Instant cutoff = now.minus(settings.inactivityTimeout());
        var oldest = searches.lockOldestWaiting(now, cutoff, after);
        if (oldest.isEmpty()) {
            return null;
        }
        MatchSearch first = oldest.get();
        var candidates = searches.lockCandidates(first, now, cutoff, settings.maxEloRange(),
                settings.candidateBatchSize());
        FormedPair pair = elo.pickCompatible(first, candidates, now)
                .map(second -> startPair(first, second, now))
                .orElse(null);
        return new TickStep(first, pair);
    }

    private FormedPair startPair(MatchSearch first, MatchSearch second, Instant now) {
        // A.10: usar los decks seleccionados al entrar y confirmar ambas asignaciones con la partida.
        var firstSeat = new MatchSeat(first.playerId(), first.deckId(), decks.findCardCodes(first.deckId()));
        var secondSeat = new MatchSeat(second.playerId(), second.deckId(), decks.findCardCodes(second.deckId()));
        var request = new MatchRequest(first.context(), firstSeat, secondSeat);
        try {
            var started = start.execute(request);
            searches.markMatched(first.id(), started.matchId(), now);
            searches.markMatched(second.id(), started.matchId(), now);
            return new FormedPair(first.id(), second.id(), started.matchId(), first.context());
        } catch (LocationsUnavailableException failure) {
            throw new PairWithoutLocations(first, second, failure);
        }
    }

    /** Sección 5.6: "pareja formada" y "partida creada", con los ids de búsqueda y de partida. */
    private static void logFormed(FormedPair pair) {
        LOG.log(System.Logger.Level.INFO, () -> "Pareja formada firstSearchId=" + pair.firstSearchId()
                + " secondSearchId=" + pair.secondSearchId() + " matchId=" + pair.matchId());
        LOG.log(System.Logger.Level.INFO, () -> "Partida creada matchId=" + pair.matchId() + " context="
                + pair.context() + " vsBot=false");
    }

    /** Resultado de un paso del ciclo: el cursor para el siguiente y la pareja formada, si hubo. */
    private record TickStep(MatchSearch cursor, FormedPair pair) {
    }

    /** Pareja confirmada, para registrarla después del commit. */
    private record FormedPair(UUID firstSearchId, UUID secondSearchId, UUID matchId, MatchContext context) {
    }

    /** Conserva la pareja para avisarla después del rollback. */
    private static final class PairWithoutLocations extends RuntimeException {
        private final MatchSearch first;
        private final MatchSearch second;

        private PairWithoutLocations(MatchSearch first, MatchSearch second, LocationsUnavailableException cause) {
            super(cause);
            this.first = first;
            this.second = second;
        }
    }
}

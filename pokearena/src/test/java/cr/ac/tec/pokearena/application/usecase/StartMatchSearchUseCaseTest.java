package cr.ac.tec.pokearena.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import cr.ac.tec.pokearena.application.dto.IdempotentRequest;
import cr.ac.tec.pokearena.application.dto.IdempotentResult;
import cr.ac.tec.pokearena.application.dto.MatchSearchDetails;
import cr.ac.tec.pokearena.application.dto.StartMatchSearchCommand;
import cr.ac.tec.pokearena.application.port.IdempotencyKey;
import cr.ac.tec.pokearena.application.port.UnitOfWork;
import cr.ac.tec.pokearena.domain.error.AuthenticationException;
import cr.ac.tec.pokearena.domain.error.DomainException;
import cr.ac.tec.pokearena.domain.error.ErrorType;
import cr.ac.tec.pokearena.domain.error.MatchSearchException;
import cr.ac.tec.pokearena.domain.model.Ability;
import cr.ac.tec.pokearena.domain.model.Card;
import cr.ac.tec.pokearena.domain.model.CardCode;
import cr.ac.tec.pokearena.domain.model.CardFields;
import cr.ac.tec.pokearena.domain.model.CardType;
import cr.ac.tec.pokearena.domain.model.Deck;
import cr.ac.tec.pokearena.domain.model.MatchContext;
import cr.ac.tec.pokearena.domain.model.MatchSearch;
import cr.ac.tec.pokearena.domain.model.MatchSearchStatus;
import cr.ac.tec.pokearena.domain.model.MatchmakingPlayer;
import cr.ac.tec.pokearena.domain.model.OwnedCard;
import cr.ac.tec.pokearena.domain.model.Rarity;
import cr.ac.tec.pokearena.domain.model.StoredCard;
import cr.ac.tec.pokearena.domain.model.StoredDeck;
import cr.ac.tec.pokearena.domain.repository.ActiveMatchLookup;
import cr.ac.tec.pokearena.domain.repository.DeckRepository;
import cr.ac.tec.pokearena.domain.repository.MatchSearchRepository;
import cr.ac.tec.pokearena.domain.repository.PlayerCardRepository;
import cr.ac.tec.pokearena.domain.repository.PlayerRepository;
import cr.ac.tec.pokearena.domain.rule.BotOfferRules;
import cr.ac.tec.pokearena.domain.rule.DeckRules;
import cr.ac.tec.pokearena.domain.rule.MatchSearchRules;

/**
 * Propósito: probar el alta de búsqueda (historia 4.1.1, diagrama A.9) con puertos simulados.
 * Responsabilidades: cubrir el camino feliz, la respuesta idempotente repetida sin volver a validar ni
 * escribir, y los errores de la jerarquía que reemplazaron a {@code IllegalStateException} (cuenta
 * inexistente y espera cerrada mientras se insertaba).
 * Referencia: sección 5.4 (idempotencia) y Anexo A.9.
 */
@DisplayName("Caso de uso Buscar partida (puertos simulados)")
class StartMatchSearchUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-12-06T12:00:00Z");
    private static final long DECK_ID = 7;
    private static final int ELO = 1000;
    private static final long CUBES = 500;
    private static final long MAX_BET = 8;
    private static final int CREATED = 201;

    private final UUID player = UUID.randomUUID();
    private final IdempotentRequest request = new IdempotentRequest(
            new IdempotencyKey("clave-1", player, "startSearch"), "huella", CREATED);
    private final StartMatchSearchCommand command = new StartMatchSearchCommand(DECK_ID, MatchContext.RANKED.name());

    private final IdempotencyGuard keys = mock(IdempotencyGuard.class);
    private final DeckRepository decks = mock(DeckRepository.class);
    private final PlayerCardRepository cards = mock(PlayerCardRepository.class);
    private final MatchSearchRepository searches = mock(MatchSearchRepository.class);
    private final ActiveMatchLookup matches = mock(ActiveMatchLookup.class);
    private final PlayerRepository players = mock(PlayerRepository.class);
    private final UnitOfWork unitOfWork = new UnitOfWork() {
        @Override
        public <T> T execute(Supplier<T> work) {
            return work.get();
        }
    };

    private final StartMatchSearchUseCase useCase = new StartMatchSearchUseCase(keys, decks, cards, searches, matches,
            players, new MatchSearchRules(MAX_BET), new BotOfferRules(Duration.ofSeconds(60)), unitOfWork, () -> NOW,
            Duration.ofSeconds(5));

    private final List<Card> deckCards = IntStream.rangeClosed(1, DeckRules.DECK_SIZE)
            .mapToObj(number -> card("PKA-FUE-%03d".formatted(number))).toList();

    @BeforeEach
    void playableDeck() {
        when(decks.findByIdAndPlayer(DECK_ID, player))
                .thenReturn(Optional.of(new Deck(new StoredDeck(DECK_ID, player, "Fuego", DeckRules.DECK_SIZE, NOW),
                        deckCards)));
        when(cards.findOwnedCards(any(), any())).thenReturn(deckCards.stream()
                .map(card -> new OwnedCard(new StoredCard(1, card), 1)).toList());
    }

    @Test
    @DisplayName("A.9: crea la espera, registra la respuesta en la misma transacción y responde 201")
    void createsSearch() {
        when(players.findMatchmakingPlayer(player)).thenReturn(Optional.of(new MatchmakingPlayer(ELO, CUBES)));
        MatchSearch waiting = waiting();
        when(searches.insertWaiting(player, DECK_ID, MatchContext.RANKED, ELO, NOW)).thenReturn(Optional.of(waiting));

        IdempotentResult<MatchSearchDetails> result = useCase.execute(request, command);

        assertThat(result.status()).isEqualTo(CREATED);
        verify(keys).record(request, result.body());
    }

    @Test
    @DisplayName("Trabajo no repetido: el deck se lee una vez y su posesión se valida con UNA consulta de las 12 cartas")
    void ownershipCheckedWithSingleQuery() {
        when(players.findMatchmakingPlayer(player)).thenReturn(Optional.of(new MatchmakingPlayer(ELO, CUBES)));
        when(searches.insertWaiting(player, DECK_ID, MatchContext.RANKED, ELO, NOW)).thenReturn(Optional.of(waiting()));

        useCase.execute(request, command);

        // Ni una consulta por carta ni una segunda lectura del deck: la colección se consulta una sola vez.
        verify(decks, times(1)).findByIdAndPlayer(DECK_ID, player);
        verify(cards, times(1)).findOwnedCards(eq(player), any());
        verifyNoMoreInteractions(cards);
    }

    @Test
    @DisplayName("5.4: repetir el POST con la misma clave devuelve la respuesta guardada sin validar ni escribir de nuevo")
    void replayDoesNotRepeatWork() {
        IdempotentResult<MatchSearchDetails> stored = new IdempotentResult<>(CREATED,
                MatchSearchDetails.from(waiting(), false, 5), true);
        when(keys.findPrevious(request, MatchSearchDetails.class)).thenReturn(Optional.of(stored));

        assertThat(useCase.execute(request, command)).isSameAs(stored);

        verifyNoInteractions(decks, cards, searches, matches, players);
        verify(keys, never()).record(any(), any());
    }

    @Test
    @DisplayName("Una sesión cuya cuenta ya no existe es NOT_AUTHENTICATED (401), no un error interno")
    void missingAccountIsNotAuthenticated() {
        assertThatThrownBy(() -> useCase.execute(request, command))
                .isInstanceOfSatisfying(AuthenticationException.class,
                        error -> assertThat(error.type()).isEqualTo(ErrorType.NOT_AUTHENTICATED));
        verify(searches, never()).insertWaiting(any(), anyLong(), any(), anyInt(), any());
    }

    @Test
    @DisplayName("Si la espera que ocupaba el índice se emparejó durante el insert, responde ACTIVE_MATCH_EXISTS")
    void openSearchMatchedWhileInserting() {
        when(players.findMatchmakingPlayer(player)).thenReturn(Optional.of(new MatchmakingPlayer(ELO, CUBES)));
        UUID match = UUID.randomUUID();
        // Primera consulta (antes del insert): sin partida. Después del conflicto: ya emparejado.
        when(matches.findActiveMatchId(player)).thenReturn(Optional.empty(), Optional.of(match));

        assertSearchError(ErrorType.ACTIVE_MATCH_EXISTS);
    }

    @Test
    @DisplayName("Si la espera que ocupaba el índice se canceló durante el insert, responde SEARCH_ALREADY_OPEN para reintentar")
    void openSearchClosedWhileInserting() {
        when(players.findMatchmakingPlayer(player)).thenReturn(Optional.of(new MatchmakingPlayer(ELO, CUBES)));

        assertSearchError(ErrorType.SEARCH_ALREADY_OPEN);
    }

    private void assertSearchError(ErrorType type) {
        // insertWaiting vacío: otra espera abierta ocupa uq_match_search_open; al releer ya no existe.
        assertThatThrownBy(() -> useCase.execute(request, command))
                .isInstanceOf(MatchSearchException.class)
                .satisfies(error -> assertThat(((DomainException) error).type()).isEqualTo(type));
        verify(keys, never()).record(any(), any());
    }

    private MatchSearch waiting() {
        return new MatchSearch(UUID.randomUUID(), player, DECK_ID, MatchContext.RANKED, MatchSearchStatus.WAITING, ELO,
                null, null, null, NOW, NOW, null);
    }

    private static Card card(String code) {
        CardFields fields = new CardFields("Carta " + code, "carta " + code, 1, 1, new CardType("FUE", "Fuego"),
                new Rarity("COMMON", "Común"));
        return Card.create(new CardCode(code), fields, new Ability("HAB-000", "Sin Habilidad", null, null),
                "/images/l.png", "/images/s.png", NOW);
    }
}

package cr.ac.tec.pokearena.domain.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import cr.ac.tec.pokearena.support.SampleDomainErrors;

/**
 * Propósito: una prueba por cada tipo de excepción de la jerarquía (Fase 1, Sprint 4).
 * Responsabilidades: comprobar que cada familia de {@link DomainException} produce SOLO los códigos que le
 * corresponden, que entre todas cubren el catálogo completo sin solaparse, y que las tres señales internas
 * NO son {@link DomainException} (no tienen tipo ni status: el manejador global las trata como defecto).
 * Referencia: sección 5.3 y {@code domain.error.package-info}.
 */
@DisplayName("Familias de la jerarquía de excepciones")
class ExceptionFamiliesTest {

    /** Familia esperada de cada código: si se agrega un código, esta tabla obliga a ubicarlo. */
    private static final Map<Class<? extends DomainException>, Set<ErrorType>> FAMILIES = Map.of(
            ValidationException.class, EnumSet.of(ErrorType.INVALID_FIELD, ErrorType.MISSING_FIELD,
                    ErrorType.UNKNOWN_ABILITY, ErrorType.INVALID_EVOLUTION, ErrorType.INVALID_EFFECT,
                    ErrorType.INVALID_SEARCH_CRITERIA, ErrorType.INVALID_PAGINATION),
            ImageValidationException.class, EnumSet.of(ErrorType.INVALID_IMAGE_FORMAT, ErrorType.IMAGE_TOO_LARGE,
                    ErrorType.INVALID_IMAGE_RATIO, ErrorType.IMAGE_RESOLUTION_TOO_LOW),
            IdempotencyException.class, EnumSet.of(ErrorType.IDEMPOTENCY_KEY_REQUIRED, ErrorType.IDEMPOTENCY_KEY_REUSED),
            AuthenticationException.class, EnumSet.of(ErrorType.NOT_AUTHENTICATED, ErrorType.INVALID_IDENTITY_TOKEN),
            AuthorizationException.class, EnumSet.of(ErrorType.FORBIDDEN),
            IdentityProviderException.class, EnumSet.of(ErrorType.UNSUPPORTED_PROVIDER,
                    ErrorType.IDENTITY_PROVIDER_UNAVAILABLE),
            DeckException.class, EnumSet.of(ErrorType.INVALID_DECK_SIZE, ErrorType.DUPLICATE_DECK_CARDS,
                    ErrorType.CARD_NOT_OWNED, ErrorType.DECK_NAME_TAKEN, ErrorType.DECK_NOT_FOUND),
            MatchSearchException.class, EnumSet.of(ErrorType.SEARCH_NOT_FOUND, ErrorType.SEARCH_ALREADY_MATCHED,
                    ErrorType.SEARCH_NOT_OPEN, ErrorType.BOT_OFFER_NOT_AVAILABLE, ErrorType.MATCH_PREPARATION_FAILED,
                    ErrorType.INVALID_DECK, ErrorType.ACTIVE_MATCH_EXISTS, ErrorType.SEARCH_ALREADY_OPEN,
                    ErrorType.INSUFFICIENT_CUBES),
            MatchException.class, EnumSet.of(ErrorType.MATCH_NOT_FOUND));

    @ParameterizedTest(name = "{0}")
    @EnumSource(ErrorType.class)
    @DisplayName("Cada código lo produce exactamente la familia que le corresponde")
    void eachTypeBelongsToItsFamily(ErrorType type) {
        DomainException error = SampleDomainErrors.of(type);

        assertThat(FAMILIES.get(error.getClass())).as("familia de %s", type).contains(type);
    }

    @Test
    @DisplayName("Las familias cubren todo el catálogo y no se solapan")
    void familiesPartitionTheCatalog() {
        Map<ErrorType, Long> owners = FAMILIES.values().stream().flatMap(Set::stream)
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));

        assertThat(owners.keySet()).containsExactlyInAnyOrder(ErrorType.values());
        assertThat(owners.values()).allMatch(count -> count == 1);
    }

    @Test
    @DisplayName("Toda familia es final: no se puede crear un error con un tipo ajeno extendiéndola")
    void familiesAreFinal() {
        assertThat(FAMILIES.keySet()).allMatch(family -> java.lang.reflect.Modifier.isFinal(family.getModifiers()));
    }

    @Test
    @DisplayName("Alta de búsqueda: una espera que se cerró durante el insert es SEARCH_ALREADY_OPEN y pide reintentar")
    void openSearchJustClosed() {
        MatchSearchException error = MatchSearchException.openSearchJustClosed();

        assertThat(error.type()).isEqualTo(ErrorType.SEARCH_ALREADY_OPEN);
        assertThat(error.getMessage()).contains("Vuelve a intentarlo");
        assertThat(MatchSearchException.activeMatchExists(UUID.randomUUID()).type())
                .isEqualTo(ErrorType.ACTIVE_MATCH_EXISTS);
    }

    @Test
    @DisplayName("Las señales internas no son DomainException: no tienen tipo ni status para el cliente")
    void internalSignalsAreNotDomainErrors() {
        RuntimeException[] signals = {
                new IdempotencyConflictException("conflicto", null),
                new ThumbnailGenerationException("miniatura", null),
                new LocationsUnavailableException() };

        assertThat(Arrays.stream(signals)).noneMatch(DomainException.class::isInstance);
    }
}

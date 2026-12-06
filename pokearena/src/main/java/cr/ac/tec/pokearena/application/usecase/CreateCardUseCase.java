package cr.ac.tec.pokearena.application.usecase;

import java.util.Optional;

import cr.ac.tec.pokearena.application.dto.CardDetails;
import cr.ac.tec.pokearena.application.dto.CreateCardCommand;
import cr.ac.tec.pokearena.application.dto.IdempotentRequest;
import cr.ac.tec.pokearena.application.dto.IdempotentResult;
import cr.ac.tec.pokearena.application.port.CatalogCache;
import cr.ac.tec.pokearena.application.port.Clock;
import cr.ac.tec.pokearena.application.port.ImageProcessor;
import cr.ac.tec.pokearena.application.port.ImageStorage;
import cr.ac.tec.pokearena.application.port.StoredImages;
import cr.ac.tec.pokearena.application.port.ValidatedImage;
import cr.ac.tec.pokearena.domain.error.ValidationException;
import cr.ac.tec.pokearena.domain.model.Ability;
import cr.ac.tec.pokearena.domain.model.Card;
import cr.ac.tec.pokearena.domain.model.CardCode;
import cr.ac.tec.pokearena.domain.model.CardFields;
import cr.ac.tec.pokearena.domain.repository.AbilityRepository;
import cr.ac.tec.pokearena.domain.repository.CardCatalogRepository;
import cr.ac.tec.pokearena.domain.repository.CardRepository;
import cr.ac.tec.pokearena.domain.rule.CardFieldRules;
import cr.ac.tec.pokearena.domain.rule.EvolutionRules;
import cr.ac.tec.pokearena.domain.rule.ImageRules;

/**
 * Propósito: caso de uso de la historia 2.1.1 "Crear carta".
 * Responsabilidades: orquestar idempotencia, validaciones, imagen, código único y persistencia, en el
 * orden del diagrama de secuencia.
 * Referencia: sección 7.1 (tabla de pasos) y Anexo A.1 (diagrama de secuencia).
 *
 * <h2>Plantilla de los casos de uso (sección 4.4)</h2>
 * Crear ubicación y Buscar carta siguen esta misma estructura:
 * <ol>
 *   <li><b>Autorizar</b> (pasos 1 a 3): ya ocurrió en la API. El interceptor verificó la sesión y el
 *       rol ({@code @RequiresRole}) y el controlador validó {@code Idempotency-Key}. El caso de uso
 *       recibe un usuario autorizado y no vuelve a comprobarlo.</li>
 *   <li><b>Idempotencia</b> (paso 4): si la clave ya tiene respuesta, se devuelve y no se hace nada más.</li>
 *   <li><b>Validar</b> (pasos 5 a 7): todos los campos, la habilidad y la imagen, cada uno con su error
 *       tipado. <b>Nada se guarda antes de que todo sea válido</b>: una solicitud inválida no deja
 *       archivos ni filas.</li>
 *   <li><b>Efectos externos</b> (pasos 8 y 9): miniatura y archivos, FUERA de la transacción (sección 4.3).</li>
 *   <li><b>Ejecutar en UnitOfWork</b> (paso 10): consecutivo, reglas que necesitan el código, entidad y
 *       registro de la clave, en una sola transacción. Si falla, se revierte todo y se compensan los
 *       efectos externos (se borran los archivos).</li>
 *   <li><b>Responder</b> (paso 11): la API responde con el status y la ficha.</li>
 * </ol>
 * Lo que es idéntico en todas las historias que crean una entidad con imagen (la miniatura que puede
 * fallar y la transacción con la clave, la compensación y el conflicto) vive en
 * {@link ImageCreationSteps}; el caso de uso lo llama en el paso que corresponde.
 *
 * <h2>Un método por responsabilidad (Refactory SP3)</h2>
 * {@link #execute} solo encadena los pasos; cada uno es un método con una sola responsabilidad y su número
 * de paso del diagrama A.1:
 * <ul>
 *   <li>{@link #validate} (pasos 5 a 7, validación): campos, habilidad e imagen, en ese orden.</li>
 *   <li>{@link #storeImages} (pasos 8 y 9, efectos externos): miniatura y archivos.</li>
 *   <li>{@link #saveCard} (paso 10, regla de dominio y persistencia): consecutivo, evolución y carta.</li>
 *   <li>{@link #publish} (después del commit): invalidar la caché del catálogo y registrar el evento.</li>
 * </ul>
 * El comportamiento observable no cambió; los nombres anteriores y nuevos están en
 * {@code docs/refactor-sp3-cambios.md}.
 *
 * <h2>Decisiones</h2>
 * <ul>
 *   <li>Evolución: el diagrama verifica la habilidad en el mensaje 20, pero la regla de evolución
 *       necesita el código que va a recibir la carta, que solo existe dentro de la transacción. Por
 *       decisión del equipo, en el paso 6 se valida que la habilidad exista y {@link EvolutionRules}
 *       se aplica en el paso 10, después de obtener el consecutivo y antes de guardar. Si falla, la
 *       transacción se revierte (el consecutivo no se consume) y se borran los archivos.</li>
 *   <li>Miniatura (ADR-002, síncrona): si falla, la carta se guarda igual, no disponible y con
 *       {@code PENDING_RETRY}; la reintentará la tarea programada (otra tarea).</li>
 * </ul>
 */
public class CreateCardUseCase {

    // Logger de Java (java.lang.System.Logger): la aplicación no depende de una biblioteca de logs;
    // Spring Boot lo redirige al mismo log, con el MDC (requestId, playerId).
    private static final System.Logger LOG = System.getLogger(CreateCardUseCase.class.getName());

    private final IdempotencyGuard idempotency;
    private final ImageCreationSteps imageCreation;
    private final CardCatalogRepository catalog;
    private final AbilityRepository abilities;
    private final CardRepository cards;
    private final ImageProcessor imageProcessor;
    private final ImageStorage imageStorage;
    private final Clock clock;
    private final CatalogCache catalogCache;

    public CreateCardUseCase(IdempotencyGuard idempotency, ImageCreationSteps imageCreation,
            CardCatalogRepository catalog, AbilityRepository abilities, CardRepository cards,
            ImageProcessor imageProcessor, ImageStorage imageStorage, Clock clock, CatalogCache catalogCache) {
        this.idempotency = idempotency;
        this.imageCreation = imageCreation;
        this.catalog = catalog;
        this.abilities = abilities;
        this.cards = cards;
        this.imageProcessor = imageProcessor;
        this.imageStorage = imageStorage;
        this.clock = clock;
        this.catalogCache = catalogCache;
    }

    /**
     * Crea una carta.
     *
     * @param request datos de idempotencia (clave del usuario autorizado y hash del contenido)
     * @param command campos del formulario y la imagen
     * @return la ficha de la carta, nueva o repetida de una solicitud anterior con la misma clave
     */
    public IdempotentResult<CardDetails> execute(IdempotentRequest request, CreateCardCommand command) {
        // Pasos 1 a 3 (mensajes 10 a 14 del diagrama A.1): la interfaz envió el POST, la seguridad
        // validó sesión y rol de administrador, y el controlador validó Idempotency-Key.

        // Paso 4 (mensajes 15 y 16): solicitud previa con la clave de idempotencia.
        Optional<IdempotentResult<CardDetails>> previous = idempotency.findPrevious(request, CardDetails.class);
        if (previous.isPresent()) {
            return previous.get();
        }

        ValidCard valid = validate(command);
        StoredImages stored = storeImages(valid.image());
        IdempotentResult<CardDetails> result = saveCard(request, valid, stored);
        publish(result);

        // Paso 11 (mensajes 32 y 33): con el resultado, la API responde 201 con la ficha.
        return result;
    }

    /** Datos ya validados de la solicitud: lo único que necesitan los pasos siguientes. */
    private record ValidCard(CardFields fields, Ability ability, ValidatedImage image) {
    }

    /**
     * Validación (pasos 5 a 7). Nada se guarda todavía, y el orden de los errores es el del diagrama:
     * primero los campos, luego la habilidad y por último la imagen.
     */
    private ValidCard validate(CreateCardCommand command) {
        // Paso 5 (mensajes 17 a 19): nombre, costo, poder, tipo y rareza.
        CardFields fields = CardFieldRules.validate(command.name(), command.cost(), command.power(),
                command.typeCode(), command.rarityCode(), catalog.findAllTypes(), catalog.findAllRarities());

        // Paso 6 (mensajes 20 y 21): la habilidad es obligatoria y debe existir. La regla de evolución
        // se aplica en el paso 10, cuando ya se conoce el código de la carta (decisión del equipo).
        Ability ability = validateAbility(command.abilityCode());

        // Paso 7 (mensajes 22 y 23): formato real, peso, proporción 5:7 y resolución mínima.
        return new ValidCard(fields, ability, validateImage(command.image()));
    }

    private Ability validateAbility(String abilityCode) {
        if (abilityCode == null || abilityCode.isBlank()) {
            throw ValidationException.missingField(CardFieldRules.ABILITY_FIELD,
                    "Debe elegir una habilidad para la carta, aunque sea " + Ability.NO_ABILITY_CODE + " (Sin Habilidad).");
        }
        return abilities.findActiveByCode(abilityCode).orElseThrow(() -> ValidationException.unknownAbility(
                CardFieldRules.ABILITY_FIELD, "La habilidad '" + abilityCode + "' no existe."));
    }

    private ValidatedImage validateImage(byte[] image) {
        if (image == null || image.length == 0) {
            throw ValidationException.missingField(CardFieldRules.IMAGE_FIELD, "Debe subir la imagen de la carta.");
        }
        return imageProcessor.validate(image, ImageRules.CARD);
    }

    /** Efectos externos (pasos 8 y 9), fuera de la transacción. */
    private StoredImages storeImages(ValidatedImage image) {
        // Paso 8 (mensajes 24 y 25): miniatura de 200 x 280, síncrona (ADR-002). Si falla, null:
        // la carta se guardará no disponible y con PENDING_RETRY.
        byte[] thumbnail = imageCreation.thumbnailOrPending(image, ImageRules.CARD);

        // Paso 9 (mensajes 26 y 27): guardar la versión grande y la pequeña.
        return imageStorage.save(ImageRules.CARD, image, thumbnail);
    }

    /**
     * Regla de dominio y persistencia (paso 10, mensajes 28 a 31): una sola transacción con la carta y la clave
     * de idempotencia. Si falla, se revierte y se borran los archivos; si otra solicitud igual ganó, se repite
     * su respuesta.
     */
    private IdempotentResult<CardDetails> saveCard(IdempotentRequest request, ValidCard valid, StoredImages stored) {
        return imageCreation.commitOrCompensate(request, stored, CardDetails.class, () -> {
            // Consecutivo del tipo: si la transacción se revierte, no se consume.
            CardCode code = CardCode.of(valid.fields().type().code(), cards.nextNumber(valid.fields().type().code()));
            // Evolución contra el código real que va a recibir la carta.
            EvolutionRules.check(code, valid.ability(), cards::evolutionTargetOf);
            Card card = Card.create(code, valid.fields(), valid.ability(), stored.largeUrl(), stored.smallUrl(),
                    clock.now());
            cards.save(card);
            return CardDetails.of(card);
        });
    }

    /**
     * Después de confirmar la transacción (sección 9, "Invalidación"): incrementar catalog:version para que la
     * carta nueva aparezca en el catálogo y en la búsqueda sin esperar el vencimiento de las páginas cacheadas.
     * Fuera de la transacción: Redis no participa en ella, y una falla de la caché nunca revierte ni rechaza una
     * carta ya guardada. Luego se registra el evento (sección 5.6), solo si esta solicitud creó la carta.
     */
    private void publish(IdempotentResult<CardDetails> result) {
        catalogCache.invalidate();
        if (!result.replayed()) {
            LOG.log(System.Logger.Level.INFO, () -> "Carta creada code=" + result.body().code() + " imageStatus="
                    + result.body().imageStatus() + " available=" + result.body().available());
        }
    }
}

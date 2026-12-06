package cr.ac.tec.pokearena.application.usecase;

import java.util.Optional;

import cr.ac.tec.pokearena.application.dto.CreateLocationCommand;
import cr.ac.tec.pokearena.application.dto.IdempotentRequest;
import cr.ac.tec.pokearena.application.dto.IdempotentResult;
import cr.ac.tec.pokearena.application.dto.LocationDetails;
import cr.ac.tec.pokearena.application.port.Clock;
import cr.ac.tec.pokearena.application.port.EffectReader;
import cr.ac.tec.pokearena.application.port.EffectReader.EffectInput;
import cr.ac.tec.pokearena.application.port.ImageProcessor;
import cr.ac.tec.pokearena.application.port.ImageStorage;
import cr.ac.tec.pokearena.application.port.StoredImages;
import cr.ac.tec.pokearena.application.port.ValidatedImage;
import cr.ac.tec.pokearena.domain.effect.LocationEffectRegistry;
import cr.ac.tec.pokearena.domain.error.ValidationException;
import cr.ac.tec.pokearena.domain.model.Location;
import cr.ac.tec.pokearena.domain.model.LocationEffect;
import cr.ac.tec.pokearena.domain.model.LocationFields;
import cr.ac.tec.pokearena.domain.repository.LocationRepository;
import cr.ac.tec.pokearena.domain.rule.ImageRules;
import cr.ac.tec.pokearena.domain.rule.LocationFieldRules;

/**
 * Propósito: caso de uso de la historia 2.2.1 "Crear ubicación".
 * Responsabilidades: orquestar idempotencia, validaciones, efecto, imagen y persistencia, en el orden
 * del diagrama de secuencia.
 * Referencia: sección 7.2 (tabla de pasos) y Anexo A.2 (diagrama de secuencia).
 *
 * <p>Sigue la misma plantilla que {@link CreateCardUseCase} (ver su encabezado): autorizar (pasos 1 a
 * 3, en la API), idempotencia (paso 4), validar todo antes de guardar nada (pasos 5 a 7), efectos
 * externos fuera de la transacción (pasos 8 y 9), una sola transacción (paso 10) y responder (paso 11).
 * Los pasos 8 y 10 son idénticos a los de Crear carta y viven en {@link ImageCreationSteps}.
 *
 * <h2>Decisiones</h2>
 * <ul>
 *   <li>Efecto (paso 6): lo valida {@link LocationEffectRegistry}, que busca el plug-in de su tipo.
 *       Este caso de uso no conoce ningún efecto concreto: agregar uno nuevo no lo modifica.</li>
 *   <li>La transacción solo guarda la ubicación y la clave de idempotencia: no toca ninguna otra
 *       tabla, así las partidas en curso no se ven afectadas (criterio C.2).</li>
 *   <li>Miniatura (ADR-002, síncrona): si falla, la ubicación se guarda igual, no disponible y con
 *       {@code PENDING_RETRY}, igual que una carta.</li>
 * </ul>
 *
 * <h2>Un método por responsabilidad (Refactory SP3)</h2>
 * Igual que {@link CreateCardUseCase}: {@link #validate} (pasos 5 a 7), {@link #storeImages} (pasos 8 y 9),
 * {@link #saveLocation} (paso 10) y {@link #publish} (evento después del commit). El comportamiento observable
 * no cambió; ver {@code docs/refactor-sp3-cambios.md}.
 */
public class CreateLocationUseCase {

    // Logger de Java (java.lang.System.Logger): la aplicación no depende de una biblioteca de logs;
    // Spring Boot lo redirige al mismo log, con el MDC (requestId, playerId).
    private static final System.Logger LOG = System.getLogger(CreateLocationUseCase.class.getName());

    private final IdempotencyGuard idempotency;
    private final ImageCreationSteps imageCreation;
    private final EffectReader effectReader;
    private final LocationEffectRegistry effects;
    private final LocationRepository locations;
    private final ImageProcessor imageProcessor;
    private final ImageStorage imageStorage;
    private final Clock clock;

    public CreateLocationUseCase(IdempotencyGuard idempotency, ImageCreationSteps imageCreation,
            EffectReader effectReader, LocationEffectRegistry effects, LocationRepository locations,
            ImageProcessor imageProcessor, ImageStorage imageStorage, Clock clock) {
        this.idempotency = idempotency;
        this.imageCreation = imageCreation;
        this.effectReader = effectReader;
        this.effects = effects;
        this.locations = locations;
        this.imageProcessor = imageProcessor;
        this.imageStorage = imageStorage;
        this.clock = clock;
    }

    /**
     * Crea una ubicación.
     *
     * @param request datos de idempotencia (clave del usuario autorizado y hash del contenido)
     * @param command campos del formulario, el efecto y la imagen
     * @return la ficha de la ubicación, nueva o repetida de una solicitud anterior con la misma clave
     */
    public IdempotentResult<LocationDetails> execute(IdempotentRequest request, CreateLocationCommand command) {
        // Pasos 1 a 3 (mensajes 10 a 14 del diagrama A.2): la interfaz envió el POST, la seguridad
        // validó sesión y rol de administrador, y el controlador validó Idempotency-Key.

        // Paso 4 (mensajes 15 y 16): solicitud previa con la clave de idempotencia.
        Optional<IdempotentResult<LocationDetails>> previous = idempotency.findPrevious(request, LocationDetails.class);
        if (previous.isPresent()) {
            return previous.get();
        }

        ValidLocation valid = validate(command);
        StoredImages stored = storeImages(valid.image());
        IdempotentResult<LocationDetails> result = saveLocation(request, valid, stored);
        publish(result);

        // Paso 11 (mensajes 32 y 33): con el resultado, la API responde 201 con la ubicación.
        return result;
    }

    /**
     * Datos ya validados de la solicitud: lo único que necesitan los pasos siguientes.
     *
     * @param effect el efecto validado, o {@code null} si la ubicación no tiene (es opcional)
     */
    private record ValidLocation(LocationFields fields, LocationEffect effect, ValidatedImage image) {
    }

    /** Validación (pasos 5 a 7), en el orden del diagrama: campos, efecto e imagen. Nada se guarda todavía. */
    private ValidLocation validate(CreateLocationCommand command) {
        // Paso 5 (mensaje 17): nombre, descripción, límite de cartas y energía extra según su modalidad.
        LocationFields fields = LocationFieldRules.validate(command.name(), command.description(),
                command.cardLimit(), command.extraEnergyMode(), command.extraEnergyAmount());

        // Paso 6 (mensajes 18 a 21): se lee el texto JSON del efecto y el registro de efectos valida su
        // tipo y sus parámetros. El efecto es opcional.
        Optional<EffectInput> input = effectReader.read(command.effect());
        Optional<LocationEffect> effect = effects.validate(input.map(EffectInput::code).orElse(null),
                input.map(EffectInput::parameters).orElse(null));

        // Paso 7 (mensajes 22 y 23): formato real, peso, proporción 4:3 y resolución mínima.
        return new ValidLocation(fields, effect.orElse(null), validateImage(command.image()));
    }

    private ValidatedImage validateImage(byte[] image) {
        if (image == null || image.length == 0) {
            throw ValidationException.missingField(LocationFieldRules.IMAGE_FIELD,
                    "Debe subir la imagen de la ubicación.");
        }
        return imageProcessor.validate(image, ImageRules.LOCATION);
    }

    /** Efectos externos (pasos 8 y 9), fuera de la transacción. */
    private StoredImages storeImages(ValidatedImage image) {
        // Paso 8 (mensajes 24 y 25): miniatura de 320 x 240, síncrona (ADR-002). Si falla, null:
        // la ubicación se guardará no disponible y con PENDING_RETRY.
        byte[] thumbnail = imageCreation.thumbnailOrPending(image, ImageRules.LOCATION);

        // Paso 9 (mensajes 26 y 27): guardar la versión grande y la pequeña.
        return imageStorage.save(ImageRules.LOCATION, image, thumbnail);
    }

    /**
     * Persistencia (paso 10, mensajes 28 a 31): una sola transacción con la ubicación y la clave de idempotencia.
     * Si falla, se revierte y se borran los archivos; si otra solicitud igual ganó, se repite su respuesta.
     */
    private IdempotentResult<LocationDetails> saveLocation(IdempotentRequest request, ValidLocation valid,
            StoredImages stored) {
        return imageCreation.commitOrCompensate(request, stored, LocationDetails.class, () -> {
            Location location = Location.create(valid.fields(), valid.effect(), stored.largeUrl(),
                    stored.smallUrl(), clock.now());
            long id = locations.save(location);
            return LocationDetails.of(id, location);
        });
    }

    /** Después del commit: registra el evento (sección 5.6), solo si esta solicitud creó la ubicación. */
    private static void publish(IdempotentResult<LocationDetails> result) {
        if (!result.replayed()) {
            LOG.log(System.Logger.Level.INFO, () -> "Ubicación creada locationId=" + result.body().id()
                    + " imageStatus=" + result.body().imageStatus() + " available=" + result.body().available());
        }
    }
}

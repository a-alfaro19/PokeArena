/**
 * Errores de dominio: {@code DomainException} y sus tipos (sección 5.3).
 *
 * <p>Responsabilidades: expresar cada fallo de validación o de regla con un tipo y, cuando
 * aplica, el campo y los valores permitidos, sin conocer códigos HTTP.
 *
 * <h2>Jerarquía</h2>
 * <ul>
 *   <li><b>Errores para el cliente:</b> {@link cr.ac.tec.pokearena.domain.error.DomainException} (abstracta),
 *       con un {@link cr.ac.tec.pokearena.domain.error.ErrorType} estable que viaja en {@code ApiError.type}.
 *       Familias: {@code ValidationException}, {@code ImageValidationException}, {@code IdempotencyException},
 *       {@code AuthenticationException}, {@code AuthorizationException}, {@code IdentityProviderException},
 *       {@code DeckException}, {@code MatchSearchException} y {@code MatchException}. Cada familia solo ofrece
 *       fábricas para sus tipos. El manejador global las traduce a su status (4xx o 503) y las registra.</li>
 *   <li><b>Señales internas:</b> {@code IdempotencyConflictException}, {@code ThumbnailGenerationException} y
 *       {@code LocationsUnavailableException}. No son errores de la solicitud: siempre las atiende un caso de
 *       uso, que decide qué hacer. Por eso no tienen tipo ni status. Si una escapara, sería un defecto, y el
 *       manejador global respondería INTERNAL_ERROR (500) sin revelar el mensaje y la registraría en ERROR.</li>
 * </ul>
 * Los casos de uso no lanzan {@code RuntimeException} ni {@code IllegalStateException} propias por una situación
 * de la solicitud. Esas excepciones solo quedan para invariantes de construcción y de configuración, que
 * detienen el arranque o revelan un defecto del código.
 *
 * <p>Puede usar: solo {@code java.*} (regla 3 de 4.2).
 */
package cr.ac.tec.pokearena.domain.error;

# Refactory SP3: cambios por caso de uso

Objetivo: que cada método de los casos de uso más largos tenga **una sola responsabilidad**
(validación, regla de dominio, persistencia o publicación), **sin cambiar el comportamiento
observable**. Eso incluye las respuestas HTTP, los tipos de error, el orden de las validaciones,
los efectos en la base de datos y los archivos, y la idempotencia.

Criterio para elegir los casos de uso: los cuatro con el método `execute` más largo
(de 50 a 68 líneas). La prioridad que fijó el equipo fue CreateCard y StartMatchSearch primero.

Los números de paso y de mensaje de los diagramas (Anexo A) **no cambiaron**: cada método nuevo
lleva en su comentario los pasos que implementa.

| Caso de uso | Líneas de `execute` antes | Líneas de `execute` después |
|---|---|---|
| `CreateCardUseCase` | 56 | 18 |
| `StartMatchSearchUseCase` | 68 | 26 |
| `CreateDeckUseCase` | 58 | 24 |
| `CreateLocationUseCase` | 50 | 18 |

## CreateCardUseCase (A.1, historia 2.1.1)

**Antes.** `execute` hacía todo en un solo método, en este orden:
1. Idempotencia (paso 4).
2. Validación de campos (paso 5).
3. Validación de la habilidad, inline (paso 6).
4. Validación de la imagen, inline (paso 7).
5. Miniatura y archivos (pasos 8 y 9).
6. Una lambda con el consecutivo, la regla de evolución y el guardado (paso 10).
7. Invalidación de la caché y log del evento.

**Después.** `execute` solo encadena los pasos:

| Método | Responsabilidad | Pasos |
|---|---|---|
| `validate` → `ValidCard(fields, ability, image)` | Validación: campos, habilidad e imagen, en ese orden | 5 a 7 |
| `validateAbility` | Validación: habilidad obligatoria y existente | 6 |
| `validateImage` | Validación: imagen presente y con formato válido | 7 |
| `storeImages` | Efectos externos: miniatura y archivos | 8 y 9 |
| `saveCard` | Regla de dominio (evolución con el código real) y persistencia | 10 |
| `publish` | Después del commit: invalidar la caché y registrar el evento | — |

## StartMatchSearchUseCase (A.9, Buscar partida)

**Antes.** `execute` mezclaba en un solo método:
- la idempotencia;
- la validación del comando;
- la comprobación del deck;
- la reutilización de una búsqueda abierta;
- la repetición de una partida ya formada;
- la elegibilidad (partida activa y saldo);
- la inserción con sus tres `catch`.

**Después:**

| Método | Responsabilidad |
|---|---|
| `validate` | Validación del comando (deckId) |
| `checkDeckPlayable` | Regla de dominio: el deck existe, es del jugador y es jugable con su colección actual |
| `reuseOpenSearch` → `Optional` | Si hay una espera vigente, la devuelve sin crear otra |
| `replayIfAlreadyMatched` → `Optional` | Si la búsqueda ya formó partida, repite esa respuesta |
| `eligiblePlayer` → `MatchmakingPlayer` | Regla de dominio: sin partida activa, con saldo y con la cuenta existente |
| `insertSearch` | Persistencia: búsqueda y clave de idempotencia en una transacción, más las ramas de conflicto (clave, búsqueda abierta, cerrada mientras se insertaba) |

El orden de las comprobaciones se mantiene. La espera vigente se atiende **antes** de evaluar la
partida activa o el saldo, igual que en A.9. Los métodos auxiliares `existing` y
`closedWhileInserting` no cambiaron.

## CreateDeckUseCase (A.7)

**Antes.** `execute` hacía en línea `findOwnedCards`, el mapeo a `Card`, `checkOwnership` y el
bloque `try` de persistencia con sus dos `catch`.

**Después:**

| Método | Responsabilidad | Mensajes |
|---|---|---|
| `DeckRules.validateShape` (ya existía) | Validación de la forma del deck | — |
| `ownedCards` | Consulta (una sola `findOwnedCards`) y regla de posesión | 19 a 21 |
| `saveDeck` | Persistencia y ramas "conflicto de idempotencia" y "nombre repetido" | 22 a 34 |

## CreateLocationUseCase (A.2)

**Antes.** Tenía la misma forma que CreateCard: todo en línea dentro de `execute`.

**Después.** Sigue la misma división que CreateCard:
- `validate` → `ValidLocation(fields, effect, image)` (pasos 5 a 7);
- `validateImage`;
- `storeImages` (pasos 8 y 9);
- `saveLocation` (paso 10);
- `publish` (log del evento).

## Verificación

- Pruebas del módulo después de cada refactor: `CreateCardUseCaseTest`, `StartMatchSearchUseCaseTest`,
  `CreateDeckUseCaseTest`, `CreateLocationUseCaseTest` y `ArchitectureRulesTest`. Resultado: 60 pruebas, 0 fallas.
  Luego `clean verify` completo, que incluye las pruebas de integración de cada historia.
- No hizo falta modificar ninguna prueba. Eso confirma que el comportamiento observable es el mismo.

## El login no repite la asignación de cartas

Se revisó y **no hizo falta cambiar nada**. El login solo entrega la colección inicial cuando la
cuenta todavía no la recibió. Lo cubren estas pruebas existentes:
- `SessionControllerIT.secondLoginAlreadyDelivered`: un segundo login deja las mismas cartas, el
  saldo en `INITIAL_CUBES` y un solo movimiento.
- `LoginWithProviderUseCaseTest.deliveredAccountSkipsDelivery`: una cuenta que ya recibió la
  colección no vuelve a llamar a la entrega.
- `DeliverInitialCollectionIT`: el camino alterno C.5 (ya entregada) y la concurrencia (dos
  entregas simultáneas producen una sola).

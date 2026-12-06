# Buscar partida: cómo se evita el trabajo repetido (sin Redis)

Buscar partida **no usa caché de Redis**. Se decidió así porque el estado de una búsqueda cambia
cada pocos segundos (consultas, expiración y emparejamiento), y una copia en caché podría mostrar
una espera que ya formó partida. Para no repetir trabajo, el sistema se apoya en los mecanismos de
esta tabla, cada uno con su prueba.

| Mecanismo | Dónde | Qué evita | Prueba |
|---|---|---|---|
| Respuesta idempotente guardada | `StartMatchSearchUseCase.execute` (`findPrevious`) y `IdempotencyGuard` | Si se repite el POST con la misma `Idempotency-Key`, se devuelve la respuesta guardada sin volver a validar el deck, consultar la colección ni escribir | `StartMatchSearchUseCaseTest.replayDoesNotRepeatWork` |
| Una sola consulta de cartas poseídas | `StartMatchSearchUseCase.checkDeckPlayable` → `PlayerCardRepository.findOwnedCards` | La posesión de las 12 cartas se valida con una consulta por clave `(player_id, card_code)`, no con una por carta, y el deck se lee una sola vez | `StartMatchSearchUseCaseTest.ownershipCheckedWithSingleQuery` (**nueva**) |
| Cursor del emparejador | `RunMatchmakingUseCase.execute` y `JdbcMatchSearchRepository.lockOldestWaiting` (`(created_at, id) > (?, ?)`) | Cada ciclo recorre las esperas por antigüedad sin volver a las que ya revisó. El `id` desempata las esperas creadas a la misma hora | `RunMatchmakingIT.advancesPastUnpairedSearch` y `JdbcMatchSearchRepositoryIT.cursorAdvancesPastTies` (**nueva**) |
| Filtro de Elo en SQL | `JdbcMatchSearchRepository.lockCandidates` (`abs(elo::bigint - ?) <= ?`, `ORDER BY` por distancia y `LIMIT`) | La base solo devuelve los candidatos del mismo contexto dentro del rango máximo, del más cercano al más lejano y hasta el tamaño del lote. Java ya no recibe ni descarta filas que no va a usar | `JdbcMatchSearchRepositoryIT.candidatesFilteredAndOrderedByEloInSql` (**nueva**) |
| `Cache-Control: no-store` en `GET /api/v1/busquedas/{id}` | `MatchSearchController.get` (ya existía y figura en el OpenAPI) | Que el navegador o un proxy guarden el estado. Así cada consulta renueva la actividad (C.9-R1) y ve el paso a MATCHED en cuanto ocurre | `StartMatchSearchHttpIT.searchStatusIsNotCached` (**nueva**) |

No se cambió código de producción en esta fase: los cinco mecanismos ya existían, y esta fase
agregó las pruebas que faltaban.

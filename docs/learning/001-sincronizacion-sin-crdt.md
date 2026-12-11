# 001 — Sincronización sin CRDT: el servidor manda

**Estado:** protocolo implementado en `fin-api`. Los clientes con outbox (escritorio y Android) todavía no existen en este repositorio.

## 1. El problema

Fin se usa en web, escritorio y Android. La web puede ser online-first, pero el plan exige que escritorio y Android funcionen sin conexión y sincronicen después. Eso obliga a responder tres preguntas:

1. ¿Qué es la verdad canónica cuando dos dispositivos editaron el mismo registro?
2. ¿Cómo se evita aplicar dos veces la misma operación cuando la red falla entre el envío y la respuesta?
3. ¿Cómo se recupera un cliente que estuvo días sin conexión?

La respuesta es un registro de cambios append-only en PostgreSQL y una regla simple: el servidor es la única autoridad. Ningún cliente inventa una versión canónica.

## 2. Por qué no un CRDT

Un CRDT resuelve la convergencia automáticamente: cada réplica fusiona operaciones sin coordinador. Para un cuaderno de texto es ideal. Para dinero, no:

- Un conflicto financiero no es un merge. Si un dispositivo cambia la categoría de una transacción y otro cambia su importe, no existe una fusión correcta: hay que decidir, y esa decisión debe quedar registrada.
- La auditoría exige un orden canónico. Un CRDT garantiza que las réplicas convergen, no que el historial sea explicable ante el usuario.
- Los CRDT necesitan metadatos por campo (relojes, vectores, tombstones propios), y un conflicto semántico se muestra mejor como conflicto explícito que como resultado de una fusión opaca.

Por eso el cambio se modela como una operación contra una versión concreta, no como una escritura libre que se fusiona. Ver [ADR 0002](../decisions/0002-mutation-service.md) y [ADR 0006](../decisions/0006-server-authoritative-sync.md).

## 3. La tabla `changes`

`apps/fin-api/src/fin_api/models.py` define `Change`:

| Columna | Papel |
|---|---|
| `seq` | `BigInteger` primary key autoincrement (`BIGSERIAL` en PostgreSQL) |
| `user_id` | Dueño del cambio; el pull filtra por este campo |
| `entity`, `entity_id` | Entidad afectada (`account`, `category`, `transaction`, `subscription`, `budget`, `goal`) |
| `op` | `create`, `update` o `delete` |
| `version` | Versión resultante de la fila |
| `payload` | Fila canónica completa serializada, no un delta |
| `client_id`, `mutation_id` | Origen de la operación e idempotencia |

El índice `ix_changes_user_seq` sirve al pull. El índice parcial único `ux_changes_user_mutation` sobre `(user_id, mutation_id)` impone la idempotencia en la base.

`apply_mutation` en `apps/fin-api/src/fin_api/mutations.py` es el único punto de escritura (ADR 0002). Añade la fila de dominio y la fila de `changes` en la misma transacción; la ruta hace el commit. Ninguna ruta actualiza ni borra filas de `changes`: el registro es append-only.

Consecuencia práctica: una escritura REST también aparece en el pull. Lo demuestra `test_rest_write_appears_in_pull` en `apps/fin-api/tests/test_sync.py`.

## 4. Idempotencia por `mutation_id`

Cada mutación lleva un UUID generado por el cliente. `_find_existing_mutation` busca `Change` por `(user_id, mutation_id)` antes de validar el payload o tocar la fila. Si existe, devuelve la versión y el `seq` originales con `duplicate=True`; no se crea una segunda fila ni se reaplica el payload.

La identidad es la operación, no el contenido: reenviar la misma `mutation_id` con otro payload devuelve el resultado anterior. El cliente debe generar un UUID nuevo por operación lógica y reutilizarlo solo al reintentar.

La unicidad también vive en la base. Si dos peticiones concurrentes con la misma `mutation_id` pasan la comprobación, una falla al insertar y `_flush` convierte el `IntegrityError` en un conflicto con `reason: duplicate_mutation`, nunca en un 500.

REST usa el mismo mecanismo: el header `Idempotency-Key` se parsea como UUID en `apps/fin-api/src/fin_api/deps.py` y se pasa como `mutation_id` (ADR 0002). `test_idempotency_key_replay_does_not_duplicate` en `apps/fin-api/tests/test_accounts.py` lo comprueba.

## 5. Conflictos con `base_version`

- `create` exige `base_version=0`; el servidor asigna `version=1`.
- `update` y `delete` cargan la fila con `SELECT ... FOR UPDATE` y exigen `row.version == base_version`.
- Si no coincide, `_conflict` devuelve `server_version`, `server_payload` y `reason: stale_base_version`.

El `FOR UPDATE` serializa dos updates simultáneos sobre la misma fila: el segundo espera, ve la versión nueva y falla como conflicto en lugar de pisar el cambio.

`POST /v1/sync/push` convierte cada `AppError` en un `ConflictItem`; la petición sigue siendo 200 y las demás mutaciones del lote se aplican. El cliente recibe el estado del servidor y decide: reaplicar sobre la versión nueva o preguntar al usuario. El servidor nunca resuelve por su cuenta. Test: `test_stale_base_version_conflicts_and_correct_version_applies`.

## 6. Push

`POST /v1/sync/push`:

- Acepta hasta 100 mutaciones por petición (`PushRequest.mutations`, `max_length=100`). 101 devuelve 400 `invalid_input` (`test_push_rejects_more_than_100_mutations`).
- Abre un savepoint por mutación (`session.begin_nested()`), así un conflicto no revierte las demás.
- Hace un solo commit al final; si el proceso muere antes, no se aplica nada y el cliente reintenta con los mismos `mutation_id`.
- Devuelve `applied`, `conflicts` y `next_seq` (el máximo `seq` del usuario tras el lote).

Si un `create` usa el `entity_id` de otro usuario, el conflicto es `entity_exists` sin `server_payload`; si un `update` apunta a una fila ajena, es `not_found` sin versión ni payload. `test_create_collision_with_another_users_id_leaks_nothing` y `test_sync_bootstrap_and_cross_user_no_payload` fijan esa frontera.

## 7. Pull

`GET /v1/sync/pull?since=<seq>&limit=<n>`:

- Filtra `user_id` y `seq > since`, ordena por `seq` ascendente.
- `limit` va de 1 a 500; el valor por defecto es 200.
- Lee `limit + 1` filas para calcular `has_more`.
- `next_seq` es el `seq` de la última fila, o `since` si no hay filas.
- El cliente solo avanza su `last_seq` después de aplicar el lote completo.

`seq` es global para toda la tabla, no por usuario: la secuencia de un usuario tiene huecos. El cliente no debe asumir contigüidad, solo orden creciente. Test: `test_pull_pagination`.

## 8. Bootstrap

`GET /v1/sync/bootstrap` devuelve las seis entidades vivas más `last_seq`. El orden importa y está comentado en `apps/fin-api/src/fin_api/routes/sync.py`: primero `_last_seq`, después la foto.

- Si un cambio se confirma después de leer `last_seq`, su `seq` es mayor y el pull posterior lo entrega.
- Al revés sería incorrecto: si se leyera la foto primero y `last_seq` después, un cambio confirmado entre ambas lecturas podría quedar por debajo del cursor y no entregarse nunca.
- La foto puede incluir filas con `seq > last_seq`, porque otra transacción confirmó entre la primera consulta y las siguientes. El pull las repetirá; el cliente debe aplicar por `(entity_id, version)` y tolerar duplicados.

No hay paginación en bootstrap: devuelve todas las filas del usuario.

## 9. Borrados y tombstones

Un `delete` no elimina la fila: pone `deleted_at`, sube `version` y añade un cambio con `op=delete`. El pull expone `deleted_at` (tomado del payload) y el cliente borra la fila local. Test: `test_delete_bumps_version_and_pull_returns_tombstone`.

No hay restauración: una fila borrada no se puede actualizar (responde `not_found`) y un `create` con el mismo id choca con `entity_exists`.

## 10. La prueba de dos clientes

`test_two_client_offline_edit_converges_with_one_conflict`:

1. El cliente A crea una cuenta (versión 1).
2. El cliente B hace pull y ve la versión 1.
3. A actualiza con `base_version=1` (versión 2, nombre "A").
4. B, que editó offline sobre la versión 1, hace push con `base_version=1`: recibe un conflicto con `server_version=2` y `server_payload.name == "A"`.
5. B hace pull desde su `next_seq` y converge a la versión 2.
6. El bootstrap de B y el pull de A devuelven el mismo estado; los `seq` son crecientes y únicos.

Los dos tokens son dos sesiones del mismo usuario (`auth_headers` registra e inicia sesión; `login` abre una segunda sesión), que es exactamente el caso de dos dispositivos de la misma persona.

## 11. Lo que no está implementado

- No hay outbox ni cliente de escritorio/Android en este repositorio: solo existen `fin-api`, `fin-cli` y `fin-web`. La web es online-first: escribe por REST y no mantiene `last_seq`.
- No hay UI de conflictos ni tabla local de conflictos.
- No hay límite de peticiones por dispositivo en `/sync/push`; solo el tope de 100 mutaciones por petición.
- No hay compactación ni retención del log: `changes` crece indefinidamente y bootstrap lee todas las filas.
- `seq` se asigna al insertar, no al confirmar. Con dos commits concurrentes, un cliente que avance el cursor podría saltarse un `seq` menor confirmado después. En v1 (un usuario, pocas escrituras concurrentes) es una ventana aceptada, documentada en el ADR 0006.

## 12. Ventajas y costes

| Ventaja | Coste |
|---|---|
| Un solo camino de escritura y un log auditable | El servidor es obligatorio para sincronizar |
| Idempotencia real ante reintentos | El cliente debe generar y conservar `mutation_id` |
| Conflictos explícitos y explicables | UI y decisiones humanas; no hay merge automático |
| Pull simple y paginado | El log crece, no hay compactación y el borrado es lógico |

## 13. Referencias

- [ADR 0002 — un solo servicio de mutaciones](../decisions/0002-mutation-service.md)
- [ADR 0006 — sincronización con el servidor como autoridad](../decisions/0006-server-authoritative-sync.md)
- Código: [mutations.py](../../apps/fin-api/src/fin_api/mutations.py), [routes/sync.py](../../apps/fin-api/src/fin_api/routes/sync.py), [models.py](../../apps/fin-api/src/fin_api/models.py)
- Pruebas: [test_sync.py](../../apps/fin-api/tests/test_sync.py)
- Ver también: [002 — Dinero sin floats](002-dinero-sin-floats.md)

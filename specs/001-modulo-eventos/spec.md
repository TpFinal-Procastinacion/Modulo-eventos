# Spec — Módulo de Eventos

Referencias obligatorias: [`CONSTITUTION.md`](../../CONSTITUTION.md) (arquitectura,
stack, contrato de mensajes, modelo de datos, reglas comunes). Esta spec no
redefine nada de eso; lo instancia en un diseño concreto para el servicio de
Eventos.

Estado: propuesta inicial, sin código todavía.

---

## 1. Qué es este servicio

Aplicación Spring Boot **headless** (sin `@RestController`, sin puertos HTTP
expuestos más allá de un eventual healthcheck de infraestructura — ver §8).
En el arranque registra tres listeners de Firestore vía Admin SDK y los deja
vivos durante todo el ciclo de vida del proceso. Cada listener es
independiente de los otros dos: mantiene su propio estado en memoria y
publica en su propia cola de RabbitMQ.

No hay lógica de negocio de dominio acá (rank, streak, challenges los calcula
quien escribe en Firestore). Este servicio solo **detecta transiciones de
estado ya persistidas** y las traduce a eventos.

---

## 2. Decisión de diseño transversal: una sola regla resuelve dos problemas

Antes de entrar listener por listener, conviene fijar una decisión que aplica
a los tres y que es la base para resolver los dos puntos abiertos del
enunciado (ranking previo, avalancha de arranque).

### 2.1 Cache en memoria, por qué y con qué alcance

Los `DocumentChange` que entrega un snapshot listener del Admin SDK **no
traen el valor anterior del campo** — solo el tipo de cambio (`ADDED`,
`MODIFIED`, `REMOVED`) y el documento nuevo completo. Para saber si `rank`,
`status` o `streakDays` *cambiaron* (y no solo que el documento se tocó),
hace falta comparar contra un valor anterior conocido.

Las alternativas y por qué se descartan:

- **Releer el documento anterior desde Firestore**: Firestore no guarda
  historial de campos por defecto; requeriría una colección de auditoría
  aparte, que implica *escribir* en Firestore — prohibido por la
  constitución (§1, §6: solo lectura).
- **Persistir el estado previo en una base externa** (Postgres, Redis):
  no está en el stack cerrado (§3 y §9 de la constitución fijan Java +
  Admin SDK + RabbitMQ, sin mencionar una base de datos adicional).
  Introducir una no está justificado por el tamaño del problema.
- **Cache en memoria del proceso**, indexado por path de documento
  (`groupId/memberId`, `groupId/challengeId`, `userId`): no requiere
  infraestructura nueva, vive naturalmente en el mismo proceso que ya
  mantiene la suscripción activa al listener, y su ciclo de vida coincide
  con el del listener (si el proceso se reinicia, el listener se
  re-suscribe desde cero de todos modos).

**Decisión: cache en memoria, un `Map` por listener**, con esta forma:

| Listener | Cache | Key | Value |
|---|---|---|---|
| `ranking_changed` | `Map<groupId, Map<userId, Integer>>` | groupId → userId | rank |
| `challenge_ended` | `Map<challengeDocPath, String>` | `groupId/challengeId` | status |
| `streak_broken` | `Map<userId, Integer>` | userId | streakDays |

Consecuencia aceptada: el cache es **por instancia del proceso** y no
sobrevive un restart ni se comparte entre réplicas. Esto es aceptable porque:

- El servicio se despliega como instancia única en Railway (no hay
  requisito de escalado horizontal en la constitución).
- Si en el futuro hiciera falta más de una instancia, cada listener tendría
  que particionarse por `groupId`/`userId` para evitar caches divergentes;
  eso queda fuera de alcance de esta spec y no se resuelve acá.
- Un reinicio del proceso no genera falsos positivos ni falsos negativos:
  ver §2.2, el reinicio se comporta exactamente igual que el arranque
  inicial (cache vacío → primer snapshot no publica nada → el sistema queda
  "recalibrado" con el estado real de Firestore).

### 2.2 Regla única: solo `MODIFIED` evalúa condición de publicación

Esta es la decisión central de la spec, porque resuelve **a la vez** la
avalancha de arranque y da una regla simple y uniforme para los tres
listeners:

> **`ADDED` y `REMOVED` nunca publican un evento.** `ADDED` solo siembra
> (o sobreescribe) la entrada del cache con el valor actual. `REMOVED` solo
> elimina la entrada del cache. **Únicamente `MODIFIED` evalúa la condición
> de disparo**, comparando el valor cacheado (el que había antes de este
> callback) contra el valor nuevo del documento.

Por qué esto alcanza para el arranque sin necesidad de un flag adicional
tipo "primera vez que corre este listener": el Admin SDK de Firestore
entrega, en el primer callback después de `addSnapshotListener(...)`, **todo
el estado existente como una ráfaga de `DocumentChange.Type.ADDED`** — nunca
como `MODIFIED`, porque desde la perspectiva del listener no hay un estado
previo del cual "modificarse". Como `ADDED` nunca publica, el arranque queda
resuelto como caso particular de la regla general, no como lógica especial
aparte. Esto también cubre, de arriba, el caso más raro de un *resync*
completo del stream de Firestore tras una reconexión con resume token
inválido (Google no lo documenta como frecuente, pero si ocurriera y
reenviara documentos existentes como `ADDED`, la regla los trata igual: solo
resiembra cache, no publica).

Nota sobre por qué **no** se usa un flag manual `initialized = true/false`
por listener: sería redundante con lo anterior y agrega una superficie de
bug (¿qué pasa si el flag se pisa mal en un resync parcial?). La regla
"solo `MODIFIED` dispara" es más simple y cubre el mismo caso sin estado
extra.

Consecuencia práctica para `ranking_changed`: esto también responde "cómo se
obtiene el ranking previo" — no se relee de ningún lado, es literalmente el
contenido del cache en memoria en el instante anterior a aplicar los
`MODIFIED` de este callback.

### 2.3 Agrupación por callback, no por documento

Un mismo callback de snapshot puede traer varios `DocumentChange` a la vez
(p. ej. un batch write en Firestore que cambia el `rank` de 5 miembros de
golpe, o un backfill que toca varios `groupId` distintos en la misma
colección de `collectionGroup`). Regla: **se agrupan los cambios por
`groupId` dentro del mismo callback**, y si al menos uno de esos cambios es
un `MODIFIED` que cumple la condición de disparo, se publica **un solo
evento por `groupId` afectado** (no uno por documento). Esto es
particularmente relevante para `ranking_changed`, cuyo payload lleva el
ranking completo del grupo, no un delta.

### 2.4 `timestamp` del evento

Se genera con el reloj del proceso en el momento de construir el evento
(`Instant.now()` en UTC, formateado ISO-8601), **no** con
`DocumentSnapshot.getUpdateTime()` de Firestore. Motivo: un mismo evento
`ranking_changed` puede agregar cambios de varios documentos con
`updateTime` distintos entre sí — no hay un único `updateTime` "correcto"
para elegir. Usar el instante de detección da un valor único, bien definido,
consistente entre los tres listeners.

### 2.5 Publicación en RabbitMQ y qué pasa si está caído

Aplica igual a los tres listeners, se describe una sola vez:

- Exchange por defecto (`""`), `routingKey` = nombre de la cola = `eventType`
  (consistente con "el nombre de la cola es igual al `eventType`" de la
  constitución — no hace falta declarar un exchange propio).
- Publicación con **publisher confirms** habilitado
  (`publisher-confirm-type: correlated`) y mensajes marcados como
  persistentes (`deliveryMode = PERSISTENT`), sobre cola durable (ya fijado
  en la constitución §3/§6).
- Reintento acotado con backoff exponencial ante fallo de publicación
  (p. ej. 3 intentos, arrancando en ~500ms) usando Spring Retry alrededor
  del `convertAndSend`. Si se agotan los reintentos (RabbitMQ caído o
  inalcanzable más allá de la ventana de retry), se **loguea en ERROR** el
  evento completo (JSON) junto con `groupId`/`userId` disponibles, y se
  **descarta** — no se persiste en ningún lado local para reintentar más
  tarde.
- **El cache en memoria se actualiza siempre**, haya podido publicarse el
  evento o no. El cache representa el estado real conocido de Firestore, no
  el estado de lo que se logró entregar a RabbitMQ. Esto garantiza que la
  *próxima* transición real se siga detectando correctamente aunque esta se
  haya perdido por la caída del broker.
- Consecuencia aceptada explícitamente: si RabbitMQ está caído más tiempo
  que la ventana de reintento, esa transición puntual **no se notifica
  nunca** (no hay outbox durable en el stack cerrado de la constitución).
  Es un gap de "mejor esfuerzo" del lado productor, acotado a la ventana de
  outage, y consistente con no introducir infraestructura adicional fuera
  de lo decidido en §3/§9 de la constitución.
- La reconexión propia de Firestore (stream gRPC) la maneja el Admin SDK
  internamente para errores transitorios; un error persistente (p. ej.
  credenciales inválidas) no se puede autoreparar desde la app — se loguea
  en ERROR con el detalle del `FirestoreException` recibido en el callback
  de error del listener, sin exponer stack trace de credenciales (regla
  general de la constitución §6).

### 2.6 Manejo defensivo por documento

Un documento con el campo relevante ausente o nulo (p. ej. un miembro recién
agregado sin `rank` todavía asignado) se **excluye** del cache y de la
comparación — no cuenta como cambio, no rompe el procesamiento del resto del
callback. Cualquier excepción al procesar un documento individual se
atrapa y loguea en WARN sin interrumpir el procesamiento de los demás
documentos del mismo callback ni la suscripción del listener.

---

## 3. Listener 1 — `ranking_changed`

**Ruta escuchada**: `collectionGroup("members")` — es decir, la subcolección
`/groups/{groupId}/members` de **todos** los grupos a la vez, vía
`Firestore.collectionGroup("members").addSnapshotListener(...)`. No se
itera grupo por grupo con un listener individual por grupo: un solo
listener de collection group cubre todos, y no requiere conocer de antemano
la lista de `groupId` existentes.

`groupId` de cada documento se obtiene del path:
`doc.getReference().getParent().getParent().getId()`
(`.getParent()` sobre el `DocumentReference` del miembro da la
`CollectionReference` `members`; `.getParent()` sobre esa da el
`DocumentReference` del grupo; `.getId()` de ese es el `groupId`).
`userId` es `doc.getId()`.

### 3.1 Condición que dispara publicación

Por cada callback:

1. Agrupar los `DocumentChange` recibidos por `groupId`.
2. Para cada `groupId` con al menos un `DocumentChange` de tipo `MODIFIED`
   donde `newRank != cachedRank` (y ambos no nulos): ese grupo tiene
   "ranking changed".
3. Para esos grupos: tomar el cache completo de `userId → rank` **antes**
   de aplicar los cambios de este callback → `previousRanking`. Aplicar
   todos los `ADDED`/`MODIFIED`/`REMOVED` del callback sobre el cache →
   `newRanking`. Publicar un evento por grupo con ambos snapshots
   completos (no solo los miembros que cambiaron).

### 3.2 Condiciones que NO deben disparar nada

- `ADDED` (miembro nuevo entra al grupo): solo siembra su `rank` en el
  cache. No hay "rank anterior" del cual haya cambiado — por definición no
  es una transición.
- `REMOVED` (miembro sale del grupo): solo se elimina del cache. No es un
  cambio de `rank`, es un cambio de membresía — fuera del alcance de este
  listener.
- `MODIFIED` donde cambió `displayName` o `joinedAt` pero **no** `rank`:
  no dispara. Se compara puntualmente el campo `rank`, no "el documento
  cambió".
- `MODIFIED` donde `newRank == cachedRank` (reenvío de un snapshot
  idéntico, p. ej. por reconexión del stream): no dispara.
- El snapshot inicial completo al arrancar el listener (o tras un resync):
  llega como `ADDED`, cubierto por el punto anterior.

### 3.3 Payload exacto

```json
{
  "eventType": "ranking_changed",
  "groupId": "string",
  "previousRanking": [{ "userId": "string", "rank": 1 }],
  "newRanking":      [{ "userId": "string", "rank": 1 }],
  "timestamp": "ISO-8601"
}
```

- `groupId`: el grupo agrupado en §3.1.
- `previousRanking` / `newRanking`: **todos** los miembros presentes en el
  cache de ese grupo (antes/después), no solo los que cambiaron.
  Recomendado (no exigido por el contrato) ordenar ascendente por `rank`
  para legibilidad y diffs estables en logs — no afecta el consumidor,
  que debe tratar el array como no ordenado salvo que se documente lo
  contrario en el contrato.
- `timestamp`: instante de detección, ver §2.4.

### 3.4 RabbitMQ caído

Ver política común §2.5. Cola: `ranking_changed`, durable, mensaje
persistente.

### 3.5 Arranque

Ver §2.2 — no hace falta lógica adicional: el snapshot inicial llega como
`ADDED` para cada miembro existente de cada grupo, que solo siembra el
cache sin publicar.

---

## 4. Listener 2 — `challenge_ended`

**Ruta escuchada**: `collectionGroup("challenges")` — subcolección
`/groups/{groupId}/challenges` de todos los grupos, vía
`Firestore.collectionGroup("challenges").addSnapshotListener(...)`.

`groupId` y `challengeId` se obtienen del path igual que en §3
(`groupId` = abuelo del documento, `challengeId` = `doc.getId()`).

### 4.1 Condición que dispara publicación

`DocumentChange` de tipo `MODIFIED` donde:

```
cachedStatus == "active"  &&  newStatus == "closed"
```

Es una comparación de la **transición exacta**, no de "el status nuevo es
closed". Se publica un evento por documento que cumple esto (no hay
agregación entre challenges distintos: a diferencia de ranking, acá el
payload es puntual por `challengeId`, así que no hace falta agrupar por
grupo).

### 4.2 Condiciones que NO deben disparar nada

- `ADDED` de un challenge creado directamente con `status: "closed"` (p. ej.
  carga de datos de prueba o migración): no hay transición observada desde
  `"active"`, solo se siembra el cache.
- `MODIFIED` con cualquier transición que no sea exactamente
  `active → closed`: por ejemplo `upcoming → active`, `active → cancelled`
  (si existiera ese status), o `closed → active` (reapertura). Ninguna
  dispara.
- `MODIFIED` donde cambia `winner`, `finalRanking`, `dailyLimitMin`,
  `strictMode`, `startDate` o `endDate` pero `status` no cambió: no
  dispara — se compara puntualmente `status`, no el documento entero.
- `MODIFIED` con `newStatus == cachedStatus` (reenvío de snapshot
  idéntico): no dispara.
- `REMOVED`: solo se elimina del cache, no dispara nada.
- Snapshot inicial de arranque: llega como `ADDED`, cubierto arriba.

Caso intencional que **sí** dispara de nuevo: si un challenge se reabre
(`closed → active`, no dispara — ver arriba) y luego se vuelve a cerrar
(`active → closed`), esa segunda transición **sí** publica un nuevo evento.
La regla es puramente sobre la transición observada en cada `MODIFIED`, no
sobre "ya avisé una vez para este challenge".

### 4.3 Payload exacto

```json
{
  "eventType": "challenge_ended",
  "groupId": "string",
  "challengeId": "string",
  "timestamp": "ISO-8601"
}
```

### 4.4 RabbitMQ caído

Ver política común §2.5. Cola: `challenge_ended`, durable, mensaje
persistente.

### 4.5 Arranque

Ver §2.2. Sin lógica adicional.

---

## 5. Listener 3 — `streak_broken`

**Ruta escuchada**: colección raíz `/users` completa, vía
`Firestore.collection("users").addSnapshotListener(...)`.

`userId` es `doc.getId()`.

### 5.1 Condición que dispara publicación

`DocumentChange` de tipo `MODIFIED` donde:

```
newStreakDays < cachedStreakDays   (ambos no nulos)
```

Estrictamente menor — un valor igual no es una "baja".

### 5.2 A qué `groupId` se publica — decisión y justificación

Un usuario puede estar en varios grupos (`groupIds[]`), pero el contrato de
`streak_broken` (fijado en la constitución, no se toca acá) lleva un solo
`groupId` por evento, no un array. Opciones consideradas:

- **Elegir el primer elemento de `groupIds[]`**: se descarta. El orden de
  ese array no tiene garantía de significado (puede ser orden de alta,
  puede reordenarse desde la app Android/panel admin sin que eso implique
  nada semántico). Elegir "el primero" sería arbitrario y silenciosamente
  ignoraría la racha rota en el resto de los grupos del usuario, que es
  información igual de válida para cualquiera de ellos.
- **Publicar un solo evento sin `groupId`** (o con `null`): se descarta
  directamente — el contrato no admite campos nulos ni ausentes, todos los
  campos listados son obligatorios (regla general de la constitución §4:
  "sin campos extra fuera de los listados", y por simetría ningún campo
  definido se omite).
- **Publicar un evento por cada grupo en `groupIds[]` (fan-out)**: **elegida**.

**Justificación de fan-out**: los otros dos eventos (`ranking_changed`,
`challenge_ended`) son inherentemente eventos *scoped a un grupo* — ocurren
dentro de la subcolección de ese grupo. `streak_broken` ocurre a nivel de
usuario, pero su consumidor (Notificaciones) lo va a usar presumiblemente
para avisar a los compañeros de grupo de que alguien cortó su racha —  esa
es información relevante en **cada** grupo donde ese usuario participa, no
solo en uno. Publicar un evento por grupo mantiene la misma granularidad
"evento = por grupo" que ya tienen los otros dos tipos, en vez de introducir
una excepción ad hoc.

Detalle: se lee `groupIds[]` del documento **en el momento del cambio**
(valor actual, no cacheado) — se notifica a los grupos a los que el usuario
pertenece *ahora*, no a los que pertenecía en algún momento anterior.

**Caso borde**: si `groupIds` está vacío en el momento de la baja de racha,
no hay a quién notificar — no se publica ningún evento, se loguea en INFO
(no es un error, es un estado válido: usuario sin grupos activos). El
cache de `streakDays` se actualiza de todas formas.

Todos los eventos fanned-out para una misma transición comparten el mismo
`timestamp` (calculado una vez antes del loop de publicación, no uno por
grupo).

### 5.3 Condiciones que NO deben disparar nada

- `ADDED` (usuario nuevo, o primera vez que el listener ve el documento):
  solo siembra `streakDays` en el cache.
- `REMOVED` (borrado de cuenta): solo se elimina del cache.
- `MODIFIED` con `newStreakDays >= cachedStreakDays` (racha igual o subió):
  no dispara.
- `MODIFIED` donde cambia `groupIds`, `fcmToken`, `displayName`,
  `totalMinutes`, `lastUsageAt`, etc., pero `streakDays` no cambió: no
  dispara — se compara puntualmente ese campo.
- `MODIFIED` con `newStreakDays == cachedStreakDays` (reenvío de snapshot
  idéntico): no dispara.
- Snapshot inicial de arranque: `ADDED`, cubierto arriba.

### 5.4 Payload exacto

```json
{
  "eventType": "streak_broken",
  "userId": "string",
  "groupId": "string",
  "timestamp": "ISO-8601"
}
```

Un evento **por cada** `groupId` en `groupIds[]` del usuario en ese
momento (ver §5.2), mismo `userId` y mismo `timestamp` en todos.

### 5.5 RabbitMQ caído

Ver política común §2.5. Cola: `streak_broken`, durable, mensaje
persistente. Si el fan-out publica a varios grupos y solo algunas
publicaciones fallan, cada una se reintenta/descarta independientemente
(no es atómico entre grupos — no hay motivo para que la caída al publicar
para el grupo A bloquee el intento para el grupo B).

### 5.6 Arranque

Ver §2.2. Sin lógica adicional.

---

## 6. Qué lee de Firestore y qué NO escribe

### Lee (y nada más que esto)

| Path | Campos usados |
|---|---|
| `collectionGroup("members")` | `rank` (más `userId`/`groupId` derivados del path) |
| `collectionGroup("challenges")` | `status` (más `groupId`/`challengeId` del path) |
| `/users/{userId}` | `streakDays`, `groupIds[]` (más `userId` del path) |

No lee `/groups/{groupId}` como documento propio (`name`, `createdBy`,
`inviteCode`, `appsToTrack[]`, `activeChallenge`) — ningún listener de este
servicio necesita esos campos. Tampoco lee `displayName`, `email`,
`fcmToken`, `totalMinutes`, `lastUsageAt` de `/users` ni `joinedAt`,
`displayName` de `/members`, ni `startDate`, `endDate`, `winner`,
`finalRanking`, `dailyLimitMin`, `strictMode` de `/challenges` — están en
el modelo de datos pero son irrelevantes para detectar las tres
transiciones que este servicio traduce a eventos.

### No escribe

Cero llamadas a `set`/`update`/`delete`/`create` sobre Firestore en todo el
servicio (regla dura de la constitución §1/§6). Recomendado como defensa en
profundidad, no solo disciplina de código: el `FIREBASE_SERVICE_ACCOUNT_JSON`
de este servicio debería tener un rol IAM de solo lectura sobre Firestore,
para que un bug no pueda escribir aunque el código lo intentara.

---

## 7. Qué NO hace este módulo (límite con Notificaciones)

- No resuelve destinatarios ni lee `fcmToken` — eso lo hace Notificaciones
  a partir del `userId`/`groupId` que va en el evento.
- No arma payload de FCM ni llama a `FirebaseMessaging` — cero dependencia
  del SDK de Messaging.
- No consume colas de RabbitMQ ni hace `ack`/`nack` — es productor puro. El
  ciclo `ack` manual descripto en la constitución (§2, §6) es responsabilidad
  del lado consumidor (Notificaciones).
- No expone HTTP — ni para salud de negocio ni para triggers manuales
  (un healthcheck de infraestructura tipo Actuator, si se agrega, no es un
  endpoint de dominio y no forma parte de este alcance).
- No valida ni recalcula lógica de negocio (qué es "top rank", si un
  `strictMode` se respetó, cómo se calculó `finalRanking`): esa lógica ya
  corrió en quien escribió el cambio en Firestore (API REST / panel admin /
  app Android, todos fuera de este repo). Este servicio solo detecta que el
  campo ya persistido cambió y lo traduce a evento.
- No mantiene histórico persistente de rankings o rachas más allá del
  cache en memoria efímero necesario para diffing (§2.1) — no es un
  servicio de auditoría ni de analytics.
- No garantiza entrega durable ante una caída prolongada de RabbitMQ más
  allá de la ventana de reintento (§2.5) — no implementa outbox pattern ni
  cola de reintento persistente, por estar fuera del stack cerrado de la
  constitución.

---

## 8. Fuera de alcance de esta spec (a decidir después, no bloquea el diseño de arriba)

- Métricas/observabilidad más allá de logging estructurado con `groupId`/
  `userId` (regla común de la constitución §6) — si se agrega
  Micrometer/Actuator, es un healthcheck de infraestructura, no cambia nada
  de lo especificado acá.
- Estrategia de escalado horizontal (hoy: instancia única, cache local
  válido — ver §2.1).
- Formato exacto de logs (nivel, structured logging vs texto plano) — se
  deja a convención de implementación dentro de las reglas de §6/§7 de la
  constitución.

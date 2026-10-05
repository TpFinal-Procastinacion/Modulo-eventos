# Spec — Listeners de Firestore (capa de orquestación)

Referencias obligatorias: [`CONSTITUTION.md`](../../CONSTITUTION.md),
[`specs/001-modulo-eventos/spec.md`](../001-modulo-eventos/spec.md) §2.1–§2.6
y §3–§6, [`specs/002-event-publisher/spec.md`](../002-event-publisher/spec.md)
y [`specs/003-estado-previo/spec.md`](../003-estado-previo/spec.md). Esta
spec no redefine el contrato de mensajes, la estructura de las caches ni el
mecanismo de reintento de `EventPublisher` — instancia el diseño concreto
de las clases del paquete `com.mtn.eventos.listener`:
`RankingChangedListener`, `ChallengeEndedListener`, `StreakBrokenListener`
y `FirestoreListenerRegistrar`.

Estado: propuesta, sin código todavía.

---

## 1. Rol de esta capa

Los listeners son la **capa de orquestación** del servicio: el único punto
donde se juntan las tres piezas ya especificadas por separado.

```
Firestore (snapshot) → [listener: decide si hubo cambio real, usando la cache] → arma el DTO → EventPublisher.publishX(dto)
```

Cada listener depende de exactamente tres cosas, inyectadas por
constructor: `Firestore` (para registrarse), **su propia** cache de
`specs/003-estado-previo/spec.md` (`GroupRankingCache`,
`ChallengeStatusCache` o `StreakCache` — nunca la de otro listener) y
`EventPublisher` (`specs/002-event-publisher/spec.md`). Ningún listener
conoce a los otros dos ni comparte estado con ellos.

### 1.1 Decisión de diseño ya tomada (no se renegocia)

El listener arma el **DTO completo**, `timestamp` incluido —
`EventPublisher` lo recibe ya construido y no le agrega ni le cambia nada
(`specs/002-event-publisher/spec.md` §1.1). Para el fan-out de
`streak_broken` (§4.7) se genera **un solo** `Instant.now()` por evento de
racha rota — antes de empezar a iterar `groupIds[]` — y ese mismo valor,
ya formateado a `String` ISO-8601, va en los N DTOs del fan-out.

### 1.2 División de responsabilidad de logging

Para no duplicar líneas de log entre esta capa y `EventPublisher`: **cada
listener loguea sus propias decisiones de detección** (sembró, no hubo
cambio, hubo cambio y va a delegar) — nunca el resultado de la publicación
en sí. **`EventPublisher` es quien loguea el resultado de publicar**
(éxito con cuántos intentos, o agotamiento de reintentos —
`specs/002-event-publisher/spec.md` §2.1, §6). Un listener nunca escribe
un log tipo "evento publicado" ni "publicación falló" — eso ya lo cubre la
capa de abajo, y duplicarlo sería ruido.

---

## 2. Listener 1 — `RankingChangedListener` (`ranking_changed`)

### 2.1 Ruta exacta que escucha

```java
firestore.collectionGroup("members").addSnapshotListener((snapshot, error) -> onEvent(snapshot, error));
```

Es decir, la subcolección `/groups/{groupId}/members` de **todos** los
grupos a la vez — un solo listener de *collection group*, no uno por
`groupId` (no hace falta conocer de antemano la lista de grupos
existentes, y evita administrar N suscripciones dinámicas).

### 2.2 Cómo se extrae `groupId` del path

El documento del miembro (`/groups/{groupId}/members/{userId}`) **no**
guarda `groupId` como campo propio (modelo de datos, `CONSTITUTION.md`
§5: los campos de `/groups/{groupId}/members/{userId}` son solo
`displayName`, `joinedAt`, `rank`) — no hay atajo posible, `groupId` sale
únicamente de navegar el path de la referencia:

```java
String groupId = change.getDocument()
        .getReference()      // DocumentReference: /groups/{groupId}/members/{userId}
        .getParent()          // CollectionReference: /groups/{groupId}/members
        .getParent()          // DocumentReference: /groups/{groupId}
        .getId();              // "{groupId}"

String userId = change.getDocument().getId();  // "{userId}", ya es el id del doc del miembro
```

### 2.3 Qué cuenta exactamente como "cambió el ranking"

A nivel de un miembro individual: un `DocumentChange` de tipo `MODIFIED`
donde `newRank != cachedRank`, con ambos valores no nulos —
`cachedRank = before.get(userId)`, siendo `before` el snapshot de
`GroupRankingCache` para ese `groupId` tomado **antes** de aplicar los
cambios de este callback (§2.4). A nivel de grupo: si **al menos un**
miembro del grupo cumple esa condición dentro del mismo callback, ese
grupo entero tiene "ranking changed" y se publica **un solo evento** con
el ranking completo del grupo (spec del módulo §2.3/§3.1) — no un evento
por miembro.

### 2.4 Agrupación: un callback puede traer miembros de varios grupos

Regla: **se particiona primero por `groupId`, y cada partición se procesa
de forma completamente aislada** — nunca se arma un `previousRanking`/
`newRanking` mezclando miembros de dos grupos distintos.

```java
private void onEvent(QuerySnapshot snapshot, FirestoreException error) {
    if (error != null) { handleListenerError("ranking_changed", error); return; }

    Map<String, List<DocumentChange>> byGroup = new LinkedHashMap<>();
    for (DocumentChange change : snapshot.getDocumentChanges()) {
        String groupId = extractGroupId(change.getDocument());
        byGroup.computeIfAbsent(groupId, k -> new ArrayList<>()).add(change);
    }

    for (var entry : byGroup.entrySet()) {
        processGroup(entry.getKey(), entry.getValue());
    }
}

private void processGroup(String groupId, List<DocumentChange> changes) {
    Map<String, Integer> before = groupRankingCache.snapshot(groupId);  // UNA vez por grupo, ver 003 §2.2
    boolean changed = false;

    for (DocumentChange change : changes) {
        try {
            changed |= applyMemberChange(groupId, change, before);
        } catch (RuntimeException ex) {
            log.warn("Error procesando cambio de miembro: groupId={}, exceptionType={}, exceptionMessage={}",
                    groupId, ex.getClass().getName(), ex.getMessage());
        }
    }

    if (changed) {
        Map<String, Integer> after = groupRankingCache.snapshot(groupId);
        log.info("Cambio de ranking detectado: groupId={}, previousSize={}, newSize={}",
                groupId, before.size(), after.size());
        eventPublisher.publishRankingChanged(buildEvent(groupId, before, after));
    } else {
        log.debug("Callback de members procesado sin cambio de ranking real: groupId={}", groupId);
    }
}
```

`applyMemberChange` es donde vive el `switch` sobre `change.getType()`
(§2.5/§2.6). Devuelve `true` únicamente si ese miembro puntual cumplió la
condición de §2.3 — el `|=` acumula si **algún** miembro del grupo disparó,
sin que un miembro sin cambio "apague" lo que ya disparó otro.

El `try/catch` está **por documento**, no por grupo ni por callback:
una excepción al procesar un miembro (por ejemplo, un cast inesperado al
leer un campo) se loguea en `WARN` — sin `Throwable` como argumento del
logger, solo `exceptionType`/`exceptionMessage` como `String`, misma
regla de `specs/002-event-publisher/spec.md` §6 — y **no** interrumpe ni
el resto de los miembros de ese grupo ni el procesamiento de los otros
grupos del mismo callback (spec del módulo §2.6).

### 2.5 Condiciones que NO deben disparar nada

| Caso | Qué hace el listener |
|---|---|
| `ADDED` (miembro nuevo entra al grupo) | Solo `groupRankingCache.put(groupId, userId, rank)` si `rank` no es nulo. No hay "rank anterior" del cual haya cambiado — no evalúa ninguna condición de disparo. |
| `ADDED` con `rank` ausente/nulo (miembro recién agregado sin rank asignado todavía) | No se cachea nada para ese miembro (excluido, spec del módulo §2.6) — ni `put` ni `remove`. |
| `REMOVED` (miembro sale del grupo) | Solo `groupRankingCache.remove(groupId, userId)`. No es un cambio de `rank`, es un cambio de membresía. |
| `MODIFIED` donde cambió `displayName` o `joinedAt` pero no `rank` | El listener no inspecciona qué campo cambió puntualmente en Firestore — simplemente lee el `rank` actual del documento y lo compara contra el cacheado; si son iguales, no dispara, sin importar qué otro campo se haya tocado. |
| `MODIFIED` con `newRank == cachedRank` (reenvío de snapshot idéntico, p. ej. por reconexión del stream) | `groupRankingCache.put` igual (no-op semántico), no dispara. |
| `MODIFIED` con `rank` ausente/nulo en el documento nuevo | Excluido de la comparación (spec del módulo §2.6): no se actualiza el cache para ese miembro, no dispara. |
| Ráfaga inicial de arranque | Llega como `ADDED` para cada miembro existente de cada grupo — cubierto por la primera fila. Ver §5.5 para el mecanismo general. |

### 2.6 Cómo construye el DTO

```java
private RankingChangedEvent buildEvent(String groupId, Map<String, Integer> before, Map<String, Integer> after) {
    return RankingChangedEvent.builder()
            .groupId(groupId)
            .previousRanking(toSortedEntries(before))
            .newRanking(toSortedEntries(after))
            .timestamp(DateTimeFormatter.ISO_INSTANT.format(Instant.now()))
            .build();
}
```

- `groupId`: el de la partición procesada (§2.4).
- `previousRanking` / `newRanking`: **todos** los miembros presentes en
  `before`/`after` respectivamente (no solo los que cambiaron) —
  `GroupRankingCache.snapshot(groupId)` ya devuelve el grupo completo
  (`specs/003-estado-previo/spec.md` §2.2). `toSortedEntries` convierte el
  `Map<userId, rank>` a `List<RankingEntry>` ordenado ascendente por
  `rank` — no lo exige el contrato (el consumidor debe tratar el array
  como no ordenado), es solo para que los logs y los diffs manuales sean
  legibles.
- `timestamp`: `Instant.now()` tomado en este momento — una sola vez por
  grupo publicado, no reutilizado entre grupos distintos del mismo
  callback (a diferencia de `streak_broken`, acá no hay fan-out: cada
  grupo es un evento independiente con su propio instante de detección,
  spec del módulo §2.4).
- `eventType`: fijo `"ranking_changed"` (default del builder del DTO,
  `specs/001-modulo-eventos/plan.md` FASE 3) — el listener no lo setea a
  mano.

### 2.7 Qué loguea

| Caso | Nivel | Campos |
|---|---|---|
| `ADDED`, `rank` presente | `DEBUG` | `groupId`, `userId`, `rank` |
| `ADDED`/`MODIFIED`, `rank` ausente/nulo | `DEBUG` | `groupId`, `userId` |
| `REMOVED` | `DEBUG` | `groupId`, `userId` |
| `MODIFIED` sin cambio real | `DEBUG` | `groupId`, `userId`, `rank` |
| Grupo con cambio real detectado (antes de delegar) | `INFO` | `groupId`, `previousSize`, `newSize` |
| Callback de un grupo sin cambios | `DEBUG` | `groupId` |
| Excepción procesando un miembro | `WARN` | `groupId`, `exceptionType`, `exceptionMessage` (sin `Throwable`) |

El resultado de la publicación en sí (éxito/reintentos/descarte) no lo
loguea este listener — ver §1.2.

---

## 3. Listener 2 — `ChallengeEndedListener` (`challenge_ended`)

### 3.1 Ruta exacta que escucha

```java
firestore.collectionGroup("challenges").addSnapshotListener((snapshot, error) -> onEvent(snapshot, error));
```

Subcolección `/groups/{groupId}/challenges` de todos los grupos.

### 3.2 Cómo se extraen `groupId` y `challengeId` del path

Mismo patrón que §2.2 — tampoco hay campo `groupId` propio en el documento
de challenge (`CONSTITUTION.md` §5: campos de `/groups/{groupId}/challenges/{challengeId}`
son `startDate`, `endDate`, `status`, `strictMode`, `dailyLimitMin`,
`winner`, `finalRanking`, ninguno es `groupId`):

```java
String groupId = change.getDocument().getReference().getParent().getParent().getId();
String challengeId = change.getDocument().getId();
```

A diferencia de `ranking_changed`, acá no hace falta agrupar por
`groupId` para armar el payload (spec del módulo §4.1: el payload es
puntual por `challengeId`, no lleva una lista) — cada `DocumentChange` se
procesa independientemente, sin partición previa.

### 3.3 Condición precisa que dispara la publicación

```java
String key = ChallengeStatusCache.keyOf(groupId, challengeId);
String cachedStatus = challengeStatusCache.get(key);
String newStatus = change.getDocument().getString("status");
boolean dispara = "active".equals(cachedStatus) && "closed".equals(newStatus);
```

Transición **exacta** `active → closed`, no "el status nuevo es closed" a
secas (spec del módulo §4.1).

### 3.4 Reapertura y nuevo cierre

Un challenge que pasa `active → closed` (dispara, evento 1), luego se
reabre `closed → active` (no dispara — la condición de §3.3 exige que
`cachedStatus` sea `"active"`, y en ese momento `cachedStatus` es
`"closed"`; solo se actualiza el cache a `"active"`) y luego se vuelve a
cerrar `active → closed` (**dispara de nuevo**, evento 2).

**El listener publica un segundo evento**, porque no existe ningún
recuerdo de "ya avisé una vez para este `challengeId`" — la única memoria
que tiene es `ChallengeStatusCache`, que guarda el **último** status
conocido, no un historial ni un flag de "ya notificado". La condición se
evalúa siempre contra el estado inmediatamente anterior, transición por
transición; cada `active → closed` real, sin importar cuántas veces ya
haya pasado antes para el mismo `challengeId`, es una transición nueva y
se trata como tal. No agregar ese flag es deliberado: por diseño de datos
un desafío reabierto y vuelto a cerrar es, para cualquier consumidor
corriente (Notificaciones), una novedad tan real como la primera vez —
suprimir el segundo aviso requeriría inventar una noción de "challenge ya
notificado" que ni el contrato de mensajes ni el modelo de datos de
Firestore contemplan.

### 3.5 Condiciones que NO deben disparar nada

| Caso | Qué hace el listener |
|---|---|
| `ADDED` de un challenge creado directamente con `status: "closed"` (carga de datos de prueba, migración) | Solo `challengeStatusCache.put(key, "closed")`. No hay transición observada desde `"active"` — nunca pasó por la rama `MODIFIED`. |
| `ADDED` con `status` ausente/nulo | Excluido del cache (mismo criterio defensivo que §2.5). |
| `MODIFIED` con cualquier transición que no sea `active → closed` (`upcoming → active`, `active → cancelled` si existiera, `closed → active`) | Se actualiza el cache al nuevo status, no dispara. |
| `MODIFIED` donde cambia `winner`, `finalRanking`, `dailyLimitMin`, `strictMode`, `startDate` o `endDate` pero `status` no cambió | Se compara puntualmente `status`; si es igual al cacheado, no dispara sin importar qué otro campo cambió. |
| `MODIFIED` con `newStatus == cachedStatus` (reenvío idéntico) | No dispara. |
| `REMOVED` | Solo `challengeStatusCache.remove(key)`. |
| Ráfaga inicial de arranque | `ADDED`, cubierto arriba. |

### 3.6 Cómo construye el DTO

```java
private ChallengeEndedEvent buildEvent(String groupId, String challengeId) {
    return ChallengeEndedEvent.builder()
            .groupId(groupId)
            .challengeId(challengeId)
            .timestamp(DateTimeFormatter.ISO_INSTANT.format(Instant.now()))
            .build();
}
```

Sin fan-out, sin agregación: un evento por documento que cumple §3.3,
`groupId`/`challengeId` extraídos en §3.2, `timestamp` generado en el
momento de la detección de esa transición puntual.

### 3.7 Qué loguea

| Caso | Nivel | Campos |
|---|---|---|
| `ADDED`, `status` presente | `DEBUG` | `groupId`, `challengeId`, `status` |
| `ADDED`/`MODIFIED`, `status` ausente/nulo | `DEBUG` | `groupId`, `challengeId` |
| `REMOVED` | `DEBUG` | `groupId`, `challengeId` |
| `MODIFIED` con transición distinta de `active→closed` (incluye reapertura) | `DEBUG` | `groupId`, `challengeId`, `cachedStatus`, `newStatus` |
| `MODIFIED` con `active → closed` detectado (antes de delegar) | `INFO` | `groupId`, `challengeId` |
| Excepción procesando un documento | `WARN` | `groupId`/`challengeId` si se pudieron extraer, `exceptionType`, `exceptionMessage` |

---

## 4. Listener 3 — `StreakBrokenListener` (`streak_broken`)

### 4.1 Ruta exacta que escucha

```java
firestore.collection("users").addSnapshotListener((snapshot, error) -> onEvent(snapshot, error));
```

Colección raíz `/users` completa (no es un *collection group*, es la
única colección de nivel superior relevante).

### 4.2 Cómo se extrae `userId`

```java
String userId = change.getDocument().getId();
```

Sin navegación de path — `/users/{userId}` es de primer nivel, el id del
documento es directamente el `userId`.

### 4.3 Condición precisa que dispara la publicación

```java
Long newStreakDays = change.getDocument().getLong("streakDays");
Integer cachedStreakDays = streakCache.get(userId);
boolean dispara = newStreakDays != null && cachedStreakDays != null
        && newStreakDays < cachedStreakDays;
```

Estrictamente menor (spec del módulo §5.1) — un valor igual o mayor no
dispara.

### 4.4 Un usuario puede estar en varios grupos: ¿un evento o varios?

**Se publica un evento por cada `groupId` de `groupIds[]` del usuario**
(fan-out) — decisión ya fijada y justificada en
`specs/001-modulo-eventos/spec.md` §5.2, que esta spec no reabre. Resumen
de la justificación para este documento: el contrato de `streak_broken`
lleva un solo `groupId` por evento (no un array), y de las tres opciones
consideradas — tomar el primer elemento de `groupIds[]` (arbitrario,
descartada), publicar sin `groupId` (el contrato no admite campos nulos,
descartada) o publicar un evento por grupo — la tercera es la elegida
porque mantiene la misma granularidad "evento = por grupo" que ya tienen
`ranking_changed` y `challenge_ended`, y porque cortar una racha es
información relevante para **cada** grupo del usuario, no solo para uno.

`groupIds[]` se lee del documento **en el momento del `MODIFIED`** (valor
actual, no cacheado — este listener nunca cachea `groupIds`, solo
`streakDays`, `specs/003-estado-previo/spec.md` §4.1): se notifica a los
grupos a los que el usuario pertenece *ahora*, no a los que pertenecía en
algún momento anterior.

### 4.5 Qué pasa si `streakDays` baja pero `groupIds` está vacío

**No se publica ningún evento** — no hay a quién notificar, un `for` sobre
una lista vacía simplemente no itera. Esto **no es un error**: es un
estado de dominio válido (usuario sin grupos activos en este momento), se
loguea en `INFO`, no en `WARN` ni `ERROR`. El cache de `streakDays` se
actualiza de todas formas (§9 de `specs/003-estado-previo/spec.md`,
independiente de si hubo o no publicación).

### 4.6 Condiciones que NO deben disparar nada

| Caso | Qué hace el listener |
|---|---|
| `ADDED` (usuario nuevo, o primera vez que el listener ve el documento) | Solo `streakCache.put(userId, streakDays)` si el campo no es nulo. |
| `ADDED`/`MODIFIED` con `streakDays` ausente/nulo | Excluido del cache (mismo criterio defensivo de §2.5/§3.5). |
| `REMOVED` (borrado de cuenta) | Solo `streakCache.remove(userId)`. |
| `MODIFIED` con `newStreakDays >= cachedStreakDays` (racha igual o subió) | Se actualiza el cache al valor nuevo, no dispara. |
| `MODIFIED` con `newStreakDays == cachedStreakDays` (reenvío idéntico) | Caso particular del anterior — no dispara. |
| `MODIFIED` donde cambia `groupIds`, `fcmToken`, `displayName`, `totalMinutes`, `lastUsageAt`, etc., pero `streakDays` no cambió | No dispara — se compara puntualmente `streakDays`, sin importar qué otro campo del documento haya cambiado (incluido el propio `groupIds[]`: que el usuario se una o salga de un grupo, por sí solo, nunca dispara este evento). |
| Ráfaga inicial de arranque | `ADDED`, cubierto arriba. |

### 4.7 Cómo construye el DTO y el `timestamp` compartido del fan-out

```java
private void applyUserChange(DocumentChange change) {
    String userId = change.getDocument().getId();
    switch (change.getType()) {
        case ADDED -> seedIfPresent(userId, change.getDocument());
        case REMOVED -> { streakCache.remove(userId); log.debug("Usuario eliminado del cache: userId={}", userId); }
        case MODIFIED -> handleModified(userId, change.getDocument());
    }
}

private void handleModified(String userId, DocumentSnapshot doc) {
    Long newStreakDays = doc.getLong("streakDays");
    Integer cachedStreakDays = streakCache.get(userId);
    if (newStreakDays == null) {
        log.debug("streakDays ausente, se excluye: userId={}", userId);
        return;
    }
    streakCache.put(userId, newStreakDays.intValue());  // siempre, dispare o no

    if (cachedStreakDays == null || newStreakDays >= cachedStreakDays) {
        log.debug("Sin baja de racha: userId={}, cachedStreakDays={}, newStreakDays={}", userId, cachedStreakDays, newStreakDays);
        return;
    }

    List<String> groupIds = doc.get("groupIds", List.class);  // valor ACTUAL, no cacheado
    if (groupIds == null || groupIds.isEmpty()) {
        log.info("Racha rota sin grupos a notificar: userId={}, newStreakDays={}", userId, newStreakDays);
        return;
    }

    String timestamp = DateTimeFormatter.ISO_INSTANT.format(Instant.now());  // UNA vez para todo el fan-out
    log.info("Racha rota detectada: userId={}, cachedStreakDays={}, newStreakDays={}, groupCount={}",
            userId, cachedStreakDays, newStreakDays, groupIds.size());

    for (String groupId : groupIds) {
        StreakBrokenEvent event = StreakBrokenEvent.builder()
                .userId(userId)
                .groupId(groupId)
                .timestamp(timestamp)
                .build();
        eventPublisher.publishStreakBroken(event);
    }
}
```

Puntos a remarcar sobre este método, porque son los que materializan la
decisión de diseño de §1.1:

- `Instant.now()` se llama **una sola vez**, antes del `for`, no dentro
  del loop — si se llamara dentro, cada iteración tendría su propio
  instante (con diferencias de milisegundos), rompiendo la garantía de
  "mismo timestamp para todos los eventos del fan-out".
- El `String timestamp` ya formateado se reutiliza igual en las N
  invocaciones a `eventPublisher.publishStreakBroken(...)` — no se
  reconstruye ni se recalcula por grupo.
- `streakCache.put(...)` ocurre **antes** de evaluar si hay que publicar
  y **antes** de saber si `EventPublisher` va a lograr entregar cada
  mensaje del fan-out — coherente con `specs/003-estado-previo/spec.md`
  §9 ("se actualiza igual").
- Si el fan-out publica a varios grupos, cada llamada a
  `publishStreakBroken` es independiente: si la publicación para el
  grupo A falla y se agotan sus reintentos, el loop sigue con el grupo B
  igual (`EventPublisher` nunca propaga, `specs/002-event-publisher/spec.md`
  §4) — no es atómico entre grupos, ni tiene por qué serlo.

### 4.8 Qué loguea

| Caso | Nivel | Campos |
|---|---|---|
| `ADDED`, `streakDays` presente | `DEBUG` | `userId`, `streakDays` |
| `ADDED`/`MODIFIED`, `streakDays` ausente/nulo | `DEBUG` | `userId` |
| `REMOVED` | `DEBUG` | `userId` |
| `MODIFIED` sin baja de racha (igual o subió) | `DEBUG` | `userId`, `cachedStreakDays`, `newStreakDays` |
| `MODIFIED` con baja de racha pero `groupIds` vacío | `INFO` | `userId`, `newStreakDays` |
| `MODIFIED` con baja de racha y `groupIds` no vacío (antes de delegar el fan-out) | `INFO` | `userId`, `cachedStreakDays`, `newStreakDays`, `groupCount` |
| Excepción procesando el documento de un usuario | `WARN` | `userId` si se pudo extraer, `exceptionType`, `exceptionMessage` |

---

## 5. Común a los tres listeners

### 5.1 Registro al arrancar

Una sola clase adicional, `FirestoreListenerRegistrar` (`@Component`),
coordina el registro de los tres — ningún listener se autorregistra en su
propio constructor (evita acoplar la construcción del bean, que Spring
puede instanciar en cualquier momento, con el efecto secundario de abrir
una suscripción real a Firestore).

```java
@Component
@RequiredArgsConstructor
class FirestoreListenerRegistrar {

    private final Firestore firestore;
    private final RankingChangedListener rankingChangedListener;
    private final ChallengeEndedListener challengeEndedListener;
    private final StreakBrokenListener streakBrokenListener;

    private List<ListenerRegistration> registrations = List.of();

    @EventListener(ApplicationReadyEvent.class)
    void onApplicationReady() {
        registrations = List.of(
                rankingChangedListener.register(firestore),
                challengeEndedListener.register(firestore),
                streakBrokenListener.register(firestore)
        );
        log.info("Listeners de Firestore registrados: count={}", registrations.size());
    }

    @PreDestroy
    void onShutdown() {
        for (ListenerRegistration registration : registrations) {
            try {
                registration.remove();
            } catch (RuntimeException ex) {
                log.warn("Error dando de baja un listener: exceptionType={}, exceptionMessage={}",
                        ex.getClass().getName(), ex.getMessage());
            }
        }
        log.info("Listeners de Firestore dados de baja: count={}", registrations.size());
    }
}
```

**Cuándo**: se engancha a `ApplicationReadyEvent`, no a `ApplicationRunner`
ni al constructor de la clase. Motivo: `ApplicationReadyEvent` se dispara
recién cuando **todo** el contexto de Spring ya terminó de inicializarse
— `RabbitTemplate`, `EventPublisher`, las tres caches y los tres listeners
ya son beans completamente construidos y cableados. Empezar a recibir
snapshots de Firestore (que pueden disparar publicaciones a RabbitMQ) un
instante antes de que esa cadena de dependencias esté 100% lista sería
innecesariamente arriesgado, y `ApplicationReadyEvent` es el punto más
tardío y explícito del ciclo de arranque de Spring Boot para "recién
ahora, hacé cosas con efecto secundario".

**Cómo**: cada listener expone `register(Firestore db)` (que internamente
llama a `addSnapshotListener` sobre la colección/collection group que le
corresponde y devuelve el `ListenerRegistration`) — la clase orquestadora
llama a los tres `register(...)`, una vez cada uno, sin ningún orden
significativo entre ellos (son independientes, no hay dependencia de
orden de registro entre `ranking_changed`, `challenge_ended` y
`streak_broken`). Se registran exactamente una vez por arranque del
proceso — no hay lógica de re-registro automático (ver §5.3).

### 5.2 Cómo se dan de baja al cerrar

`@PreDestroy` sobre `FirestoreListenerRegistrar` llama `.remove()` sobre
las tres `ListenerRegistration` guardadas, para cerrar los streams gRPC de
forma ordenada en vez de dejarlos colgando cuando el proceso recibe la
señal de apagado (relevante para un `SIGTERM` de Railway con ventana de
gracia acotada). Cada `remove()` va en su propio `try/catch`: si dar de
baja el listener de `ranking_changed` fallara por algún motivo, eso no
debe impedir que se intente dar de baja también `challenge_ended` y
`streak_broken` — mismo principio de aislamiento de fallos que ya aplica
en `specs/002-event-publisher/spec.md` §4 (una falla puntual no frena al
resto), aplicado acá a nivel de apagado en vez de a nivel de publicación.
El log de la excepción sigue la misma regla de nunca pasar el `Throwable`
al logger (`specs/002-event-publisher/spec.md` §6).

### 5.3 Qué pasa si Firestore corta la conexión del listener

El callback que cada listener registra tiene la firma
`(QuerySnapshot snapshot, FirestoreException error) -> ...`. Errores
**transitorios** de red (blips de conectividad, reconexión del stream
gRPC) los maneja el Admin SDK **internamente** con su propia lógica de
reintento/backoff — nunca llegan a este callback como `error` no nulo; el
listener ni se entera de que hubo un hipo de conexión (spec del módulo
§2.5).

Cuando el callback **sí** recibe un `error` no nulo, es porque el SDK ya
agotó su propia capacidad de recuperación — un error terminal (p. ej.
credenciales inválidas, permisos revocados, el proyecto de Firebase
dejó de existir). En ese caso:

- Se loguea en **`ERROR`** — con `exceptionType`/`exceptionMessage` del
  `FirestoreException` recibido, nunca el `Throwable` completo (misma
  regla de `specs/002-event-publisher/spec.md` §6), identificando cuál de
  los tres listeners fue ("ranking_changed" / "challenge_ended" /
  "streak_broken", no solo "un listener falló" — el mensaje de log
  incluye explícitamente cuál).
- **No hay reintento ni re-registro automático desde la aplicación.** El
  Admin SDK no vuelve a llamar `addSnapshotListener` por su cuenta tras
  un error terminal — la suscripción queda muerta hasta que algo externo
  reinicie el proceso (deploy, o el propio Railway reiniciando un
  contenedor no saludable).
- **El proceso no se mata a propósito** por la caída de un solo listener.
  Los tres listeners son independientes (cache propia, cola propia, sin
  estado compartido, §1) — matar el proceso entero porque, por ejemplo,
  `challenge_ended` perdió su suscripción, apagaría de rebote a
  `ranking_changed` y `streak_broken`, que pueden seguir funcionando
  perfectamente bien. Es el mismo principio de aislamiento de fallos de
  §5.2 y de `specs/002-event-publisher/spec.md` §4, aplicado ahora a
  nivel de listener: la falla de una suscripción no debe frenar a las
  otras dos. La consecuencia aceptada es que, desde ese error hasta el
  próximo restart del proceso, ese listener puntual deja de detectar
  cambios — un gap silencioso, del mismo tipo (y con la misma
  justificación de "TP sin SLA de disponibilidad") que el ya aceptado en
  `specs/003-estado-previo/spec.md` §10.

### 5.4 Manejo de excepciones al procesar un documento

Ya especificado por listener (§2.4, y el mismo patrón en
`ChallengeEndedListener`/`StreakBrokenListener`): el `try/catch` es **por
documento individual**, dentro del loop que itera los `DocumentChange` de
un callback — nunca alrededor de todo el callback. Se atrapa
`RuntimeException`, se loguea en `WARN` sin `Throwable` como argumento
(mismo formato que §5.2/§5.3), y el procesamiento del resto de los
documentos de ese mismo callback (mismo grupo u otros grupos) continúa sin
interrupción (spec del módulo §2.6).

### 5.5 Regla de oro

> **Ningún listener publica si no hubo un cambio real respecto al estado
> previo conocido.**

Esto no es una validación adicional que alguien pueda olvidarse de
llamar — está garantizado **estructuralmente** por la forma del código de
cada listener, no por un `if` aislado que dependa de que un desarrollador
se acuerde de ponerlo:

- `ADDED` y `REMOVED` **nunca entran a la rama que evalúa una condición de
  disparo** — solo siembran o limpian el cache (§2.5, §3.5, §4.6). No hay
  ningún camino de código, en ninguno de los tres listeners, por el que un
  `ADDED` o un `REMOVED` termine llamando a `EventPublisher`.
- Dentro de `MODIFIED`, la única rama que llama a `EventPublisher` es la
  que sigue a una comparación explícita contra el valor devuelto por la
  cache (`newRank != cachedRank`, `cachedStatus=="active" && newStatus=="closed"`,
  `newStreakDays < cachedStreakDays`) — no existe una llamada a
  `publishX(...)` en ningún otro punto del código de los tres listeners.
- La ráfaga inicial de arranque (spec del módulo §2.2) no necesita ningún
  caso especial para cumplir esta regla: llega enteramente como `ADDED`,
  que ya está cubierto por el primer punto.

---

## 6. Qué NO hacen los tres listeners

- **No escriben en Firestore.** Cero llamadas a `set`/`update`/`delete`/
  `create` — solo `addSnapshotListener` (lectura reactiva) y, dentro del
  callback, únicamente getters sobre el `DocumentSnapshot`
  (`specs/001-modulo-eventos/spec.md` §6, defensa en profundidad con rol
  IAM de solo lectura).
- **No consumen de RabbitMQ.** Ningún `@RabbitListener` en este módulo —
  eso es exclusivo del Módulo de Notificaciones, un servicio distinto
  (`CONSTITUTION.md` §2/§7).
- **No publican directamente en RabbitMQ.** Ninguno de los tres toca
  `RabbitTemplate` ni conoce su existencia — toda publicación pasa por
  `EventPublisher.publishX(event)`, la única clase que lo hace
  (`specs/002-event-publisher/spec.md` §1).
- **No validan valores de negocio** más allá de las comparaciones puntuales
  ya definidas acá (`rank`/`status`/`streakDays` distinto/transición
  exacta/estrictamente menor) — no verifican, por ejemplo, que un `rank`
  sea positivo o que un `groupId` tenga un formato válido.
- **No mantienen estado propio mutable** más allá de delegarlo en la cache
  inyectada (`specs/003-estado-previo/spec.md`) y, en el caso del
  registrador, la lista de `ListenerRegistration` guardada solo para poder
  darlas de baja (§5.2) — ningún listener guarda, por ejemplo, un
  contador de eventos publicados o un historial propio.
- **No reintentan lecturas de Firestore ni reconexiones** por su cuenta —
  eso es responsabilidad interna del Admin SDK (§5.3); el listener
  reacciona a lo que el SDK le entrega, no implementa su propia lógica de
  reconexión.

---

## 7. Fuera de alcance de esta spec

- Métricas de listeners (eventos detectados por minuto, tamaño de
  callbacks, latencia de detección) — no hay requisito de observabilidad
  más allá de logging estructurado (`CONSTITUTION.md` §6).
- Formato final exacto de los mensajes de log (texto plano vs. JSON
  estructurado) — se deja a convención de implementación dentro de los
  campos ya fijados por caso en §2.7, §3.7, §4.8.
- Tests unitarios y de wiring de estas clases — ya anticipados en
  `specs/001-modulo-eventos/plan.md` FASE 5 (unit puro sobre los métodos
  package-private de diff/decisión, más un test de wiring del
  `FirestoreListenerRegistrar`); el detalle de casos de test es tarea de
  `tasks.md`, no de esta spec.
- Qué hace exactamente el Módulo de Notificaciones con estos eventos una
  vez publicados — fuera del límite de este servicio
  (`specs/001-modulo-eventos/spec.md` §7).

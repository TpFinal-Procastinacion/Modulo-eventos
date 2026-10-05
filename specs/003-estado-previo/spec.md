# Spec — Capa de estado previo (`GroupRankingCache`, `ChallengeStatusCache`,
`StreakCache`)

Referencias obligatorias: [`CONSTITUTION.md`](../../CONSTITUTION.md) y
[`specs/001-modulo-eventos/spec.md`](../001-modulo-eventos/spec.md) §2.1
(cache en memoria, por qué y con qué alcance), §2.2 (regla `MODIFIED`-only),
§2.3 (agrupación por callback) y §2.5 (qué pasa con el cache si RabbitMQ
falla). Esta spec no redefine ninguna de esas decisiones — instancia el
diseño concreto de las tres clases del paquete `com.mtn.eventos.cache`.

Estado: propuesta, sin código todavía.

---

## 1. Rol de esta capa

Los `DocumentChange` que entrega un `SnapshotListener` del Admin SDK traen
el documento **nuevo** completo, nunca el valor que tenía el campo relevante
un instante antes. Para saber si `rank`, `status` o `streakDays`
*cambiaron* — no solo que el documento se tocó — hace falta comparar contra
un valor anterior conocido. Esa es la única razón de ser de esta capa:
recordar, por listener, "cómo estaba antes" el campo que cada uno vigila.

Tres clases, una por listener, sin relación entre sí (no comparten cache,
no se referencian entre ellas):

| Clase | Listener que la usa | Campo que recuerda |
|---|---|---|
| `GroupRankingCache` | `ranking_changed` | `rank` de cada miembro de cada grupo |
| `ChallengeStatusCache` | `challenge_ended` | `status` de cada challenge |
| `StreakCache` | `streak_broken` | `streakDays` de cada usuario |

Las tres son POJOs puros — sin dependencia de Firestore, sin dependencia de
Spring más allá de `@Component` para que el listener las reciba inyectadas.
Reciben y devuelven tipos primitivos/`String`, nunca `DocumentSnapshot` ni
`DocumentChange`. Esto es deliberado: permite testear la lógica de diff con
`Map`/`String`/`Integer` de ejemplo, sin mockear tipos del SDK — ya
anticipado en `specs/001-modulo-eventos/plan.md` FASE 5.

---

## 2. `GroupRankingCache`

### 2.1 Estructura de datos exacta

```java
private final ConcurrentHashMap<String, ConcurrentHashMap<String, Integer>> groups
        = new ConcurrentHashMap<>();
```

Clave externa: `groupId`. Valor externo: un mapa `userId → rank` (clave
interna `userId`, valor interno `rank`, `int` en Firestore, cacheado como
`Integer`). Estructura de dos niveles porque el payload de
`ranking_changed` es el ranking **completo de un grupo**, no un valor
suelto por usuario (spec del módulo §2.1/§3.3) — hace falta poder
recuperar de una sola vez "todos los `userId → rank` de este grupo", no
solo el rank de un usuario puntual.

### 2.2 Métodos que expone

```java
Map<String, Integer> snapshot(String groupId);
void put(String groupId, String userId, int rank);
void remove(String groupId, String userId);
```

- **`snapshot(groupId)`**: devuelve una copia defensiva inmutable del mapa
  `userId → rank` de ese grupo. Si `groupId` no existe todavía en el
  cache, devuelve un **`Map` vacío** (`Collections.emptyMap()`), nunca
  `null` — el caller (listener) lo usa directamente como el array
  `previousRanking`/`newRanking` del payload (spec del módulo §3.3), que
  es siempre una lista (potencialmente vacía), nunca un campo ausente.
- **`put(groupId, userId, rank)`**: siembra o sobreescribe la entrada. No
  distingue "es la primera vez" de "ya existía" — sobreescribir un valor
  igual al que ya había es un no-op semántico válido, no un caso especial.
- **`remove(groupId, userId)`**: elimina la entrada del miembro. Si tras
  eliminarla el mapa interno de ese grupo queda vacío, se elimina también
  la entrada del grupo en el mapa externo (evita que `groups` acumule
  mapas internos vacíos indefinidamente para grupos cuyos miembros se
  fueron todos — el caso, poco común pero real en el modelo de datos, de
  un grupo que se queda sin integrantes).

No expone un getter de un solo `rank` (p. ej. `getRank(groupId, userId)`).
Deliberado: el listener necesita el mapa `before` completo de un grupo una
sola vez por callback para armar `previousRanking` (spec del módulo §2.3:
los cambios se agrupan por `groupId` dentro del mismo callback), y ese
mismo `Map` ya sirve para consultar el `rank` anterior de cada miembro
cambiado dentro de ese grupo (`before.get(userId)`) sin una segunda
llamada al cache. Agregar un getter de un solo valor sería una superficie
de API redundante que además invitaría a llamarlo una vez por documento
en vez de una vez por grupo.

### 2.3 Cómo se llena la primera vez

No hay lógica especial en la clase para "la primera vez". El listener
llama a `put(groupId, userId, rank)` por cada `DocumentChange` de tipo
`ADDED` que recibe — y el primer callback tras `addSnapshotListener(...)`
entrega **todo** el contenido existente de la colección como una ráfaga de
`ADDED` (comportamiento documentado del Admin SDK, spec del módulo §2.2).
Como `ADDED` nunca dispara la evaluación de "hubo cambio" (eso lo decide
el listener, no el cache — ver §6), esa ráfaga solo puebla `groups` sin que
el cache sepa ni le importe que se trata del arranque.

### 2.4 Cómo se actualiza después

En cada `DocumentChange` de tipo `MODIFIED` que el listener decide
publicar (o no — ver §2.5), llama de nuevo a `put(groupId, userId,
newRank)` **siempre**, publique o no publique el evento resultante (ver
§9). `REMOVED` llama a `remove(groupId, userId)`.

### 2.5 Comparación que decide si hubo un cambio que amerita publicar

`newRank != cachedRank`, con `cachedRank = before.get(userId)` y ambos no
nulos (spec del módulo §3.1). **Esta comparación no vive en
`GroupRankingCache`** — la clase solo guarda y devuelve valores; quien
decide qué comparación importa y qué hacer con el resultado es el
listener (`RankingChangedListener`, `specs/001-modulo-eventos/spec.md`
§3.1). Se documenta acá únicamente para trazabilidad de qué consume esta
cache, no como responsabilidad de la clase — ver §11 "qué NO hace".

---

## 3. `ChallengeStatusCache`

### 3.1 Estructura de datos exacta

```java
private final ConcurrentHashMap<String, String> statuses = new ConcurrentHashMap<>();
```

Clave: `challengeKey`, un `String` con forma `"{groupId}/{challengeId}"`
(coincide con la tabla de `specs/001-modulo-eventos/spec.md` §2.1:
`challengeDocPath`). Valor: `status` tal cual viene de Firestore
(`"active"`, `"closed"`, u otros valores del dominio — la cache no valida
el vocabulario, ver §11).

Un mapa de un solo nivel alcanza acá porque, a diferencia de ranking, el
payload de `challenge_ended` es puntual por `challengeId` (spec del
módulo §4.1: "no hay agregación entre challenges distintos") — no hace
falta recuperar "todos los challenges de un grupo" de una sola vez.

### 3.2 Métodos que expone

```java
static String keyOf(String groupId, String challengeId);
String get(String challengeKey);
void put(String challengeKey, String status);
void remove(String challengeKey);
```

- **`keyOf(groupId, challengeId)`**: método estático que arma
  `groupId + "/" + challengeId"`. Se centraliza acá (en vez de que cada
  listener concatene el string a mano) para que el formato de la clave
  tenga un solo lugar de verdad — si en algún momento cambia (por
  ejemplo, a un separador distinto porque `groupId` empieza a admitir
  `"/"`), se cambia en un solo método.
- **`get(challengeKey)`**: devuelve el `status` cacheado, o **`null`** si
  la clave no existe todavía. No se envuelve en `Optional` — es un campo
  interno de una clase interna del servicio, no una API pública expuesta
  a otro equipo; `null` como "no lo vi todavía" es sencillo y ya es la
  semántica nativa de `Map.get`.
- **`put`** / **`remove`**: igual que en §2.2, sin distinguir primera vez
  de actualización.

### 3.3 Cómo se llena la primera vez / cómo se actualiza después

Igual mecanismo que §2.3/§2.4: `ADDED` (incluida la ráfaga inicial del
arranque) llama `put`, `MODIFIED` llama `put` con el `status` nuevo
siempre, `REMOVED` llama `remove`. Ninguna lógica de "primera vez" dentro
de la clase.

### 3.4 Comparación que decide si hubo un cambio que amerita publicar

```
cachedStatus == "active"  &&  newStatus == "closed"
```

Transición exacta, no "cambió el status a cualquier otra cosa" (spec del
módulo §4.1) — por ejemplo `closed → active` (reapertura) **no** dispara.
Igual que en §2.5: la comparación la evalúa el listener
(`ChallengeEndedListener`) usando el valor que le devuelve `get(...)`; la
cache no la implementa ni la conoce.

---

## 4. `StreakCache`

### 4.1 Estructura de datos exacta

```java
private final ConcurrentHashMap<String, Integer> streaks = new ConcurrentHashMap<>();
```

Clave: `userId` (`doc.getId()` de `/users/{userId}`). Valor:
`streakDays` cacheado como `Integer`. Un solo nivel — a diferencia de
`GroupRankingCache`, acá no hace falta agrupar nada: `streak_broken` no
tiene un payload "de lista", el fan-out por `groupId` (spec del módulo
§5.2) se resuelve leyendo `groupIds[]` del documento **actual** en el
momento del cambio, no de un valor cacheado — esta cache nunca guarda
`groupIds`, solo `streakDays`.

### 4.2 Métodos que expone

```java
Integer get(String userId);
void put(String userId, int streakDays);
void remove(String userId);
```

- **`get(userId)`**: devuelve el `streakDays` cacheado, o **`null`** si
  el usuario no está cacheado todavía (mismo criterio que §3.2 —
  `Integer` boxeado permite representar "ausente" sin `Optional`).
- **`put`** / **`remove`**: igual patrón que las otras dos clases.

### 4.3 Cómo se llena la primera vez / cómo se actualiza después

Idéntico mecanismo a §2.3/§2.4/§3.3: `ADDED` (incluida la ráfaga inicial)
siembra vía `put`, `MODIFIED` actualiza vía `put` siempre, `REMOVED`
(borrado de cuenta) elimina vía `remove`.

### 4.4 Comparación que decide si hubo un cambio que amerita publicar

`newStreakDays < cachedStreakDays`, estrictamente menor, ambos no nulos
(spec del módulo §5.1). Igual que en §2.5/§3.4: la evalúa el listener
(`StreakBrokenListener`) con el valor que le devuelve `get(userId)`, no la
cache.

---

## 5. Tabla resumen

| | `GroupRankingCache` | `ChallengeStatusCache` | `StreakCache` |
|---|---|---|---|
| Clave | `groupId` → `userId` (2 niveles) | `groupId/challengeId` | `userId` |
| Valor | `Integer` (rank) | `String` (status) | `Integer` (streakDays) |
| Getter | `snapshot(groupId)` → `Map` (vacío si no existe) | `get(key)` → `String` (`null` si no existe) | `get(userId)` → `Integer` (`null` si no existe) |
| `ADDED` | `put` | `put` | `put` |
| `MODIFIED` que dispara | `newRank != cachedRank` (no nulos) | `cachedStatus=="active" && newStatus=="closed"` | `newStreakDays < cachedStreakDays` (no nulos) |
| `MODIFIED` que no dispara | `put` igual, sin publicar | `put` igual, sin publicar | `put` igual, sin publicar |
| `REMOVED` | `remove` | `remove` | `remove` |

La fila `MODIFIED que no dispara` es la misma acción que `MODIFIED que
dispara` desde el punto de vista de la cache: en los dos casos se llama a
`put` con el valor nuevo. La única diferencia entre "dispara" y "no
dispara" está en el listener, no en la cache — ver §6 y §11.

---

## 6. Problema del arranque: mecanismo exacto

El primer callback que cada listener recibe tras
`addSnapshotListener(...)` entrega **todo** el contenido existente de la
colección/collection group vigilado, y el Admin SDK lo entrega como una
ráfaga de `DocumentChange` de tipo **`ADDED`** — nunca `MODIFIED`, porque
desde la perspectiva del stream no hay un estado previo del cual algo se
haya "modificado" (comportamiento documentado del SDK, ya fijado en
`specs/001-modulo-eventos/spec.md` §2.2).

**El mecanismo que evita que esa ráfaga publique eventos no vive en estas
tres clases.** Vive en la regla que aplica el listener sobre el
`DocumentChange.Type` de cada cambio, **antes** de tocar la cache:

```
switch (change.getType()) {
    case ADDED    -> cache.put(...);                    // solo siembra
    case REMOVED  -> cache.remove(...);                  // solo limpia
    case MODIFIED -> {
        var before = cache.<lo que corresponda>(...);   // lee ANTES de...
        cache.put(...);                                  // ...actualizar
        if (<condición de disparo con `before`>) publicar(...);
    }
}
```

Es decir: **`ADDED` y `REMOVED` nunca llegan a la rama que evalúa la
condición de disparo**, sin importar cuántos `ADDED` lleguen de una vez ni
si es el primer callback o el número mil. No hace falta que la cache (ni
el listener) sepan "esto es el arranque" — la propia semántica de
`DocumentChange.Type` ya distingue "esto es contenido preexistente que
recién veo" (`ADDED`) de "esto es un cambio real sobre algo que ya tenía
un valor conocido" (`MODIFIED`).

### 6.1 Cómo se distingue "primer snapshot" de los siguientes

**No se distingue explícitamente, y esa es la decisión.** No hay un flag
`isFirstSnapshot` ni un contador de callbacks en ninguna de las tres
clases ni en los listeners. La razón: agregar ese flag sería estado
redundante — todo lo que "primer snapshot" necesitaría comunicar (no
publiques nada de esto) ya lo comunica, sin ambigüedad, el hecho de que
todo llega como `ADDED`. Un snapshot número 1000 que, por la razón que
sea, también entregara una ráfaga completa de `ADDED` (por ejemplo, un
resync tras una reconexión con *resume token* inválido — caso raro,
reconocido en `specs/001-modulo-eventos/spec.md` §2.2) se comporta
**exactamente igual** que el arranque real: repuebla la cache sin
publicar nada, y el sistema queda recalibrado. Tratar el arranque como un
caso especial aparte introduciría una segunda fuente de verdad (el flag)
que podría desincronizarse de la primera (el `Type` real que manda el
SDK) — se prefiere una sola regla sin excepciones a dos reglas que
tendrían que coincidir siempre.

### 6.2 Qué garantiza esto en términos de la cache

Al terminar de procesar la ráfaga `ADDED` inicial, las tres caches quedan
con el estado real y completo de Firestore en el momento del arranque, sin
haber publicado ni un evento — verificable, a nivel de test, con algo del
estilo "N documentos como `ADDED`, `cache.snapshot/get(...)` devuelve los
N valores esperados, y `Mockito.verifyNoInteractions(eventPublisher)`" (ya
anticipado en `specs/001-modulo-eventos/tasks.md`, tareas de arranque de
cada listener).

---

## 7. Thread-safety

**Estructura elegida: `java.util.concurrent.ConcurrentHashMap`** para los
tres mapas (y, en `GroupRankingCache`, también para los mapas internos por
grupo — dos niveles, los dos `ConcurrentHashMap`).

### 7.1 Por qué hace falta, aunque en teoría "un listener = un hilo"

Cada uno de los tres `SnapshotListener` corre sus callbacks en un hilo
propio del *executor* interno del Admin SDK (gRPC), y el SDK garantiza que
las invocaciones de callback de **un mismo listener** no se solapan entre
sí (no hay dos callbacks del mismo listener corriendo en paralelo). Eso
resuelve el problema de **exclusión mutua** (nadie escribe al mismo tiempo
que otro), pero **no** resuelve, por sí solo, el problema de
**visibilidad**: el SDK no documenta que reutilice el mismo objeto
`Thread` en cada invocación sucesiva del mismo listener — solo que están
serializadas en el tiempo. Sin una estructura con garantías de memoria
explícitas, no hay nada que obligue a que un cambio hecho por el hilo A en
el callback N sea visible para el hilo B que ejecuta el callback N+1 del
mismo listener, si A y B resultan ser hilos físicos distintos del *pool*
del SDK — un `HashMap` liso no da esa garantía de *happens-before* entre
hilos distintos aunque nunca escriban "al mismo tiempo" en el sentido de
overlap temporal.

`ConcurrentHashMap` cierra esa brecha: sus operaciones (`put`, `get`,
`remove`, `computeIfAbsent`, `computeIfPresent`) tienen garantías de
*happens-before* documentadas en el paquete `java.util.concurrent`
independientemente de qué hilo físico las ejecute, a un costo
prácticamente nulo frente a `HashMap` para esta carga (lecturas/escrituras
esporádicas, no un hot loop).

Como beneficio adicional, aunque no es el motivo principal: si en el
futuro se agrega un healthcheck o un endpoint de diagnóstico que lea el
tamaño o contenido de estas caches desde otro hilo (el de un servidor HTTP
de Actuator, por ejemplo), `ConcurrentHashMap` lo soporta de forma segura
sin cambios.

### 7.2 Operaciones compuestas: por qué `computeIfAbsent`/`computeIfPresent` y no *check-then-act*

En `GroupRankingCache.put(groupId, userId, rank)`, crear el mapa interno
"si no existe todavía" con un patrón manual —

```java
if (!groups.containsKey(groupId)) {
    groups.put(groupId, new ConcurrentHashMap<>());
}
groups.get(groupId).put(userId, rank);
```

— es una carrera clásica de *check-then-act*: dos invocaciones para el
mismo `groupId` que llegaran a evaluar `containsKey` como `false` antes de
que cualquiera de las dos llame a `put` terminarían creando **dos**
instancias de mapa interno distintas, y una de las dos "gana" silenciosamente,
perdiendo lo que la otra haya escrito. Por eso `put` se implementa con la
forma atómica:

```java
groups.computeIfAbsent(groupId, k -> new ConcurrentHashMap<>())
      .put(userId, rank);
```

Y `remove`, para la poda de mapas internos vacíos (§2.2), con
`computeIfPresent`, cuya función de remapeo puede devolver `null` para que
la propia operación elimine la entrada externa atómicamente:

```java
groups.computeIfPresent(groupId, (k, inner) -> {
    inner.remove(userId);
    return inner.isEmpty() ? null : inner;
});
```

Esto es relevante incluso bajo el supuesto de "nunca hay overlap real"
(§7.1): son operaciones baratas, correctas también bajo concurrencia real
si ese supuesto alguna vez dejara de sostenerse, y no dependen de que se
mantenga el orden de ejecución esperado.

---

## 8. Copias defensivas

El único método que devuelve una colección es `GroupRankingCache.snapshot(groupId)`
(los `get` de las otras dos clases devuelven un `String`/`Integer`
escalar, inmutables por naturaleza en Java — no aplica la pregunta).

**Decisión: `snapshot` devuelve una copia inmutable, no la referencia
interna.**

```java
Map<String, Integer> snapshot(String groupId) {
    var inner = groups.get(groupId);
    return inner == null ? Collections.emptyMap() : Map.copyOf(inner);
}
```

### 8.1 Por qué — no es solo estilo defensivo, es necesario para la corrección del diff

Si `snapshot` devolviera la referencia interna (`inner` tal cual), el
`RankingChangedListener` haría, dentro del mismo callback (spec del
módulo §3.1):

1. `var before = cache.snapshot(groupId);` — para armar `previousRanking`.
2. Aplicar los cambios del callback llamando a `cache.put(groupId, userId, newRank)`
   por cada miembro modificado — para dejar la cache al día (§9).
3. `var after = cache.snapshot(groupId);` — para armar `newRanking`.

Si el paso 1 devolviera la referencia interna en vez de una copia, el
paso 2 **mutaría el mismo objeto** que `before` referencia — porque
`before` no sería una foto del estado en el paso 1, sino el mapa interno
en vivo. Para cuando se arma el payload, `previousRanking` y
`newRanking` terminarían siendo, literalmente, el mismo contenido (el
estado post-cambio), perdiendo por completo la distinción "antes vs
después" que es el propósito entero del payload de `ranking_changed`. No
es un caso raro de concurrencia: pasa siempre, en un solo hilo, por el
simple hecho de reusar la misma instancia de `Map`.

Devolver una copia evita esto por construcción: el paso 1 congela el
estado del grupo en ese instante, independientemente de lo que el cache
haga después. Consecuencia aceptada: una asignación de memoria extra por
`groupId` por callback — para el tamaño de grupo esperado en este TP
(miembros de un grupo social, no miles), es un costo despreciable frente a
la corrección que garantiza.

`Map.copyOf(...)` además devuelve un mapa inmutable: si el listener
intentara (por error) escribir sobre `before`, falla en el acto con
`UnsupportedOperationException` en vez de corromper silenciosamente el
cache real — un beneficio secundario sobre una copia simplemente mutable
(`new HashMap<>(inner)`).

### 8.2 Consecuencia de la opción descartada (referencia interna)

Además del bug de corrección de §8.1: devolver la referencia interna
también acoplaría el ciclo de vida del payload del evento (que puede
serializarse a JSON de forma diferida, después de que el callback ya
siguió avanzando) al estado mutable de la cache — si la serialización a
JSON no ocurre de forma síncrona e inmediata, correría el riesgo de
reflejar un estado más nuevo que el que el evento dice representar. La
copia elimina ese acoplamiento temporal por completo: una vez devuelta,
`before` es un valor congelado, no una ventana al estado actual.

---

## 9. Qué pasa con el cache si falla la publicación en RabbitMQ

**Se actualiza igual.** El cache se escribe (`put`/`remove`) siempre que
Firestore reporta el cambio, sin condicionarlo a si `EventPublisher`
logró entregar el mensaje o agotó reintentos y lo descartó
(`specs/002-event-publisher/spec.md` §3–§5). Esta regla ya está fijada a
nivel de módulo (`specs/001-modulo-eventos/spec.md` §2.5); acá se
formaliza para las tres clases concretas y se explicita la consecuencia
de la alternativa.

### 9.1 Por qué — con un ejemplo concreto

El cache representa **el estado real y último conocido de Firestore**, no
"lo que efectivamente llegó a RabbitMQ". Si se dejara el cache sin
actualizar cuando falla la publicación:

Supongamos `rank` de un usuario pasa de `3` a `5` (evento A, publicación
falla — RabbitMQ caído) y, más tarde, de `5` a `7` (evento B, RabbitMQ ya
recuperado). Si el cache **no** se actualizó tras el evento A, sigue
guardando `cachedRank = 3`. Al procesar el evento B, la comparación usa
ese `3` como "anterior" — el payload de `previousRanking` para el evento B
mostraría `rank = 3`, un valor que **nunca fue el estado inmediatamente
anterior real**: el estado real inmediatamente antes del cambio B era `5`,
no `3`. El evento B, aunque se publique con éxito, llevaría un
`previousRanking` engañoso — no refleja ninguna transición real ocurrida
de punta a punta, sino una mezcla de dos transiciones distintas
presentada como si fuera una sola.

Actualizando el cache siempre (opción elegida), el evento B compara
correctamente contra `cachedRank = 5` (el valor real dejado por el evento
A, se haya podido publicar o no) y reporta `previousRanking = 5,
newRanking = 7` — una transición real y precisa, aunque el evento A
específico se haya perdido en la ventana de outage.

### 9.2 Consecuencia de cada opción

- **Actualizar siempre (elegida)**: la pérdida por caída de RabbitMQ queda
  acotada exactamente a "el evento A no se notificó" — un gap puntual y
  aceptado (`specs/001-modulo-eventos/spec.md` §2.5). Todo evento
  posterior sigue siendo preciso porque compara contra el estado real.
- **Dejar el cache como estaba (descartada)**: el gap deja de estar
  acotado a un solo evento — cualquier evento futuro que compare contra
  ese valor stale hereda el error, hasta que por casualidad un valor
  nuevo vuelva a coincidir con el viejo cacheado (lo cual, para `rank` o
  `streakDays`, puede no pasar nunca) o hasta un reinicio del proceso
  (§10) que resetee el cache por completo. Es una forma de drift
  silencioso y sin cota temporal — estrictamente peor que la opción
  elegida, sin ninguna ventaja a cambio (no evita la pérdida del evento
  A, solo la propaga hacia adelante).

---

## 10. Volatilidad

Las tres caches viven enteramente en memoria del proceso (`ConcurrentHashMap`
sin *backing store*) y se pierden por completo ante cualquier reinicio —
deploy, crash, restart manual.

### 10.1 Qué implica

Al reiniciar, las tres arrancan vacías. El primer callback de cada
listener tras la resuscripción vuelve a entregar todo el contenido
existente como `ADDED` (§6) — el cache se repuebla desde cero, sin
publicar nada, indistinguible de un arranque en frío real. Cualquier
transición que haya **empezado y terminado** enteramente durante la
ventana en que el proceso estuvo caído es invisible: Firestore ya tiene el
valor final cuando el listener se resuscribe, y ese valor final llega como
`ADDED` (siembra silenciosa), nunca como un `MODIFIED` que hubiera
permitido compararlo contra el valor previo al reinicio — porque ese valor
previo ya no está en memoria.

### 10.2 Por qué es aceptable para este TP

- No hay requisito de continuidad ni de SLA de disponibilidad en la
  consigna ni en `CONSTITUTION.md` — es un trabajo práctico académico, no
  un sistema en producción con usuarios reales dependiendo de notificaciones
  puntuales.
- **Firestore sigue siendo la fuente de verdad** (`CONSTITUTION.md` §1):
  no se pierde ningún dato real, solo la oportunidad de **notificar** una
  transición puntual que ya terminó. El estado final correcto siempre
  está en Firestore y el cache converge a él apenas el listener vuelve a
  levantar.
- Persistir estas caches fuera de memoria (a disco, a una base externa,
  o — la opción más tentadora y la más prohibida — de vuelta a Firestore)
  está fuera del stack cerrado de la constitución (§3/§9: sin base de
  datos adicional) y violaría directamente la regla de solo-lectura sobre
  Firestore (§1/§6) si se eligiera esa última opción.
- Reinicios se esperan poco frecuentes (deploys deliberados en Railway,
  no un ciclo de crasheos constante) — la ventana de "ciego" es angosta en
  la práctica, no un estado permanente del sistema.
- Esta misma consecuencia ya está aceptada, con el mismo razonamiento, a
  nivel de módulo en `specs/001-modulo-eventos/spec.md` §2.1: "un
  reinicio del proceso no genera falsos positivos ni falsos negativos […]
  el reinicio se comporta exactamente igual que el arranque inicial". Esta
  spec no la reabre, solo la hace explícita para las tres clases concretas
  que la implementan.

---

## 11. Qué NO hace esta capa

- **No publica eventos.** Ninguna de las tres clases conoce
  `EventPublisher`, `RabbitTemplate` ni ningún DTO de evento. Solo
  almacenan y devuelven valores primitivos/`String`.
- **No lee Firestore por su cuenta.** Sin dependencia de
  `Firestore`/`DocumentReference`/`DocumentSnapshot`/`DocumentChange` en
  la firma de ningún método — reciben lo que el listener ya extrajo
  (`String groupId`, `String userId`, `int rank`, etc.), nunca un tipo del
  SDK.
- **No decide el contenido del evento.** No arman `RankingChangedEvent`
  ni ningún otro DTO, no conocen el contrato de mensajes de
  `CONSTITUTION.md` §4, no generan `timestamp` (eso es responsabilidad del
  listener, ya fijado en `specs/002-event-publisher/spec.md` §1.1).
- **No decide si hay que publicar.** La comparación que determina "hubo un
  cambio que amerita evento" (§2.5, §3.4, §4.4) está documentada acá para
  trazabilidad, pero la **evalúa e interpreta** siempre el listener — la
  cache solo expone el valor "antes" para que esa comparación sea posible.
- **No distingue "primer snapshot" de los siguientes** con ningún estado
  propio (flag, contador) — ver §6.1. Esa distinción la resuelve, sin
  ayuda de la cache, el `DocumentChange.Type` que ya provee el SDK.
- **No valida el vocabulario de negocio** de los valores que guarda (por
  ejemplo, no rechaza un `status` que no sea `"active"`/`"closed"`, no
  valida que `rank` sea positivo) — se limita a almacenar lo que el
  listener le pase.
- **No tiene expiración ni límite de tamaño.** Sin TTL, sin política de
  desalojo (más allá de la poda puntual de mapas internos vacíos en
  `GroupRankingCache`, §2.2, que es limpieza de estructura, no una política
  de caché con expiración). Su ciclo de vida es exactamente el del
  proceso — ver §10.

---

## 12. Fuera de alcance de esta spec

- Persistencia o replicación de estas caches entre instancias — no aplica,
  instancia única (`specs/001-modulo-eventos/spec.md` §2.1).
- Métricas de tamaño/hit-rate de las caches — no hay requisito de
  observabilidad más allá de logging con contexto
  (`CONSTITUTION.md` §6), y esa responsabilidad de logging es de los
  listeners y de `EventPublisher`
  (`specs/002-event-publisher/spec.md` §2.1/§6), no de estas clases.
- Cómo cada listener arma el DTO completo o resuelve el `groupId` de
  destino en el fan-out de `streak_broken` — eso vive en
  `specs/001-modulo-eventos/spec.md` §5.2, esta spec solo provee el valor
  `streakDays` "antes" que ese mecanismo consume.

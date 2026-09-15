# Backlog de tareas — Módulo de Eventos

Referencias obligatorias: [`CONSTITUTION.md`](../../CONSTITUTION.md),
[`spec.md`](./spec.md), [`plan.md`](./plan.md),
[`specs/002-event-publisher/spec.md`](../002-event-publisher/spec.md),
[`specs/003-estado-previo/spec.md`](../003-estado-previo/spec.md),
[`specs/004-listeners/spec.md`](../004-listeners/spec.md). Los criterios de
done de abajo instancian reglas ya fijadas en esos documentos — ante
cualquier ambigüedad de comportamiento, gana la spec correspondiente, no
este backlog.

Convención de paths: todo lo que empieza con `src/` es relativo a la raíz
del repo; los archivos que no van dentro de `src/` (pom, Docker, README) se
marcan explícitamente como "raíz del repo". El archivo de test de cada
componente va **dentro de la misma tarea** que su código de producción, no
como tarea separada.

---

## FASE 1 — Scaffolding

### TASK-E001 — pom.xml con dependencias y plugin de build

**Archivos**: `pom.xml` (raíz del repo)

**Criterio de done**: `mvn -q dependency:tree` lista `spring-boot-starter`,
`spring-boot-starter-amqp`, `com.google.firebase:firebase-admin`,
`org.projectlombok:lombok`, `spring-boot-starter-test` (scope test),
`org.mockito:mockito-core` (scope test) y
`com.fasterxml.jackson.core:jackson-databind`; el plugin
`spring-boot-maven-plugin` está declarado y `mvn -q clean package` genera
un jar ejecutable en `target/` (manifest con `Main-Class` apuntando al
launcher de Spring Boot).

**Dependencias**: ninguna.

### TASK-E002 — Clase principal headless

**Archivos**: `src/main/java/com/mtn/eventos/EventosApplication.java`

**Criterio de done**: un test de contexto (`@SpringBootTest`) que arranca
la aplicación confirma que `ConfigurableApplicationContext.getEnvironment()`
no expone ningún puerto de servlet activo — concretamente,
`WebApplicationType.NONE` fue el tipo usado para construir el
`SpringApplicationBuilder` (verificable inspeccionando el contexto o, en
un test de humo separado, confirmando que una conexión TCP a
`localhost:8080` es rechazada tras arrancar el jar).

**Dependencias**: TASK-E001.

### TASK-E003 — Estructura de paquetes

**Archivos**: directorios (o `package-info.java` si se prefiere marcarlos
en git) `src/main/java/com/mtn/eventos/{config,event,publisher,cache,listener}/`
y su espejo `src/test/java/com/mtn/eventos/{config,event,publisher,cache,listener}/`

**Criterio de done**: `find src -type d` lista los cinco paquetes bajo
`src/main/java/com/mtn/eventos/` y la misma jerarquía de cinco paquetes
bajo `src/test/java/com/mtn/eventos/`.

**Dependencias**: TASK-E001.

---

## FASE 2 — Configuración

### TASK-E004 — application.yml

**Archivos**: `src/main/resources/application.yml`

**Criterio de done**: con las seis variables de entorno de
`CONSTITUTION.md` §8 seteadas a valores dummy, `@SpringBootTest` carga el
`Environment` de Spring y `env.getProperty("spring.rabbitmq.host")`,
`env.getProperty("firebase.project-id")`, etc., devuelven exactamente los
valores dummy seteados (confirma el mapeo `${VAR}` → propiedad); `grep`
sobre el archivo no encuentra ningún valor literal de host/usuario/
password de Rabbit ni de credenciales de Firebase (todo es `${...}`).

**Dependencias**: TASK-E003.

### TASK-E005 — FirebaseConfig

**Archivos**: `src/main/java/com/mtn/eventos/config/FirebaseConfig.java`,
`src/test/java/com/mtn/eventos/config/FirebaseConfigTest.java`

**Criterio de done**: con `FIREBASE_PROJECT_ID`/`FIREBASE_SERVICE_ACCOUNT_JSON`
(Base64 de un service account de prueba) seteados, el contexto de Spring
levanta el bean `FirebaseApp` sin excepción y el bean `Firestore`
(`FirestoreClient.getFirestore(app)`) resuelve a una instancia no nula;
invocar el método `@Bean FirebaseApp` una segunda vez dentro del mismo
test (simulando resolución repetida en un contexto cacheado) no lanza
`IllegalStateException` — se verifica la guarda
`FirebaseApp.getApps().isEmpty()`.

**Dependencias**: TASK-E004.

### TASK-E006 — RabbitMqConfig

**Archivos**: `src/main/java/com/mtn/eventos/config/RabbitMqConfig.java`,
`src/test/java/com/mtn/eventos/config/RabbitMqConfigTest.java`

**Criterio de done**: los tres beans `Queue` tienen `isDurable() == true`
y nombres exactamente `ranking_changed`, `challenge_ended`,
`streak_broken` — ni una cola adicional declarada en el contexto; tras
arrancar el contexto, `rabbitTemplate.getMessageConverter()` es instancia
de `Jackson2JsonMessageConverter` (no el `SimpleMessageConverter` por
defecto de Spring AMQP).

**Dependencias**: TASK-E004.

---

## FASE 3 — DTOs de evento

### TASK-E007 — `RankingEntry` y `RankingChangedEvent`

**Archivos**: `src/main/java/com/mtn/eventos/event/RankingEntry.java`,
`src/main/java/com/mtn/eventos/event/RankingChangedEvent.java`,
`src/test/java/com/mtn/eventos/event/RankingChangedEventTest.java`

**Criterio de done**: serializar una instancia de ejemplo con un
`ObjectMapper` estándar (sin módulos registrados manualmente) produce un
JSON cuyas claves de primer nivel son exactamente `eventType`, `groupId`,
`previousRanking`, `newRanking`, `timestamp`, sin ninguna adicional; cada
elemento de `previousRanking`/`newRanking` serializa con exactamente
`userId` y `rank` como claves; `eventType` serializa siempre como el
literal `"ranking_changed"` sin que el test lo haya seteado explícitamente
en el builder (confirma el `@Builder.Default`).

**Dependencias**: TASK-E003.

### TASK-E008 — `ChallengeEndedEvent`

**Archivos**: `src/main/java/com/mtn/eventos/event/ChallengeEndedEvent.java`,
`src/test/java/com/mtn/eventos/event/ChallengeEndedEventTest.java`

**Criterio de done**: serializar el DTO produce un JSON cuyas claves de
primer nivel son exactamente `eventType`, `groupId`, `challengeId`,
`timestamp`, sin ninguna adicional; `eventType` siempre `"challenge_ended"`
sin setearlo a mano en el test.

**Dependencias**: TASK-E003.

### TASK-E009 — `StreakBrokenEvent`

**Archivos**: `src/main/java/com/mtn/eventos/event/StreakBrokenEvent.java`,
`src/test/java/com/mtn/eventos/event/StreakBrokenEventTest.java`

**Criterio de done**: serializar el DTO produce un JSON cuyas claves de
primer nivel son exactamente `eventType`, `userId`, `groupId`,
`timestamp`, sin ninguna adicional; `eventType` siempre `"streak_broken"`.

**Dependencias**: TASK-E003.

---

## FASE 4 — Publisher

### TASK-E010 — `EventPublisher`: mecanismo común de publicación y reintento

**Archivos**: `src/main/java/com/mtn/eventos/publisher/EventPublisher.java`
(método privado `publish(String queue, Object event, String contextFields)`),
`src/test/java/com/mtn/eventos/publisher/EventPublisherTest.java`

**Criterio de done** (con `RabbitTemplate` mockeado con Mockito):

- Caso feliz: `convertAndSend` no lanza excepción → exactamente **1**
  invocación a `convertAndSend`.
- Caso de éxito tras un reintento: el mock lanza excepción en la primera
  invocación y no lanza en la segunda → exactamente **2** invocaciones a
  `convertAndSend`.
- Caso de falla persistente: el mock lanza `AmqpException` en **cada**
  invocación → el método resulta en exactamente **3** llamadas a
  `convertAndSend` y retorna sin propagar ninguna excepción hacia el
  caller (`org.junit.jupiter.api.Assertions.assertDoesNotThrow`).
- Backoff: en el caso de falla persistente, el tiempo total transcurrido
  medido con `System.nanoTime()` alrededor de la llamada es `>= 1500ms`
  (500ms + 1000ms, backoff mínimo esperado entre 3 intentos) — o,
  alternativamente, con el `Thread.sleep` reemplazado por un
  `LongConsumer` inyectable en el test, se verifica que se invoca
  exactamente con `500` y luego con `1000`, en ese orden.
- Interrupción: si el hilo de test se marca interrumpido antes de que
  `Thread.sleep` retorne (simulable interrumpiendo el hilo de ejecución),
  el método retorna igual sin propagar `InterruptedException`, y
  `Thread.currentThread().isInterrupted()` es `true` al finalizar.

**Dependencias**: TASK-E006, TASK-E007, TASK-E008, TASK-E009.

### TASK-E011 — `EventPublisher.publishRankingChanged`

**Archivos**: `EventPublisher.java` (modificado), `EventPublisherTest.java`
(modificado)

**Criterio de done**: invocar `publishRankingChanged(event)` con un
`RankingChangedEvent` de ejemplo resulta en exactamente una invocación
`Mockito.verify(rabbitTemplate).convertAndSend(eq("ranking_changed"), same(event))`
(`same()`, no `eq()`, para probar identidad de referencia, no solo
igualdad estructural); con el mock devolviendo éxito, un captor de logs
(`ListAppender` de Logback o equivalente) confirma un evento de log en
nivel `INFO` cuyo mensaje formateado contiene `groupId` igual al
`event.getGroupId()`.

**Dependencias**: TASK-E010, TASK-E007.

### TASK-E012 — `EventPublisher.publishChallengeEnded`

**Archivos**: `EventPublisher.java` (modificado), `EventPublisherTest.java`
(modificado)

**Criterio de done**: invocar `publishChallengeEnded(event)` resulta en
exactamente una invocación
`Mockito.verify(rabbitTemplate).convertAndSend(eq("challenge_ended"), same(event))`;
el log `INFO` de éxito contiene `groupId` y `challengeId` iguales a los
del evento.

**Dependencias**: TASK-E010, TASK-E008.

### TASK-E013 — `EventPublisher.publishStreakBroken`

**Archivos**: `EventPublisher.java` (modificado), `EventPublisherTest.java`
(modificado)

**Criterio de done**: invocar `publishStreakBroken(event)` resulta en
exactamente una invocación
`Mockito.verify(rabbitTemplate).convertAndSend(eq("streak_broken"), same(event))`;
el log `INFO` de éxito contiene `userId` y `groupId` iguales a los del
evento.

**Dependencias**: TASK-E010, TASK-E009.

### TASK-E014 — `EventPublisher`: log de agotamiento sin stack trace

**Archivos**: `EventPublisher.java` (sin cambios de producción esperados
si TASK-E010 ya lo implementó correctamente; ajuste puntual si el test
detecta un incumplimiento), `EventPublisherTest.java` (modificado)

**Criterio de done**: con `RabbitTemplate.convertAndSend` lanzando
excepción en los 3 intentos, un captor de logs confirma que el evento de
log final es de nivel `ERROR` y que:

- `ILoggingEvent.getThrowableProxy() == null` (o el mecanismo equivalente
  del framework de logging elegido) — confirma que el `Throwable` nunca se
  pasó como argumento al logger.
- El mensaje formateado, inspeccionado como texto, no contiene ninguna
  línea que empiece con `"\tat "` (formato estándar de frame de stack
  trace de Java).
- El mensaje formateado contiene el JSON serializado del evento (el mismo
  `ObjectMapper`/`Jackson2JsonMessageConverter` que se hubiera usado para
  publicar) y el nombre completo de la clase de la excepción
  (`ex.getClass().getName()`).

**Dependencias**: TASK-E010.

---

## FASE 5 — Caches

### TASK-E015 — `GroupRankingCache`

**Archivos**: `src/main/java/com/mtn/eventos/cache/GroupRankingCache.java`,
`src/test/java/com/mtn/eventos/cache/GroupRankingCacheTest.java`

**Criterio de done**:

- `snapshot("g1")` sobre un cache recién creado (sin `put` previo para
  `"g1"`) devuelve un `Map` vacío (`size() == 0`), nunca `null`.
- Tras `put("g1", "u1", 3)`, `snapshot("g1")` devuelve un `Map` con
  exactamente la entrada `{"u1": 3}`.
- La copia es defensiva: intentar `put`/`clear` sobre el `Map` devuelto
  por `snapshot` lanza `UnsupportedOperationException`; y, por separado,
  un `Map` capturado por una llamada a `snapshot` **antes** de un `put`
  posterior sobre el cache sigue reflejando el estado viejo después de
  ese `put` (no cambia retroactivamente).
- Tras `put("g1", "u1", 3)` seguido de `remove("g1", "u1")`,
  `snapshot("g1")` vuelve a devolver un `Map` vacío.
- Tras dejar un grupo sin miembros (último `remove` de ese grupo), el
  cache no retiene un mapa interno vacío — verificable con un método de
  test-only que expone el tamaño del mapa externo, o infiriendo por
  igualdad de comportamiento entre un grupo nunca tocado y uno vaciado.
- Con `N` hilos ejecutando `put("g1", "u" + i, i)` en paralelo (uno por
  `i` de `0` a `N-1`) y una barrera de sincronización para maximizar
  solapamiento, `snapshot("g1")` al finalizar todos los hilos tiene
  exactamente `N` entradas (ninguna se pierde por condición de carrera).

**Dependencias**: TASK-E003.

### TASK-E016 — `ChallengeStatusCache`

**Archivos**: `src/main/java/com/mtn/eventos/cache/ChallengeStatusCache.java`,
`src/test/java/com/mtn/eventos/cache/ChallengeStatusCacheTest.java`

**Criterio de done**:

- `ChallengeStatusCache.keyOf("g1", "c1")` devuelve exactamente
  `"g1/c1"`.
- `get("g1/c1")` sobre un cache recién creado devuelve `null`.
- Tras `put("g1/c1", "active")`, `get("g1/c1")` devuelve exactamente
  `"active"`.
- Tras `remove("g1/c1")`, `get("g1/c1")` vuelve a devolver `null`.

**Dependencias**: TASK-E003.

### TASK-E017 — `StreakCache`

**Archivos**: `src/main/java/com/mtn/eventos/cache/StreakCache.java`,
`src/test/java/com/mtn/eventos/cache/StreakCacheTest.java`

**Criterio de done**:

- `get("u1")` sobre un cache recién creado devuelve `null`.
- Tras `put("u1", 5)`, `get("u1")` devuelve exactamente `5`.
- Tras `remove("u1")`, `get("u1")` vuelve a devolver `null`.

**Dependencias**: TASK-E003.

---

## FASE 6 — Listeners

### TASK-E018 — `RankingChangedListener`: extracción de path y siembra (`ADDED`/`REMOVED`)

**Archivos**: `src/main/java/com/mtn/eventos/listener/RankingChangedListener.java`,
`src/test/java/com/mtn/eventos/listener/RankingChangedListenerTest.java`

**Criterio de done**:

- Con un `DocumentChange` mockeado cuya `DocumentReference` simula el path
  `/groups/g1/members/u1`, el método package-private de extracción de
  `groupId` devuelve exactamente `"g1"`, y `userId` (`doc.getId()`)
  devuelve exactamente `"u1"` — testeable sin un `QuerySnapshot` real.
- Un `DocumentChange` de tipo `ADDED` con `rank = 3` resulta en
  `groupRankingCache.snapshot("g1")` conteniendo `{"u1": 3}`, y **cero**
  invocaciones a `eventPublisher.publishRankingChanged(...)`.
- Un `DocumentChange` de tipo `ADDED` con `rank` ausente/nulo resulta en
  `groupRankingCache.snapshot("g1")` sin ninguna entrada para `"u1"`, y
  cero invocaciones al publisher.
- Un `DocumentChange` de tipo `REMOVED` sobre un miembro previamente
  sembrado resulta en que `groupRankingCache.snapshot("g1")` ya no
  contiene esa entrada, y cero invocaciones al publisher.

**Dependencias**: TASK-E015, TASK-E011.

### TASK-E019 — `RankingChangedListener`: condición de disparo y agrupación por grupo

**Archivos**: `RankingChangedListener.java` (modificado),
`RankingChangedListenerTest.java` (modificado)

**Criterio de done**:

- `MODIFIED` con `rank = 3` sobre un miembro cacheado con `rank = 3`
  (mismo valor reescrito) resulta en **cero** invocaciones a
  `publishRankingChanged`.
- `MODIFIED` con `rank` nuevo distinto del cacheado resulta en
  exactamente **una** invocación a `publishRankingChanged`, con el DTO
  capturado (`ArgumentCaptor`) conteniendo `previousRanking` igual al
  estado del cache antes del cambio y `newRanking` igual al estado
  después.
- Un callback con `DocumentChange` de dos `groupId` distintos (`g1` con
  un cambio real de `rank`, `g2` sin ningún cambio real) resulta en
  exactamente **una** invocación a `publishRankingChanged` (la de `g1`),
  y el `RankingChangedEvent` capturado no contiene ningún `userId`
  perteneciente a `g2`.
- Un callback con dos miembros del mismo grupo modificados, ambos con
  cambio real de `rank`, resulta en **una sola** invocación a
  `publishRankingChanged` para ese grupo, con `newRanking` reflejando los
  dos cambios a la vez.
- Una excepción no capturada al procesar un `DocumentChange` puntual
  (forzada con un mock que lanza `RuntimeException` al leer un campo) no
  impide que el resto de los `DocumentChange` del mismo callback (mismo
  grupo u otro grupo) se procesen — verificable con un segundo cambio
  válido, en el mismo callback, que sí resulta en su invocación esperada
  al publisher.

**Dependencias**: TASK-E018.

### TASK-E020 — `RankingChangedListener`: arranque y `register`

**Archivos**: `RankingChangedListener.java` (modificado),
`RankingChangedListenerTest.java` (modificado)

**Criterio de done**: simulando el arranque con **10 grupos** ya
existentes en Firestore, cada uno con miembros, entregados como
`DocumentChange.Type.ADDED` en un único callback,
`Mockito.verifyNoInteractions(eventPublisher)` **no** falla (cero
invocaciones en total); `register(firestore)` invoca
`firestore.collectionGroup("members").addSnapshotListener(...)`
exactamente una vez y devuelve el `ListenerRegistration` que ese mock
configurado devuelve.

**Dependencias**: TASK-E019, TASK-E005.

### TASK-E021 — `ChallengeEndedListener`: path, condición de disparo y reapertura

**Archivos**: `src/main/java/com/mtn/eventos/listener/ChallengeEndedListener.java`,
`src/test/java/com/mtn/eventos/listener/ChallengeEndedListenerTest.java`

**Criterio de done**:

- Extracción de `groupId`/`challengeId` desde un path simulado
  `/groups/g1/challenges/c1` devuelve exactamente `"g1"` y `"c1"`.
- `ADDED` con `status = "closed"` (sin transición previa observada)
  resulta en `challengeStatusCache.get("g1/c1") == "closed"` y **cero**
  invocaciones al publisher.
- `MODIFIED` con transición `active → closed` resulta en exactamente
  **una** invocación a `publishChallengeEnded` con `groupId = "g1"`,
  `challengeId = "c1"`.
- `MODIFIED` con transición `active → cancelled` (o cualquier otra
  distinta de `active → closed`, incluida `upcoming → active`) resulta en
  **cero** invocaciones al publisher, y `challengeStatusCache.get("g1/c1")`
  refleja el nuevo status igual.
- `MODIFIED` con `status` reescrito igual al cacheado resulta en cero
  invocaciones.
- **La secuencia `active → closed → active → closed`** (`MODIFIED`
  consecutivos sobre el mismo `challengeId`) produce **exactamente 2**
  invocaciones a `publishChallengeEnded` — una por cada `→ closed` real,
  ninguna por la reapertura `closed → active`.
- `REMOVED` resulta en `challengeStatusCache.get("g1/c1") == null` y cero
  invocaciones al publisher.

**Dependencias**: TASK-E016, TASK-E012.

### TASK-E022 — `ChallengeEndedListener`: arranque y `register`

**Archivos**: `ChallengeEndedListener.java` (modificado),
`ChallengeEndedListenerTest.java` (modificado)

**Criterio de done**: simulando el arranque con challenges preexistentes
(mezcla de `"active"` y `"closed"`) entregados como `ADDED`,
`Mockito.verifyNoInteractions(eventPublisher)` no falla; `register(firestore)`
invoca `firestore.collectionGroup("challenges").addSnapshotListener(...)`
exactamente una vez.

**Dependencias**: TASK-E021, TASK-E005.

### TASK-E023 — `StreakBrokenListener`: condición de disparo y fan-out

**Archivos**: `src/main/java/com/mtn/eventos/listener/StreakBrokenListener.java`,
`src/test/java/com/mtn/eventos/listener/StreakBrokenListenerTest.java`

**Criterio de done**:

- `MODIFIED` con `streakDays` nuevo mayor o igual al cacheado resulta en
  **cero** invocaciones al publisher, y `streakCache.get(userId)` refleja
  el valor nuevo igual.
- `MODIFIED` con `streakDays` nuevo estrictamente menor al cacheado y
  `groupIds = ["g1", "g2"]` resulta en **exactamente 2** invocaciones a
  `publishStreakBroken` (una por grupo); los dos `StreakBrokenEvent`
  capturados con `ArgumentCaptor` tienen `groupId` distintos (`"g1"` y
  `"g2"`) y **el mismo valor de `timestamp` entre sí** (comparación de
  igualdad de `String`, no de proximidad temporal).
- La misma condición con `groupIds = []` (o el campo ausente) resulta en
  **cero** invocaciones al publisher, y un captor de logs confirma una
  entrada en nivel `INFO` (no `WARN` ni `ERROR`) conteniendo el `userId`.
- En ambos casos (con o sin `groupIds`), `streakCache.get(userId)` queda
  actualizado al `streakDays` nuevo — confirmando que el cache se
  actualiza antes de (e independientemente de) intentar publicar.

**Dependencias**: TASK-E017, TASK-E013.

### TASK-E024 — `StreakBrokenListener`: arranque y `register`

**Archivos**: `StreakBrokenListener.java` (modificado),
`StreakBrokenListenerTest.java` (modificado)

**Criterio de done**: simulando el arranque con usuarios preexistentes
entregados como `ADDED`, `Mockito.verifyNoInteractions(eventPublisher)` no
falla; `register(firestore)` invoca
`firestore.collection("users").addSnapshotListener(...)` exactamente una
vez.

**Dependencias**: TASK-E023, TASK-E005.

### TASK-E025 — `FirestoreListenerRegistrar`

**Archivos**: `src/main/java/com/mtn/eventos/listener/FirestoreListenerRegistrar.java`,
`src/test/java/com/mtn/eventos/listener/FirestoreListenerRegistrarTest.java`

**Criterio de done**:

- Con los tres listeners mockeados, cada uno devolviendo un
  `ListenerRegistration` mockeado distinto, publicar un
  `ApplicationReadyEvent` resulta en exactamente **una** invocación a
  `register(firestore)` en cada uno de los tres listeners
  (`Mockito.verify(listener, times(1)).register(any())` × 3).
- Invocar el método anotado `@PreDestroy` resulta en exactamente **una**
  invocación a `.remove()` en cada una de las tres `ListenerRegistration`
  devueltas en el paso anterior.
- Con la `ListenerRegistration` del primer listener lanzando
  `RuntimeException` al llamar `.remove()`, las otras dos **igual**
  reciben su invocación a `.remove()` (aislamiento de fallos entre las
  tres bajas).

**Dependencias**: TASK-E020, TASK-E022, TASK-E024.

---

## FASE 7 — Deploy

### TASK-E026 — Dockerfile

**Archivos**: `Dockerfile` (raíz del repo)

**Criterio de done**: `docker build -t mtn-eventos .` termina con código
de salida `0`; el archivo declara al menos dos instrucciones `FROM`
(multi-stage: build + runtime); la imagen final tiene una instrucción
`USER` distinta de `root`; no existe ningún `docker-compose.yml` en el
repo.

**Dependencias**: TASK-E025.

### TASK-E027 — .dockerignore

**Archivos**: `.dockerignore` (raíz del repo)

**Criterio de done**: el archivo incluye al menos las entradas `target/`
y `.git/`; construir la imagen con `docker build --progress=plain .` no
muestra esos directorios como parte del build context transferido
(verificable por el tamaño reportado del contexto, sensiblemente menor
que `du -sh .` de la raíz del repo con `target/` poblado).

**Dependencias**: TASK-E025.

### TASK-E028 — .env.example

**Archivos**: `.env.example` (raíz del repo)

**Criterio de done**: el archivo contiene exactamente las seis claves
`FIREBASE_PROJECT_ID`, `FIREBASE_SERVICE_ACCOUNT_JSON`, `RABBITMQ_HOST`,
`RABBITMQ_PORT`, `RABBITMQ_USER`, `RABBITMQ_PASS` (una por línea, forma
`CLAVE=`), sin valor asignado a ninguna, y sin ninguna clave adicional.

**Dependencias**: TASK-E025.

### TASK-E029 — README.md

**Archivos**: `README.md` (raíz del repo)

**Criterio de done**: el archivo contiene una sección con el comando
exacto para correr local (`mvn spring-boot:run` con las seis variables de
entorno listadas), una sección de build/run con Docker que referencia
`Dockerfile` (TASK-E026), y una oración explícita indicando que el
servicio no expone ningún puerto HTTP de aplicación.

**Dependencias**: TASK-E025.

---

## Tabla de dependencias y paralelismo

| Grupo paralelizable | Tareas | Puede empezar cuando |
|---|---|---|
| A (secuencial, raíz de todo) | TASK-E001 | — |
| B | TASK-E002, TASK-E003 | TASK-E001 completa |
| C | TASK-E004, TASK-E007, TASK-E008, TASK-E009, TASK-E015, TASK-E016, TASK-E017 | TASK-E003 completa — siete tareas sin dependencias entre sí (config base, los tres DTOs, las tres caches) |
| D | TASK-E005, TASK-E006 | TASK-E004 completa (ambas leen del mismo `application.yml`, no dependen entre sí) |
| E | TASK-E010 | TASK-E006, TASK-E007, TASK-E008 y TASK-E009 completas |
| F | TASK-E011, TASK-E012, TASK-E013, TASK-E014 | TASK-E010 completa — cuatro tareas independientes entre sí |
| G — cadena ranking | TASK-E018 → TASK-E019 → TASK-E020 | TASK-E015 y TASK-E011 completas (inicio de la cadena) |
| G — cadena challenge | TASK-E021 → TASK-E022 | TASK-E016 y TASK-E012 completas |
| G — cadena streak | TASK-E023 → TASK-E024 | TASK-E017 y TASK-E013 completas |
| H | TASK-E025 | TASK-E020, TASK-E022 **y** TASK-E024 completas (converge las tres cadenas de G) |
| I | TASK-E026, TASK-E027, TASK-E028, TASK-E029 | TASK-E025 completa — cuatro tareas independientes entre sí |

Notas de lectura de la tabla:

- Las **tres cadenas del Grupo G corren en paralelo entre sí** (ranking,
  challenge y streak no comparten cache ni código) — son tres equipos de
  trabajo simultáneos, cada uno con su propia secuencia interna de 2–3
  tareas que sí es estrictamente secuencial dentro de la cadena.
- El **Grupo C es la ventana de paralelismo más ancha del backlog**: siete
  tareas (config base + los tres DTOs + las tres caches) dependen
  únicamente de que exista la estructura de paquetes, nada más.
- TASK-E010 es un punto de sincronización real (necesita RabbitMqConfig y
  los tres DTOs a la vez) antes de que el Grupo F pueda arrancar.
- TASK-E025 es el único punto donde **todo** el trabajo de listeners
  converge — no puede empezar hasta que las tres cadenas de G terminaron,
  y de ahí en adelante el backlog vuelve a abrirse en el Grupo I (cuatro
  archivos de deploy independientes entre sí).

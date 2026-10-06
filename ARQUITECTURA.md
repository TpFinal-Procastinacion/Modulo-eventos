# Arquitectura y funcionamiento — Módulo de Eventos

Este documento explica **qué hace cada pieza del código que ya está
implementado** y cómo se conectan entre sí. Es el mapa del "qué" y el
"cómo". El "por qué" de cada decisión (por qué 3 reintentos y no 5, por qué
`ConcurrentHashMap` y no `synchronized`, por qué el fan-out de
`streak_broken`, etc.) está en las specs bajo [`specs/`](./specs) — este
archivo remite a ellas en vez de repetirlas.

Para instrucciones de cómo correr el servicio, ver [`README.md`](./README.md).

---

## 1. Qué es esto

Una aplicación Spring Boot **headless** (sin puertos HTTP) que:

1. Se suscribe a tres colecciones/collection groups de Firestore vía el
   Admin SDK.
2. Detecta transiciones de estado reales (no solo "el documento cambió").
3. Arma un DTO de evento y lo publica en la cola de RabbitMQ
   correspondiente.

Implementa el backlog completo de
[`specs/001-modulo-eventos/tasks.md`](./specs/001-modulo-eventos/tasks.md)
(FASE 1 a FASE 7): 87 tests, todos en verde.

---

## 2. Estructura de directorios

```
.
├── CONSTITUTION.md            # contrato de mensajes, reglas comunes, stack cerrado
├── README.md                  # cómo correr el servicio (local y con Docker)
├── ARQUITECTURA.md            # este archivo
├── Dockerfile                 # build multi-stage
├── .dockerignore
├── .env.example                # las 6 variables de entorno, sin valores
├── pom.xml
│
├── specs/                     # documentos de diseño (el "por qué")
│   ├── 001-modulo-eventos/    # spec.md + plan.md + tasks.md del módulo completo
│   ├── 002-event-publisher/   # spec.md de EventPublisher
│   ├── 003-estado-previo/     # spec.md de las tres caches
│   └── 004-listeners/         # spec.md de los tres listeners + registrador
│
└── src/
    ├── main/java/com/mtn/eventos/
    │   ├── EventosApplication.java        # main(), arranca headless
    │   │
    │   ├── config/
    │   │   ├── application.yml (en resources, no aquí)
    │   │   ├── FirebaseConfig.java
    │   │   ├── RabbitMqConfig.java
    │   │   ├── MissingEnvironmentVariableException.java
    │   │   └── MissingEnvironmentVariableFailureAnalyzer.java
    │   │
    │   ├── event/                          # DTOs del contrato (CONSTITUTION §4)
    │   │   ├── RankingEntry.java
    │   │   ├── RankingChangedEvent.java
    │   │   ├── ChallengeEndedEvent.java
    │   │   └── StreakBrokenEvent.java
    │   │
    │   ├── publisher/
    │   │   └── EventPublisher.java         # única clase que toca RabbitTemplate
    │   │
    │   ├── cache/                          # "cómo estaba antes" de cada listener
    │   │   ├── GroupRankingCache.java
    │   │   ├── ChallengeStatusCache.java
    │   │   └── StreakCache.java
    │   │
    │   └── listener/                       # orquestación: Firestore → cache → DTO → publisher
    │       ├── RankingChangedListener.java
    │       ├── ChallengeEndedListener.java
    │       ├── StreakBrokenListener.java
    │       └── FirestoreListenerRegistrar.java
    │
    ├── main/resources/
    │   ├── application.yml
    │   └── META-INF/spring.factories       # registra el FailureAnalyzer
    │
    └── test/java/com/mtn/eventos/          # mismo árbol que main, un *Test.java por clase
```

Un paquete por responsabilidad, tal como fija `CONSTITUTION.md` §7. El
`groupId` Maven es `com.mtn`, el `artifactId` es `mtn-eventos`, Java 21,
Spring Boot 3.3.13.

---

## 3. Cómo arranca el proceso

```
EventosApplication.main()
  → SpringApplicationBuilder(...).web(WebApplicationType.NONE).run(args)
```

No hay servidor web: `mvn spring-boot:run` o el jar arrancan y **no** abren
ningún puerto (verificado corriendo el jar real y confirmando que una
conexión a `localhost:8080` es rechazada).

### 3.1 Validación de variables de entorno (antes de cualquier lógica de negocio)

`application.yml` mapea las seis variables de `CONSTITUTION.md` §8 con
sintaxis `${VAR:}` (default vacío) — así ninguna falla por resolución cruda
de placeholder de Spring. La validación real está centralizada en los
constructores de `FirebaseConfig` y `RabbitMqConfig`: si alguna variable
llega vacía, lanzan `MissingEnvironmentVariableException` con un mensaje
que nombra la variable exacta (`"Falta la variable de entorno
RABBITMQ_HOST"`, por ejemplo).

Esa excepción la intercepta `MissingEnvironmentVariableFailureAnalyzer`
(registrado en `META-INF/spring.factories`), que le dice a Spring Boot que
imprima solo la `Description`/`Action` — **nunca** el stack trace completo
que Spring Boot imprime por defecto ante una falla de arranque. Esto se
verificó corriendo el jar y la imagen Docker real sin variables:

```
APPLICATION FAILED TO START
Description:
Falta la variable de entorno RABBITMQ_HOST
Action:
Configura esa variable de entorno (ver .env.example) y volve a iniciar la aplicacion.
```

El proceso termina con código de salida `1`, sin colgarse.

### 3.2 Arranque de los listeners

Una vez que el contexto de Spring terminó de construirse (todos los beans
de configuración, caches, publisher y listeners ya existen), Spring emite
`ApplicationReadyEvent`. `FirestoreListenerRegistrar` reacciona a ese
evento y llama `register(firestore)` en los tres listeners — cada uno se
suscribe a su propia colección/collection group y devuelve un
`ListenerRegistration`, que el registrador guarda.

Al apagar el proceso, `@PreDestroy` llama `.remove()` en las tres
suscripciones, cada una en su propio `try/catch` (si una falla al darse de
baja, las otras dos se dan de baja igual).

---

## 4. Paquete `config`

| Archivo | Rol |
|---|---|
| `application.yml` | Mapea las 6 env vars a propiedades de Spring (`spring.rabbitmq.*`, `firebase.*`), sin ningún valor hardcodeado. |
| `FirebaseConfig` | Valida `FIREBASE_PROJECT_ID`/`FIREBASE_SERVICE_ACCOUNT_JSON`, decodifica el Base64, inicializa `FirebaseApp` (con guarda contra doble inicialización) y expone el bean `Firestore`. |
| `RabbitMqConfig` | Valida las 4 variables de Rabbit, declara las tres colas durables (`ranking_changed`, `challenge_ended`, `streak_broken`, expuestas también como constantes públicas para que el resto del código no repita los literales) y el `Jackson2JsonMessageConverter` que Spring Boot inyecta automáticamente en su `RabbitTemplate` autoconfigurado. |
| `MissingEnvironmentVariableException` / `...FailureAnalyzer` | El mecanismo de "falla rápido, con mensaje claro, sin stack trace" descripto arriba. |

---

## 5. Paquete `event` (los DTOs del contrato)

Tres clases, una por `eventType` de `CONSTITUTION.md` §4:
`RankingChangedEvent` (+ `RankingEntry` como elemento de sus dos listas),
`ChallengeEndedEvent`, `StreakBrokenEvent`.

Todas con Lombok `@Value` (inmutables, sin setters). Dos decisiones
puntuales:

- **`eventType` no es un parámetro de constructor.** Es un campo con
  inicializador fijo (`String eventType = "ranking_changed";`) — Lombok
  excluye del constructor generado a los campos `final` ya inicializados
  en la declaración. Resultado: es literalmente imposible pasar un
  `eventType` distinto por accidente, y no hace falta builder.
- **`timestamp` es `String`, no `Instant`.** Serializar `Instant` con
  Jackson por defecto necesita el módulo `jackson-datatype-jsr310`, que no
  está en la lista de dependencias. El listener que arma el DTO formatea
  el instante a texto ISO-8601 (`DateTimeFormatter.ISO_INSTANT`) antes de
  construirlo.

Sin builder en ninguno de los tres: si el contrato agrega un campo mañana,
todo call site existente deja de compilar en vez de fallar en silencio.

---

## 6. Paquete `publisher` (`EventPublisher`)

La **única** clase que conoce `RabbitTemplate`. Tres métodos públicos
(`publishRankingChanged`, `publishChallengeEnded`, `publishStreakBroken`)
delegan en un método privado común:

```
publish(queue, event, contextFields)
  → hasta 3 intentos de rabbitTemplate.convertAndSend(queue, event)
  → backoff 500ms, luego 1000ms (Thread.sleep, sin librerías externas)
  → éxito: log INFO con eventType, queue, contextFields, attempts
  → agotados los 3 intentos: log ERROR y se descarta — nunca relanza
```

Nunca deja escapar una excepción hacia el listener que lo llamó (así una
falla de RabbitMQ en un evento puntual no corta el procesamiento del resto
del callback de Firestore). El log de error nunca recibe el objeto
`Throwable` — solo `ex.getClass().getSimpleName()` y `ex.getMessage()`
como texto, así Logback nunca imprime un stack trace. El JSON que se deja
en ese log de error se genera reusando `rabbitTemplate.getMessageConverter()`
(el mismo `Jackson2JsonMessageConverter` de `RabbitMqConfig`), sin agregar
una segunda dependencia a la clase — su único campo es el `RabbitTemplate`.

---

## 7. Paquete `cache` (estado previo)

Los snapshots de Firestore traen el documento **nuevo**, nunca el valor
anterior. Estas tres clases son la memoria que permite comparar:

| Clase | Qué recuerda | Estructura |
|---|---|---|
| `GroupRankingCache` | `rank` de cada miembro de cada grupo | `ConcurrentHashMap<groupId, ConcurrentHashMap<userId, Integer>>` |
| `ChallengeStatusCache` | `status` de cada desafío | `ConcurrentHashMap<"groupId/challengeId", String>` |
| `StreakCache` | `streakDays` de cada usuario | `ConcurrentHashMap<userId, Integer>` |

Ninguna sabe nada de Firestore, de `EventPublisher` ni de los DTOs — solo
guardan y devuelven valores primitivos. `GroupRankingCache.snapshot(groupId)`
devuelve una **copia inmutable** (`Map.copyOf`), nunca la referencia
interna — necesario para que `previousRanking` no cambie retroactivamente
cuando el listener sigue aplicando cambios sobre el mismo cache. Todas
devuelven "vacío"/`null` ante una clave inexistente, nunca lanzan.

---

## 8. Paquete `listener` (la capa de orquestación)

Cada listener sigue el mismo patrón:

```
register(firestore)          → se suscribe, devuelve ListenerRegistration
onEvent(snapshot, error)      → si error != null: log ERROR, no relanza, no reintenta
                               → si no: itera los DocumentChange del callback
por cada DocumentChange:
  try { procesar según el Type (ADDED/MODIFIED/REMOVED) }
  catch (RuntimeException) { log WARN, sigue con el resto }
```

- **`RankingChangedListener`**: agrupa los cambios del callback por
  `groupId` **antes** de procesarlos — nunca mezcla miembros de dos grupos
  en el mismo evento. Publica como máximo un evento por grupo, con el
  ranking completo (no solo los miembros que cambiaron).
- **`ChallengeEndedListener`**: sin agrupación (el payload es puntual por
  `challengeId`). Dispara solo en la transición exacta `active → closed`
  — reabrir y volver a cerrar produce un segundo evento independiente,
  porque el cache no tiene memoria de "ya avisé una vez".
- **`StreakBrokenListener`**: si `streakDays` bajó, publica un evento por
  cada `groupId` en `groupIds[]` del usuario **en ese momento** (fan-out).
  Genera **un solo** `Instant.now()` antes del loop y lo reutiliza,
  formateado, en los N eventos — así comparten exactamente el mismo
  `timestamp`.
- **`FirestoreListenerRegistrar`**: el único componente que llama
  `register`/`.remove()` — ata el ciclo de vida de los tres listeners al
  `ApplicationReadyEvent`/`@PreDestroy` de Spring.

En los tres listeners, `ADDED` y `REMOVED` **nunca** llaman a
`EventPublisher` — solo `MODIFIED` entra a la rama que evalúa si hubo un
cambio real. Por eso el primer snapshot (que Firestore entrega como una
ráfaga de `ADDED`, arranque o resync) siembra las caches sin publicar ni
un evento.

---

## 9. Flujo de punta a punta (ejemplo: `ranking_changed`)

1. Un usuario sube de posición en un grupo → algo (fuera de este repo)
   escribe `rank` nuevo en `/groups/g1/members/u1`.
2. El Admin SDK entrega un `DocumentChange` tipo `MODIFIED` al callback de
   `RankingChangedListener`.
3. El listener agrupa por `groupId` (`g1`), toma
   `groupRankingCache.snapshot("g1")` como `before`, lee el `rank` nuevo
   del documento, lo compara contra `before.get("u1")`.
4. Si son distintos: actualiza el cache (`put`), arma
   `previousRanking`/`newRanking` a partir de `before`/`after`, construye
   `new RankingChangedEvent("g1", previousRanking, newRanking, timestamp)`.
5. Llama `eventPublisher.publishRankingChanged(event)`.
6. `EventPublisher` hace `rabbitTemplate.convertAndSend("ranking_changed", event)`
   — con reintento si RabbitMQ falla, sin propagar la excepción de vuelta
   al listener en ningún caso.
7. El mensaje llega a la cola `ranking_changed`, durable, en JSON con
   exactamente los campos del contrato — listo para que lo consuma el
   Módulo de Notificaciones (otro repo, fuera de este alcance).

---

## 10. Tests

Un `*Test.java` por cada clase de producción, en el mismo paquete bajo
`src/test/java`. Algunos patrones que se repiten:

- Los tipos del Admin SDK que hacen falta simular (`QueryDocumentSnapshot`,
  `DocumentChange`) tienen constructores *package-private* — no se pueden
  instanciar directo desde los tests, así que siempre se mockean con
  Mockito, encadenando `getReference().getParent().getParent().getId()`
  para simular el path de un documento.
- Los asserts sobre logs (nivel exacto, ausencia de stack trace, contenido
  del mensaje) usan un `ListAppender` de Logback adjuntado al logger de la
  clase bajo test.
- `GroupRankingCacheTest` incluye un test de concurrencia real (200 hilos
  escribiendo al mismo grupo), no simulado.
- Donde la spec pide verificar que se reenvía la misma referencia del DTO
  (no una copia), los tests usan `Mockito.same(...)`, no `eq(...)`.

`mvn test` corre **87 tests**, todos en verde.

---

## 11. Deploy

`Dockerfile` multi-stage: una etapa con Maven + JDK completo que compila,
una etapa final `eclipse-temurin:21-jre-alpine` que solo lleva el JRE y el
jar, corriendo como usuario no-root. Verificado con un build y run reales:
la imagen final no tiene `mvn` ni `javac`, y corrida sin variables de
entorno falla en ~1 segundo con el mismo mensaje limpio descripto en la
sección 3.1. `.dockerignore` deja el contexto de build en ~95 KB (excluye
`target/`, `.git/`, `specs/`, `*.md`). Detalle de comandos en
[`README.md`](./README.md).

---

## 12. Dónde está el "por qué" de cada decisión

Este archivo es el mapa de qué existe y cómo encaja. La justificación
detallada de cada decisión de diseño vive en:

- [`specs/001-modulo-eventos/spec.md`](./specs/001-modulo-eventos/spec.md) — decisión transversal de cache/cambio real, condiciones de disparo de los tres eventos, payloads.
- [`specs/002-event-publisher/spec.md`](./specs/002-event-publisher/spec.md) — por qué 3 reintentos y ese backoff, por qué nunca propaga, cómo se garantiza el JSON exacto.
- [`specs/003-estado-previo/spec.md`](./specs/003-estado-previo/spec.md) — por qué `ConcurrentHashMap`, por qué copias defensivas, qué pasa si falla la publicación.
- [`specs/004-listeners/spec.md`](./specs/004-listeners/spec.md) — por qué el fan-out de `streak_broken`, por qué la reapertura de un desafío cuenta como evento nuevo, registro/baja de los listeners.
- [`specs/001-modulo-eventos/plan.md`](./specs/001-modulo-eventos/plan.md) y [`tasks.md`](./specs/001-modulo-eventos/tasks.md) — fases de implementación y backlog de tareas que este código instancia.

---

## Eventos agregados (challenge_started, member_joined, streak_milestone, streak_at_risk)

Contratos en [`CONSTITUTION.md`](./CONSTITUTION.md) §4. Resumen de cómo se detectan:

| Evento | Clase | Fuente | Disparo |
|---|---|---|---|
| `challenge_started` | `listener/ChallengeStartedListener` | collection group `challenges` | `status` pasa a `"active"`, o desafío creado ya activo después de la carga inicial |
| `member_joined` | `listener/MemberJoinedListener` | collection group `members` | documento `ADDED` después de la carga inicial |
| `streak_milestone` | `listener/StreakMilestoneListener` | colección `users` | `streakDays` cruza 7, 30, 100 o 365 (se publica el mayor) |
| `streak_at_risk` | `scheduler/StreakAtRiskScheduler` | consulta periódica a `users` | desde `STREAK_AT_RISK_HOUR`, `streakDays > 0` y `lastUsageAt` no es de hoy; una vez por usuario por día |

Los tres listeners nuevos se registran en `FirestoreListenerRegistrar` igual que los originales.
Cada uno guarda su propio estado previo en memoria en vez de compartir los caches existentes:
si dos listeners escribieran el mismo cache, el que corre segundo vería el valor ya actualizado
y nunca detectaría la transición.

El primer snapshot de un listener trae todos los documentos existentes como `ADDED`; los
listeners nuevos lo usan solo para sembrar estado, nunca para publicar.

`streak_at_risk` está **desactivado por defecto**; se activa con `STREAK_AT_RISK_ENABLED=true`.


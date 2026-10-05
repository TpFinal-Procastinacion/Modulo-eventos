# Plan de implementación — Módulo de Eventos

Referencias obligatorias: [`CONSTITUTION.md`](../../CONSTITUTION.md),
[`spec.md`](./spec.md) (decisión de diseño transversal, condiciones de
disparo, payloads, arranque),
[`specs/002-event-publisher/spec.md`](../002-event-publisher/spec.md)
(`EventPublisher`), [`specs/003-estado-previo/spec.md`](../003-estado-previo/spec.md)
(las tres caches) y [`specs/004-listeners/spec.md`](../004-listeners/spec.md)
(los tres listeners y el registrador). Este plan no redefine ninguna
decisión de comportamiento — instancia en archivos concretos lo que esos
cinco documentos ya fijaron. Ante cualquier duda de comportamiento, la
fuente es la spec correspondiente, no este documento.

Estado: propuesta, sin código todavía.

---

## Convenciones fijadas para este plan

No estaban explícitas en la constitución ni en las specs, así que quedan
fijadas acá:

- **groupId Maven**: `com.mtn` · **artifactId**: `mtn-eventos`.
- **Paquete raíz**: `com.mtn.eventos`.
- **Java 21** (LTS), **Spring Boot 3.3.x** (última estable), gestionado
  100% por `spring-boot-starter-parent` como parent del POM — ninguna
  dependencia necesita versión explícita salvo `firebase-admin`, que no
  está en el BOM de Spring Boot.
- **Sin `spring-boot-starter-web`**: la app es headless
  (`CONSTITUTION.md` §1/§6). En `main()` se fuerza
  `WebApplicationType.NONE` explícitamente para no depender de que ningún
  starter transitivo traiga Tomcat sin querer.
- **`com.fasterxml.jackson.core:jackson-databind` sin versión explícita**
  (administrada por el BOM del parent): necesario para
  `Jackson2JsonMessageConverter` (FASE 2) y no llega transitivamente sin
  `spring-boot-starter-web`/`-json`. Es la única adición fuera de la lista
  de dependencias originalmente pedida; se señala acá por ese motivo.
- **Sin `spring-retry`**: el reintento acotado de `EventPublisher`
  (`specs/002-event-publisher/spec.md` §3) es un loop manual con backoff,
  no `@Retryable` — evita sumar `spring-retry` + `spring-aspects` fuera de
  la lista de dependencias cerrada.

### Estructura interna de paquetes

```
com.mtn.eventos
├── EventosApplication.java        (raíz — única clase fuera de un subpaquete)
├── config/     → FirebaseConfig, RabbitMqConfig
├── event/      → RankingEntry, RankingChangedEvent, ChallengeEndedEvent, StreakBrokenEvent
├── publisher/  → EventPublisher
├── cache/      → GroupRankingCache, ChallengeStatusCache, StreakCache
└── listener/   → RankingChangedListener, ChallengeEndedListener, StreakBrokenListener, FirestoreListenerRegistrar
```

Un paquete por responsabilidad (convención de la constitución §7). La
correspondencia es 1:1 con las capas ya especificadas: `config` no tiene
spec propia (es infraestructura de Spring), `event` instancia el contrato
de `CONSTITUTION.md` §4, `publisher` instancia
`specs/002-event-publisher/spec.md`, `cache` instancia
`specs/003-estado-previo/spec.md`, `listener` instancia
`specs/004-listeners/spec.md`. `src/test/java/com/mtn/eventos/` espeja
exactamente esta misma jerarquía.

### Tipos para `timestamp` en los DTO: `String`, no `Instant`

Los tres DTOs de evento (FASE 3) representan `timestamp` como `String`
(ya formateado ISO-8601 en el momento de construcción), no como
`java.time.Instant`. Motivo: serializar `Instant` con Jackson por defecto
requiere el módulo `jackson-datatype-jsr310` registrado en el
`ObjectMapper` (para que sepa convertirlo a texto ISO-8601 en vez de a un
array de segundos/nanos, su representación interna) — ese módulo no está
en la lista de dependencias fijada para este proyecto, y sumarlo solo para
esto no está justificado por el tamaño del problema.

En cambio, si el campo ya es un `String` construido con
`DateTimeFormatter.ISO_INSTANT.format(Instant.now())` **antes** de armar
el DTO (responsabilidad del listener, `specs/004-listeners/spec.md` §1.1),
Jackson lo serializa como cualquier otro campo `String` — sin
configuración adicional, sin módulos, sin `@JsonFormat`. El DTO nunca
maneja `Instant` internamente, solo el resultado final ya formateado; el
único lugar donde existe un `Instant` en memoria es la línea que lo genera
en el listener, que se descarta apenas se formatea a `String`.

---

## Mapa de dependencias entre fases

```
FASE 1 (Scaffolding)
   │
   ├──────────────┬──────────────┐
   ▼              ▼              ▼
FASE 2         FASE 3         FASE 5
(Config)       (DTOs)         (Caches)
   │              │
   └──────┬───────┘
          ▼
       FASE 4
      (Publisher)
          │
          └──────┬───────┘
                 ▼           (FASE 5 también entra acá)
              FASE 6
             (Listeners)
                 │
                 ▼
              FASE 7
              (Deploy)
```

**Regla general**: cada capa depende de que la capa que consume esté
completa, no de que las capas *hermanas* (que no consume) también lo
estén. Eso es lo que abre las ventanas de paralelismo de abajo.

---

## FASE 1 — Scaffolding

**Qué debe estar listo antes**: nada — es el punto de partida.

**Archivos**

- `pom.xml` (raíz del repo)
  Parent `spring-boot-starter-parent`. Dependencias: `spring-boot-starter`,
  `spring-boot-starter-amqp`, `com.google.firebase:firebase-admin`
  (versión explícita, última estable — no usar rango `LATEST`),
  `org.projectlombok:lombok`, `spring-boot-starter-test` (scope test),
  `org.mockito:mockito-core` (scope test), y
  `com.fasterxml.jackson.core:jackson-databind` (ver "Convenciones
  fijadas" arriba). Plugin `spring-boot-maven-plugin` (genera el fat jar
  que usa el `Dockerfile` de FASE 7).

- `src/main/java/com/mtn/eventos/EventosApplication.java`
  `@SpringBootApplication` con `main(String[] args)` que arranca con
  `new SpringApplicationBuilder(EventosApplication.class).web(WebApplicationType.NONE).run(args)`.

- Paquetes vacíos (se llenan en fases siguientes, se dejan declarados acá
  para fijar la estructura de una vez):
  - `src/main/java/com/mtn/eventos/config/`
  - `src/main/java/com/mtn/eventos/event/`
  - `src/main/java/com/mtn/eventos/publisher/`
  - `src/main/java/com/mtn/eventos/cache/`
  - `src/main/java/com/mtn/eventos/listener/`
  - `src/test/java/com/mtn/eventos/` (misma forma que `main`, espejada)

**Qué queda disponible al terminarla**: un proyecto Maven que compila
(`mvn -q clean verify`) y arranca sin abrir ningún puerto HTTP, con la
estructura de paquetes lista para que las cinco fases siguientes escriban
código sin tener que crear directorios nuevos.

---

## FASE 2 — Configuración

**Qué debe estar listo antes**: FASE 1 completa (pom con las dependencias
de Firebase Admin y AMQP ya declaradas, paquete `config/` existente).

**Archivos**

- `src/main/java/com/mtn/eventos/config/FirebaseConfig.java`
  Dos `@Bean`: `FirebaseApp` (lee `FIREBASE_PROJECT_ID`/
  `FIREBASE_SERVICE_ACCOUNT_JSON` vía `application.yml`, decodifica el
  Base64, construye `GoogleCredentials.fromStream(...)`, arma
  `FirebaseOptions` con esas credenciales + `projectId` explícito, con
  guarda `FirebaseApp.getApps().isEmpty()` para no reinicializar en
  contextos de test cacheados) y `Firestore`
  (`FirestoreClient.getFirestore(app)`).

- `src/main/java/com/mtn/eventos/config/RabbitMqConfig.java`
  Tres `@Bean Queue` — una por cola del contrato (`CONSTITUTION.md` §4):
  `ranking_changed`, `challenge_ended`, `streak_broken`, las tres
  `durable(true)`. Un `@Bean Jackson2JsonMessageConverter`, seteado como
  `messageConverter` del `RabbitTemplate` autoconfigurado por Spring Boot,
  para que serialice los DTOs de FASE 3 a JSON camelCase sin
  configuración adicional (nombres de campo Java ya coinciden con el
  contrato). Sin exchange propio: se publica contra el exchange por
  defecto (`""`) con `routingKey` = nombre de cola
  (`specs/002-event-publisher/spec.md` §2).

- `src/main/resources/application.yml`
  ```yaml
  spring:
    rabbitmq:
      host: ${RABBITMQ_HOST}
      port: ${RABBITMQ_PORT}
      username: ${RABBITMQ_USER}
      password: ${RABBITMQ_PASS}
      publisher-confirm-type: correlated
      publisher-returns: true
  firebase:
    project-id: ${FIREBASE_PROJECT_ID}
    service-account-json: ${FIREBASE_SERVICE_ACCOUNT_JSON}
  logging:
    level:
      com.mtn.eventos: INFO
  ```
  Nada hardcodeado (`CONSTITUTION.md` §6/§8): todo sale de las seis
  variables de entorno ya fijadas en la constitución. `logging.level` en
  `INFO` porque tanto `EventPublisher` como los listeners loguean sus
  casos de éxito/detección en ese nivel por defecto
  (`specs/002-event-publisher/spec.md` §2.1,
  `specs/004-listeners/spec.md` §2.7/§3.7/§4.8).

**Qué queda disponible al terminarla**: los beans `Firestore` y
`RabbitTemplate` (con `Jackson2JsonMessageConverter` ya cableado)
disponibles para inyección; las tres colas declaradas y durables en
RabbitMQ apenas la app arranca.

---

## FASE 3 — DTOs de evento

**Qué debe estar listo antes**: FASE 1 completa (pom con Lombok, paquete
`event/` existente). **No depende de FASE 2** — son POJOs sin
dependencias de Spring/Firebase/Rabbit.

**Archivos**

- `src/main/java/com/mtn/eventos/event/RankingEntry.java`
  `@Value` de Lombok (inmutable): `String userId`, `int rank`. Elemento
  de `previousRanking`/`newRanking`.

- `src/main/java/com/mtn/eventos/event/RankingChangedEvent.java`
  Campos exactos del contrato (`CONSTITUTION.md` §4): `eventType`
  (`String`, fijo `"ranking_changed"` vía `@Builder.Default`), `groupId`
  (`String`), `previousRanking` (`List<RankingEntry>`), `newRanking`
  (`List<RankingEntry>`), `timestamp` (`String` — ver justificación
  arriba).

- `src/main/java/com/mtn/eventos/event/ChallengeEndedEvent.java`
  `eventType` (fijo `"challenge_ended"`), `groupId`, `challengeId`,
  `timestamp` (`String`).

- `src/main/java/com/mtn/eventos/event/StreakBrokenEvent.java`
  `eventType` (fijo `"streak_broken"`), `userId`, `groupId`, `timestamp`
  (`String`).

Los tres con Lombok `@Value @Builder` (inmutables, sin setters,
`equals`/`hashCode`/`toString` generados). Ningún campo extra fuera de los
listados en el contrato (`CONSTITUTION.md` §4) — esto es lo que garantiza,
en conjunto con `specs/002-event-publisher/spec.md` §7, que el JSON
publicado no lleve campos de más ni de menos.

**Qué queda disponible al terminarla**: los tres DTOs completos, con su
forma exacta comprobada contra el contrato en tests de serialización
propios de esta fase — listos para que FASE 4 los reciba por parámetro y
FASE 6 los construya.

---

## FASE 4 — Publisher

**Qué debe estar listo antes**: FASE 2 (bean `RabbitTemplate` con el
`Jackson2JsonMessageConverter` ya seteado) **y** FASE 3 (los tres DTOs)
completas — `EventPublisher` recibe los DTOs por parámetro tipado en sus
tres métodos públicos.

**Archivos**

- `src/main/java/com/mtn/eventos/publisher/EventPublisher.java`
  Según `specs/002-event-publisher/spec.md` completa: tres métodos
  públicos (`publishRankingChanged`, `publishChallengeEnded`,
  `publishStreakBroken`, §2), un método privado común con retry manual
  (3 intentos, backoff 500ms/1000ms, §3), que nunca propaga una excepción
  hacia el caller (§4), descarta sin persistir al agotar reintentos con
  log `ERROR` sin stack trace (§5/§6), y reenvía la misma referencia del
  DTO recibido sin copiarla ni envolverla (§7).

**Qué queda disponible al terminarla**: `EventPublisher` listo para ser
inyectado en los listeners de FASE 6 — la única clase del servicio que
toca `RabbitTemplate`.

---

## FASE 5 — Caches

**Qué debe estar listo antes**: solo FASE 1 (paquete `cache/` existente).
**No depende de FASE 2, FASE 3 ni FASE 4** — son POJOs puros, sin
dependencia de Firestore, Spring ni de los DTOs de evento
(`specs/003-estado-previo/spec.md` §1).

**Archivos**

- `src/main/java/com/mtn/eventos/cache/GroupRankingCache.java`
  `ConcurrentHashMap<String, ConcurrentHashMap<String, Integer>>`
  (`groupId → userId → rank`). Expone `snapshot(groupId)` (copia
  defensiva inmutable, vacía si no existe), `put(groupId, userId, rank)`
  (con `computeIfAbsent` atómico), `remove(groupId, userId)` (con
  `computeIfPresent` que poda el mapa interno si queda vacío) —
  `specs/003-estado-previo/spec.md` §2.

- `src/main/java/com/mtn/eventos/cache/ChallengeStatusCache.java`
  `ConcurrentHashMap<String, String>` (`"groupId/challengeId" → status`).
  Expone `keyOf(groupId, challengeId)` (estático), `get(key)` (`null` si
  no existe), `put(key, status)`, `remove(key)` —
  `specs/003-estado-previo/spec.md` §3.

- `src/main/java/com/mtn/eventos/cache/StreakCache.java`
  `ConcurrentHashMap<String, Integer>` (`userId → streakDays`). Expone
  `get(userId)` (`null` si no existe), `put(userId, streakDays)`,
  `remove(userId)` — `specs/003-estado-previo/spec.md` §4.

**Qué queda disponible al terminarla**: las tres caches, thread-safe y con
copias defensivas donde corresponde, listas para ser inyectadas en los
listeners de FASE 6.

---

## FASE 6 — Listeners

**Qué debe estar listo antes**: FASE 2 (bean `Firestore`), FASE 4
(`EventPublisher`) y FASE 5 (las tres caches) completas — es la fase que
converge todo lo anterior. Indirectamente también requiere FASE 3 (los
DTOs), ya satisfecho por ser precondición de FASE 4.

**Archivos**

- `src/main/java/com/mtn/eventos/listener/RankingChangedListener.java`
  Según `specs/004-listeners/spec.md` §2: `register(Firestore db)` sobre
  `collectionGroup("members")`, extracción de `groupId` por path,
  agrupación por `groupId` dentro de cada callback, un evento por grupo
  con ranking completo.

- `src/main/java/com/mtn/eventos/listener/ChallengeEndedListener.java`
  Según `specs/004-listeners/spec.md` §3: `register(Firestore db)` sobre
  `collectionGroup("challenges")`, transición exacta `active → closed`.

- `src/main/java/com/mtn/eventos/listener/StreakBrokenListener.java`
  Según `specs/004-listeners/spec.md` §4: `register(Firestore db)` sobre
  `collection("users")`, fan-out por `groupIds[]` con un único
  `Instant.now()` compartido por evento de racha rota.

- `src/main/java/com/mtn/eventos/listener/FirestoreListenerRegistrar.java`
  Según `specs/004-listeners/spec.md` §5.1/§5.2: `@Component` que
  registra los tres listeners en `ApplicationReadyEvent` y los da de baja
  en `@PreDestroy`, con aislamiento de fallos entre las tres bajas.

**Qué queda disponible al terminarla**: el servicio funcionalmente
completo — arranca, se suscribe a las tres colecciones/collection groups,
repuebla las tres caches sin publicar nada en el arranque
(`spec.md` §2.2), detecta transiciones reales y publica los eventos
correspondientes a través de `EventPublisher`.

---

## FASE 7 — Deploy

**Qué debe estar listo antes**: FASES 1–6 completas **y** el servicio
corrido a mano contra un proyecto Firestore real (o emulado) y un
RabbitMQ real, confirmando que levanta, se suscribe a las tres
colecciones y no publica nada al arrancar con datos preexistentes
(verificación manual de `spec.md` §2.2).

**Archivos**

- `Dockerfile` (raíz del repo)
  Multi-stage: `build` con `maven:3.9-eclipse-temurin-21` que corre
  `mvn -q -DskipTests clean package` y produce el fat jar (plugin de
  FASE 1); stage final `eclipse-temurin:21-jre-alpine`, copia solo el
  jar, usuario no-root, `ENTRYPOINT ["java", "-jar", "app.jar"]`. Sin
  `docker-compose` (`CONSTITUTION.md` §9).

- `.dockerignore` (raíz del repo)
  `target/`, `.git/`, `*.md` salvo excepción explícita para incluir el
  README dentro de la imagen si se decide.

- `.env.example` (raíz del repo)
  Las seis variables de `CONSTITUTION.md` §8, sin valores reales:
  ```
  FIREBASE_PROJECT_ID=
  FIREBASE_SERVICE_ACCOUNT_JSON=
  RABBITMQ_HOST=
  RABBITMQ_PORT=
  RABBITMQ_USER=
  RABBITMQ_PASS=
  ```

- `README.md` (raíz del repo)
  Qué es el servicio (headless, remite a `CONSTITUTION.md`/las specs para
  el detalle), cómo correrlo local (`mvn spring-boot:run` con las env
  vars seteadas), cómo buildear/correr con Docker, y aclaración explícita
  de que no expone ningún puerto HTTP de aplicación.

**Qué queda disponible al terminarla**: una imagen Docker deployable en
Railway, reproduciendo con las seis variables de entorno el mismo
comportamiento ya verificado a mano en la precondición de esta fase.

---

## Qué se puede hacer en paralelo

| Fases | ¿Paralelizables entre sí? | Por qué |
|---|---|---|
| FASE 2, FASE 3, FASE 5 | **Sí, las tres entre sí** | Las tres dependen únicamente de FASE 1 (estructura de paquetes) y no se tocan entre ellas: `RabbitMqConfig`/`FirebaseConfig` no conocen los DTOs ni las caches, los DTOs son POJOs sin dependencia de configuración ni de caches, y las caches (`specs/003-estado-previo/spec.md` §1) son POJOs sin dependencia de Firestore, Spring ni de los DTOs. |
| FASE 4 | **Paralelizable con FASE 5, no con FASE 2/FASE 3** | Necesita FASE 2 (RabbitTemplate) y FASE 3 (DTOs) terminadas para empezar, pero no depende de FASE 5 en absoluto — puede escribirse y testearse mientras las caches todavía están en curso. |
| FASE 6 | **No paralelizable con ninguna otra** | Es el punto de convergencia: necesita FASE 2, FASE 4 y FASE 5 completas (y transitivamente FASE 3). No puede empezar hasta que las tres ramas anteriores terminaron. |
| FASE 7 | **No paralelizable** | Depende de que FASE 1–6 estén completas *y* verificadas a mano en conjunto — no tiene sentido escribir el `Dockerfile` de una imagen que reproduce un comportamiento que todavía no se probó de punta a punta. |
| FASE 1 | **Nunca paralelizable** | Es la única precondición de todo lo demás; no hay nada que hacer antes ni junto a ella. |

En equipo, el camino más corto es: una persona arranca FASE 1 sola: al
terminar, hasta tres personas pueden tomar FASE 2, FASE 3 y FASE 5 en
simultáneo; apenas FASE 2 y FASE 3 cierran (sin esperar a FASE 5), esa
misma persona (o una cuarta) sigue con FASE 4; recién cuando FASE 4 y
FASE 5 están las dos completas arranca FASE 6, y FASE 7 al final.

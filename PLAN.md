# Plan de implementación — Módulo de Notificaciones

---

## Grafo de dependencias entre fases

```
FASE 1
  ├── FASE 2 ──┬── FASE 4 ──┐
  │            └── FASE 5 ──┤── FASE 6 ── FASE 7
  └── FASE 3 ───────────────┘
```

**Fases que se pueden hacer en paralelo:**

| Ejecutar en paralelo | Condición |
|---|---|
| FASE 2 y FASE 3 | Después de terminar FASE 1 |
| FASE 4 y FASE 5 | Después de terminar FASE 2 (FASE 3 puede aún estar en curso) |

**Fases estrictamente secuenciales:**

- FASE 1 → todo lo demás (crea el proyecto)
- FASE 6 → necesita FASES 3, 4 y 5 completas
- FASE 7 → necesita FASE 6 completa (el binario tiene que existir)

---

## Paquete raíz y estructura de paquetes

```
com.antiprocrastinacion.notificaciones          ← raíz (solo NotificacionesApplication)
├── config/                                     ← FirebaseConfig, RabbitMQConfig
├── consumer/                                   ← los tres consumidores
├── event/
│   └── model/                                  ← POJOs de eventos entrantes
├── repository/                                 ← FirestoreReadRepository
└── service/                                    ← FcmNotificationService
```

---

## Decisiones transversales

### Tipo para `timestamp` en los DTOs: `String`

Usar `String`. Motivo:
- Ningún consumidor usa `timestamp` para ninguna decisión de negocio; solo
  llega en el payload por contrato.
- Jackson deserializa cualquier valor de cadena a `String` sin configuración.
- Usar `Instant` requiere `JavaTimeModule` (`jackson-datatype-jsr310`).
  Aunque Spring Boot lo incluye en su BOM, registrarlo exige configuración
  explícita o un `@JsonFormat`/`@JsonDeserialize` por campo. El usuario pidió
  "sin módulos extra": `String` no necesita ninguno.

### Campos desconocidos en el payload

Configurar globalmente en `application.yml`:

```yaml
spring:
  jackson:
    deserialization:
      fail-on-unknown-properties: false
```

Esta propiedad actúa sobre el `ObjectMapper` auto-configurado que Spring Boot
expone como bean. Los consumidores inyectan ese mismo bean y llaman
`objectMapper.readValue()`, por lo que la configuración se aplica sin tocar
ninguna clase. Si la alternativa fuera `@JsonIgnoreProperties(ignoreUnknown=true)`
en cada POJO, habría que recordarlo en cada clase nueva; la configuración
global es DRY y resistente al olvido.

---

## FASE 1 — Scaffolding

**Precondición:** ninguna.

**Qué queda disponible:** proyecto Maven compilable (sin lógica), estructura
de paquetes lista para recibir código.

### Archivos

```
pom.xml
src/main/java/com/antiprocrastinacion/notificaciones/
    NotificacionesApplication.java
src/main/resources/
    application.yml          (vacío o con placeholder, se completa en FASE 2)
```

### `pom.xml` — dependencias

```xml
<parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>3.2.5</version>
</parent>

<properties>
    <java.version>17</java.version>
</properties>

<dependencies>
    <!-- Spring Boot sin servidor web -->
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter</artifactId>
    </dependency>

    <!-- RabbitMQ / Spring AMQP (incluye Jackson transitivamente) -->
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-amqp</artifactId>
    </dependency>

    <!-- Firebase Admin SDK — FCM + Firestore -->
    <dependency>
        <groupId>com.google.firebase</groupId>
        <artifactId>firebase-admin</artifactId>
        <version>9.2.0</version>
    </dependency>

    <!-- Lombok -->
    <dependency>
        <groupId>org.projectlombok</groupId>
        <artifactId>lombok</artifactId>
        <optional>true</optional>
    </dependency>
</dependencies>
```

No se agrega `spring-boot-starter-web` ni `spring-boot-starter-webflux`. Sin
ninguno de los dos en el classpath, Spring Boot determina automáticamente
`WebApplicationType.NONE` y no intenta levantar un servidor HTTP. Se confirma
explícitamente en `application.yml` (ver FASE 2).

### `NotificacionesApplication.java`

```java
package com.antiprocrastinacion.notificaciones;

@SpringBootApplication
public class NotificacionesApplication {
    public static void main(String[] args) {
        SpringApplication.run(NotificacionesApplication.class, args);
    }
}
```

La app es headless. Spring AMQP crea hilos no-daemon que mantienen la JVM
viva mientras escucha las colas; no se necesita ningún `Thread.sleep` ni
bucle manual.

---

## FASE 2 — Configuración

**Precondición:** FASE 1 completa.

**Qué queda disponible:** beans de `Firestore` y `FirebaseApp` en el contexto
Spring; tres colas durables declaradas; `ObjectMapper` con ACK manual
configurado; todas las variables de entorno resueltas vía `application.yml`.

### Archivos

```
src/main/resources/application.yml
src/main/java/com/antiprocrastinacion/notificaciones/config/
    FirebaseConfig.java
    RabbitMQConfig.java
```

### `application.yml`

```yaml
spring:
  main:
    web-application-type: none

  rabbitmq:
    host: ${RABBITMQ_HOST}
    port: ${RABBITMQ_PORT}
    username: ${RABBITMQ_USER}
    password: ${RABBITMQ_PASS}

  jackson:
    deserialization:
      fail-on-unknown-properties: false

firebase:
  project-id: ${FIREBASE_PROJECT_ID}
  service-account-json: ${FIREBASE_SERVICE_ACCOUNT_JSON}
```

Todos los valores sensibles vienen de variables de entorno. Ningún valor está
hardcodeado. `web-application-type: none` es explícito aunque Spring Boot lo
inferiría solo.

### `FirebaseConfig.java`

```java
@Configuration
public class FirebaseConfig {

    @Value("${firebase.project-id}")
    private String projectId;

    @Value("${firebase.service-account-json}")
    private String serviceAccountJsonBase64;

    @Bean
    public FirebaseApp firebaseApp() throws IOException {
        byte[] decoded = Base64.getDecoder().decode(serviceAccountJsonBase64);
        InputStream credentialsStream = new ByteArrayInputStream(decoded);
        FirebaseOptions options = FirebaseOptions.builder()
            .setCredentials(GoogleCredentials.fromStream(credentialsStream))
            .setProjectId(projectId)
            .build();
        if (FirebaseApp.getApps().isEmpty()) {
            return FirebaseApp.initializeApp(options);
        }
        return FirebaseApp.getInstance();
    }

    @Bean
    public Firestore firestore(FirebaseApp firebaseApp) {
        return FirestoreClient.getFirestore(firebaseApp);
    }
}
```

`FirebaseApp.getApps().isEmpty()` evita `IllegalStateException` si el
contexto Spring se inicializa más de una vez (p. ej. en tests). `Firestore` se
expone como bean para inyectarlo en `FirestoreReadRepository` con
`@RequiredArgsConstructor`.

`FirebaseMessaging` no se expone como bean porque `FcmNotificationService` lo
accede vía `FirebaseMessaging.getInstance()` (estático). Esa llamada requiere
que `FirebaseApp` esté inicializado, lo cual garantiza el bean `firebaseApp`
por el orden de resolución de dependencias de Spring.

### `RabbitMQConfig.java`

```java
@Configuration
public class RabbitMQConfig {

    @Bean
    public Queue rankingChangedQueue() {
        return QueueBuilder.durable("ranking_changed").build();
    }

    @Bean
    public Queue challengeEndedQueue() {
        return QueueBuilder.durable("challenge_ended").build();
    }

    @Bean
    public Queue streakBrokenQueue() {
        return QueueBuilder.durable("streak_broken").build();
    }

    @Bean
    public Jackson2JsonMessageConverter messageConverter() {
        return new Jackson2JsonMessageConverter();
    }

    @Bean
    public SimpleRabbitListenerContainerFactory rabbitListenerContainerFactory(
            ConnectionFactory connectionFactory,
            Jackson2JsonMessageConverter converter) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        factory.setConnectionFactory(connectionFactory);
        factory.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        factory.setMessageConverter(converter);
        return factory;
    }
}
```

Las tres colas son durables (sobreviven reinicios del broker). Los mensajes
son persistentes por el contrato de CONSTITUTION §4.

`Jackson2JsonMessageConverter` con parámetro `String` en el listener: cuando
el tipo del primer parámetro del método consumidor es `String`, el converter
devuelve el cuerpo del mensaje como string crudo sin parsear. Esto permite que
cada consumidor llame a `objectMapper.readValue()` dentro de su propio
try-catch para capturar errores de deserialización y decidir NACK.

---

## FASE 3 — DTOs de evento

**Precondición:** FASE 1 completa. **Puede hacerse en paralelo con FASE 2.**

**Qué queda disponible:** los cuatro POJOs de eventos listos para ser usados
por consumidores y compilados sin errores.

### Archivos

```
src/main/java/com/antiprocrastinacion/notificaciones/event/model/
    RankingChangedEvent.java
    RankEntry.java
    ChallengeEndedEvent.java
    StreakBrokenEvent.java
```

### Estructura de cada POJO

Todos usan `@Data @NoArgsConstructor` de Lombok. `@Data` genera getters,
setters, `equals`, `hashCode` y `toString`. `@NoArgsConstructor` es
obligatorio para que Jackson pueda instanciar el objeto durante la
deserialización.

`timestamp` es `String` en todos los DTOs (ver decisión transversal).

```java
// RankingChangedEvent.java
@Data @NoArgsConstructor
public class RankingChangedEvent {
    private String eventType;
    private String groupId;
    private List<RankEntry> previousRanking;
    private List<RankEntry> newRanking;
    private String timestamp;
}

// RankEntry.java  — elemento de previousRanking / newRanking
@Data @NoArgsConstructor
public class RankEntry {
    private String userId;
    private int rank;
}

// ChallengeEndedEvent.java
@Data @NoArgsConstructor
public class ChallengeEndedEvent {
    private String eventType;
    private String groupId;
    private String challengeId;
    private String timestamp;
}

// StreakBrokenEvent.java
@Data @NoArgsConstructor
public class StreakBrokenEvent {
    private String eventType;
    private String userId;
    private String groupId;
    private String timestamp;
}
```

`RankEntry` es una clase propia (no anidada) porque `RankingChangedConsumer`
la usa directamente en la lógica de stream. Anidarla en `RankingChangedEvent`
complicaría las referencias sin ningún beneficio.

---

## FASE 4 — Capa de lectura (FirestoreReadRepository)

**Precondición:** FASE 2 completa (necesita el bean `Firestore`).
**Puede hacerse en paralelo con FASE 5.**

**Qué queda disponible:** acceso a Firestore encapsulado; los consumidores
pueden resolver tokens y ganadores sin tocar el SDK directamente.

### Archivos

```
src/main/java/com/antiprocrastinacion/notificaciones/repository/
    FirestoreReadRepository.java
```

Implementar exactamente según `SPEC_FirestoreReadRepository.md`. Puntos clave:

- Inyecta `Firestore` por constructor (`@RequiredArgsConstructor`).
- Rutas exactas: `/users/{userId}` campo `fcmToken`; `/groups/{groupId}/challenges/{challengeId}` campo `winner`.
- `Optional.empty()` para dato ausente (documento inexistente, campo ausente,
  valor null/vacío/blanco).
- `RuntimeException` (wrapping la causa) para fallas de `ApiFuture.get()`.
- Logs WARN por ausencia (los tres casos diferenciados); sin log en éxito ni
  al lanzar excepción.
- Nunca llama a `set()`, `update()`, `delete()`, `batch()` ni `transaction()`.

---

## FASE 5 — Capa de envío (FcmNotificationService)

**Precondición:** FASE 2 completa (necesita `FirebaseApp` inicializado para que
`FirebaseMessaging.getInstance()` funcione). **Puede hacerse en paralelo con
FASE 4.**

**Qué queda disponible:** envío a FCM encapsulado; los consumidores pueden
delegar el envío con la garantía de que nunca lanza excepción.

### Archivos

```
src/main/java/com/antiprocrastinacion/notificaciones/service/
    FcmNotificationService.java
```

Implementar exactamente según `SPEC_FcmNotificationService.md`. Puntos clave:

- Firma: `boolean send(String fcmToken, String title, String body)`.
- Construye `Message` con `Notification` (title, body) y `setToken`.
- Retorna `true` en éxito; `false` en cualquier error; nunca propaga.
- Logs: WARN para `UNREGISTERED`, `INVALID_ARGUMENT`, errores de red/cuota;
  ERROR para cualquier otro inesperado.
- Siempre `ex.getMessage()`, nunca `ex` como argumento final al logger.
- No loguea el caso exitoso (el consumidor es quien loguea `result=SENT`).

---

## FASE 6 — Consumidores

**Precondición:** FASES 3, 4 y 5 completas.

**Qué queda disponible:** servicio funcional end-to-end. Al arrancar, los tres
consumidores escuchan sus colas y procesan mensajes.

### Archivos

```
src/main/java/com/antiprocrastinacion/notificaciones/consumer/
    RankingChangedConsumer.java
    ChallengeEndedConsumer.java
    StreakBrokenConsumer.java
```

Implementar exactamente según `SPEC_Consumers.md`. Puntos clave por consumidor:

**Los tres comparten:**
- Inyectan `FirestoreReadRepository`, `FcmNotificationService`, `ObjectMapper`.
- Firma del método: `(String payload, Channel channel, @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException`.
- Deserializan `payload` manualmente con `objectMapper.readValue()` en
  try-catch propio (para poder hacer NACK en caso de error).
- Validan campos obligatorios después de deserializar.
- ACK una sola vez al final del método; NACK con `requeue=false` en los casos
  de error de infraestructura o payload inválido.
- Logs per-usuario en formato exacto de CONSTITUTION §8: `FCM userId={} groupId={} event={} result={}`.

**RankingChangedConsumer** — cola `ranking_changed`:
- Construye mapa `userId → rankAnterior` desde `previousRanking`.
- Si `previousRanking` llega vacía (`[]`): WARN + ACK sin notificar.
- Si `previousRanking` llega null: campo obligatorio ausente → NACK.
- Usuario en `newRanking` pero ausente en `previousRanking` (nuevo miembro):
  saltar sin log.
- Notificar solo a quienes tienen `rankNuevo > rankAnterior`.
- Si Firestore falla dentro del loop: NACK inmediato + return (detiene el
  loop; no procesa destinatarios restantes).

**ChallengeEndedConsumer** — cola `challenge_ended`:
- Llama `getChallengeWinner(groupId, challengeId)` antes de `getFcmToken`.
- `Optional.empty()` del winner → WARN + ACK.
- `RuntimeException` en cualquiera de las dos llamadas a Firestore → NACK.

**StreakBrokenConsumer** — cola `streak_broken`:
- El destinatario es el `userId` del payload; no consulta Firestore para
  resolver destinatarios.
- Una sola llamada a `getFcmToken`; lógica directa.

---

## FASE 7 — Deploy

**Precondición:** FASE 6 completa.

**Qué queda disponible:** imagen Docker lista para Railway; `.env.example`
documenta las variables requeridas.

### Archivos

```
Dockerfile
.dockerignore
.env.example
```

### `Dockerfile`

```dockerfile
FROM maven:3.9-eclipse-temurin-17 AS builder
WORKDIR /app
COPY pom.xml .
RUN mvn dependency:go-offline -q
COPY src ./src
RUN mvn package -DskipTests -q

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=builder /app/target/*.jar app.jar
ENTRYPOINT ["java", "-jar", "app.jar"]
```

Build en dos etapas: la imagen final solo contiene el JRE y el JAR, sin
Maven ni fuentes. `dependency:go-offline` en una capa separada de `COPY src`
permite que Docker reutilice la capa de dependencias cuando solo cambia el
código fuente.

### `.dockerignore`

```
target/
.git/
*.md
.env
.env.*
```

### `.env.example`

```
FIREBASE_PROJECT_ID=
FIREBASE_SERVICE_ACCOUNT_JSON=
RABBITMQ_HOST=
RABBITMQ_PORT=5672
RABBITMQ_USER=
RABBITMQ_PASS=
```

Ningún valor real en este archivo. Solo documenta qué variables existen y
cuáles tienen un default razonable (`RABBITMQ_PORT=5672`).

---

## Resumen de archivos por fase

| Fase | Archivos creados |
|---|---|
| 1 | `pom.xml`, `NotificacionesApplication.java`, `application.yml` (vacío) |
| 2 | `application.yml` (completo), `FirebaseConfig.java`, `RabbitMQConfig.java` |
| 3 | `RankingChangedEvent.java`, `RankEntry.java`, `ChallengeEndedEvent.java`, `StreakBrokenEvent.java` |
| 4 | `FirestoreReadRepository.java` |
| 5 | `FcmNotificationService.java` |
| 6 | `RankingChangedConsumer.java`, `ChallengeEndedConsumer.java`, `StreakBrokenConsumer.java` |
| 7 | `Dockerfile`, `.dockerignore`, `.env.example` |

**Total: 15 archivos.**

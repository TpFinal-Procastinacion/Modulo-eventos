# Backlog — Módulo de Notificaciones

---

## TASK-N001 · Fase 1 · pom.xml

**Archivos**
```
pom.xml
```

**Criterio de done**
`mvn dependency:tree` muestra `firebase-admin:9.2.0`,
`spring-boot-starter-amqp`, `lombok`, `spring-boot-starter-test`; `mvn
compile` termina con BUILD SUCCESS; ninguna dependencia del classpath
principal contiene `spring-boot-starter-web` ni `spring-boot-starter-webflux`.

**Dependencias:** ninguna.

---

## TASK-N002 · Fase 1 · NotificacionesApplication + application.yml inicial

**Archivos**
```
src/main/java/com/antiprocrastinacion/notificaciones/NotificacionesApplication.java
src/main/resources/application.yml
```

**Criterio de done**
`NotificacionesApplication` tiene `@SpringBootApplication` y no importa
ningún símbolo de `org.springframework.web.*` ni `jakarta.servlet.*`;
`application.yml` contiene `spring.main.web-application-type: none`; `mvn
package -DskipTests` genera un JAR ejecutable.

**Dependencias:** TASK-N001.

---

## TASK-N003 · Fase 2 · application.yml completo

**Archivos**
```
src/main/resources/application.yml   (modificar)
```

**Criterio de done**
El archivo contiene propiedades para las seis variables de CONSTITUTION §10
(`FIREBASE_PROJECT_ID`, `FIREBASE_SERVICE_ACCOUNT_JSON`, `RABBITMQ_HOST`,
`RABBITMQ_PORT`, `RABBITMQ_USER`, `RABBITMQ_PASS`), todas resueltas con
`${VAR}` de entorno; `spring.jackson.deserialization.fail-on-unknown-properties:
false` está presente; ningún valor sensible está hardcodeado en el archivo;
`mvn compile` pasa sin advertencias de propiedades desconocidas.

**Dependencias:** TASK-N002.

---

## TASK-N004 · Fase 2 · FirebaseConfig

**Archivos**
```
src/main/java/com/antiprocrastinacion/notificaciones/config/FirebaseConfig.java
src/test/java/com/antiprocrastinacion/notificaciones/config/FirebaseConfigTest.java
```

**Criterio de done**
- Dado un service account JSON mínimo válido codificado en base64 como
  propiedad de test (`firebase.service-account-json`), el bean `Firestore`
  no es null y `FirebaseApp.getApps()` tiene exactamente un elemento.
- Llamar al método `firebaseApp()` dos veces sobre el mismo contexto no
  lanza `IllegalStateException`; la segunda invocación devuelve la instancia
  ya existente.
- El bean `Firestore` se construye pasando el `FirebaseApp` como argumento
  (no llama a la sobrecarga sin parámetros que usaría el app por defecto
  implícitamente).

**Dependencias:** TASK-N003.

---

## TASK-N005 · Fase 2 · RabbitMQConfig

**Archivos**
```
src/main/java/com/antiprocrastinacion/notificaciones/config/RabbitMQConfig.java
src/test/java/com/antiprocrastinacion/notificaciones/config/RabbitMQConfigTest.java
```

**Criterio de done**
- Los tres beans `Queue` tienen `isDurable() == true` y nombres exactamente
  `ranking_changed`, `challenge_ended`, `streak_broken` (verificado con
  `queue.getName()` e `queue.isDurable()`).
- El `SimpleRabbitListenerContainerFactory` está configurado con
  `AcknowledgeMode.MANUAL` (verificado instanciando la factory con un
  `ConnectionFactory` mock y comprobando `factory.getAcknowledgeMode()`).
- El bean `Jackson2JsonMessageConverter` existe en el contexto y es el
  conversor asignado a la factory.

**Dependencias:** TASK-N003.

---

## TASK-N006 · Fase 3 · DTOs de eventos

**Archivos**
```
src/main/java/com/antiprocrastinacion/notificaciones/event/model/RankingChangedEvent.java
src/main/java/com/antiprocrastinacion/notificaciones/event/model/RankEntry.java
src/main/java/com/antiprocrastinacion/notificaciones/event/model/ChallengeEndedEvent.java
src/main/java/com/antiprocrastinacion/notificaciones/event/model/StreakBrokenEvent.java
src/test/java/com/antiprocrastinacion/notificaciones/event/model/EventDeserializationTest.java
```

**Criterio de done**
- Un JSON de `ranking_changed` con un campo extra desconocido (`"extraField":
  "x"`) se deserializa con `objectMapper.readValue()` sin lanzar excepción.
- `previousRanking` y `newRanking` se mapean a `List<RankEntry>` con los
  valores correctos de `userId` y `rank`; un `previousRanking: []` produce
  lista vacía, no null.
- El campo `timestamp` se mapea a `String` con el valor ISO-8601 original sin
  transformaciones.
- Un JSON de `challenge_ended` y uno de `streak_broken` se deserializan
  correctamente con sus respectivos campos.
- Todos los POJOs tienen `@Data` y `@NoArgsConstructor` (verificado por
  `mvn compile` sin errores de Lombok y por la instanciación sin argumentos
  en los tests).

**Dependencias:** TASK-N001.

---

## TASK-N007 · Fase 4 · FirestoreReadRepository

**Archivos**
```
src/main/java/com/antiprocrastinacion/notificaciones/repository/FirestoreReadRepository.java
src/test/java/com/antiprocrastinacion/notificaciones/repository/FirestoreReadRepositoryTest.java
```

**Criterio de done**

`getFcmToken`:
- Devuelve `Optional.empty()` cuando el `DocumentSnapshot` mockeado tiene
  `exists() == false` (documento inexistente).
- Devuelve `Optional.empty()` cuando el documento existe pero
  `doc.contains("fcmToken") == false` (campo ausente).
- Devuelve `Optional.empty()` cuando el campo existe pero su valor es `"  "`
  (solo blancos).
- Devuelve `Optional.of("token-real")` cuando `doc.getString("fcmToken")`
  devuelve `"token-real"`.
- Propaga `RuntimeException` (no devuelve `Optional.empty()`) cuando
  `ApiFuture.get()` lanza `ExecutionException`; el mensaje de la excepción
  propagada incluye el `userId`.

`getChallengeWinner`:
- Devuelve `Optional.empty()` en los tres casos de ausencia: documento
  inexistente, campo `winner` ausente, campo en blanco.
- Devuelve `Optional.of(winnerId)` cuando `doc.getString("winner")` devuelve
  un valor válido.
- Propaga `RuntimeException` cuando `ApiFuture.get()` lanza
  `ExecutionException`; el mensaje incluye `groupId` y `challengeId`.

General:
- Ninguna llamada en los tests activa `set()`, `update()`, `delete()` ni
  `batch()` sobre el mock de Firestore (los mocks de esos métodos no se
  invocan nunca).

**Dependencias:** TASK-N004.

---

## TASK-N008 · Fase 5 · FcmNotificationService

**Archivos**
```
src/main/java/com/antiprocrastinacion/notificaciones/service/FcmNotificationService.java
src/test/java/com/antiprocrastinacion/notificaciones/service/FcmNotificationServiceTest.java
```

**Criterio de done**
- `send` devuelve `true` cuando `FirebaseMessaging.send()` (mockeado) no lanza
  excepción.
- `send` devuelve `false` y no lanza excepción cuando `FirebaseMessaging.send()`
  lanza `FirebaseMessagingException` con código `UNREGISTERED`.
- `send` devuelve `false` y no lanza excepción cuando el código es
  `INVALID_ARGUMENT`.
- `send` devuelve `false` y no lanza excepción cuando el código es
  `QUOTA_EXCEEDED` o `UNAVAILABLE`.
- `send` devuelve `false` y no lanza excepción cuando se lanza una
  `RuntimeException` inesperada (p. ej. `NullPointerException`).
- En los cuatro casos de error, el valor de retorno es `false` sin importar
  el tipo de excepción: ningún caso lanza ni propaga.
- El `Message` construido internamente contiene exactamente el `fcmToken`
  pasado como argumento, el `title` y el `body`; no tiene data payload
  adicional (verificable inspeccionando el argumento capturado por el mock de
  `FirebaseMessaging`).

**Dependencias:** TASK-N004.

---

## TASK-N009 · Fase 6 · RankingChangedConsumer

**Archivos**
```
src/main/java/com/antiprocrastinacion/notificaciones/consumer/RankingChangedConsumer.java
src/test/java/com/antiprocrastinacion/notificaciones/consumer/RankingChangedConsumerTest.java
```

**Criterio de done**
- Con `previousRanking=[{uid1,rank:1},{uid2,rank:2}]` y
  `newRanking=[{uid1,rank:2},{uid2,rank:1}]`, `fcmService.send()` se invoca
  exactamente una vez y el argumento `fcmToken` es el token del `uid1`
  (verificado con `verify(fcmService, times(1)).send(tokenDeUid1, ...)`).
- Con `previousRanking=[]`, se invoca `basicAck(tag, false)` sin haber
  llamado a `repository.getFcmToken()` ni a `fcmService.send()`.
- Un `userId` presente en `newRanking` pero ausente en `previousRanking`
  (nuevo miembro del grupo) no dispara ninguna llamada a `getFcmToken` ni a
  `send` para ese usuario.
- Cuando `getFcmToken` devuelve `Optional.empty()` para el único destinatario,
  se invoca `basicAck(tag, false)` (no `basicNack`).
- Cuando `fcmService.send()` devuelve `false`, se invoca `basicAck(tag,
  false)`.
- Cuando `getFcmToken` propaga `RuntimeException`, se invoca
  `basicNack(tag, false, false)` y no se invoca `basicAck`.
- Con payload JSON malformado (no parseable), se invoca
  `basicNack(tag, false, false)` y no se invoca `basicAck`.
- Con `previousRanking` null (campo ausente en el JSON), se invoca
  `basicNack(tag, false, false)`.

**Dependencias:** TASK-N005, TASK-N006, TASK-N007, TASK-N008.

---

## TASK-N010 · Fase 6 · ChallengeEndedConsumer

**Archivos**
```
src/main/java/com/antiprocrastinacion/notificaciones/consumer/ChallengeEndedConsumer.java
src/test/java/com/antiprocrastinacion/notificaciones/consumer/ChallengeEndedConsumerTest.java
```

**Criterio de done**
- Cuando `getChallengeWinner` devuelve `Optional.empty()`, se invoca
  `basicAck(tag, false)` sin haber llamado a `getFcmToken` ni a `send`.
- Cuando `getFcmToken` devuelve `Optional.empty()` (ganador sin token), se
  invoca `basicAck(tag, false)` sin haber llamado a `send`.
- Cuando `send` devuelve `true`, se invoca `basicAck(tag, false)` y el log
  contiene `result=SENT` con el `userId` del ganador y el `groupId`.
- Cuando `send` devuelve `false`, se invoca `basicAck(tag, false)` y el log
  contiene `result=SKIPPED_INVALID_TOKEN`.
- Cuando `getChallengeWinner` propaga `RuntimeException`, se invoca
  `basicNack(tag, false, false)` y no se invoca `basicAck`.
- Cuando `getFcmToken` propaga `RuntimeException`, se invoca
  `basicNack(tag, false, false)` y no se invoca `basicAck`.
- Con payload malformado, se invoca `basicNack(tag, false, false)`.

**Dependencias:** TASK-N005, TASK-N006, TASK-N007, TASK-N008.

---

## TASK-N011 · Fase 6 · StreakBrokenConsumer

**Archivos**
```
src/main/java/com/antiprocrastinacion/notificaciones/consumer/StreakBrokenConsumer.java
src/test/java/com/antiprocrastinacion/notificaciones/consumer/StreakBrokenConsumerTest.java
```

**Criterio de done**
- Cuando `getFcmToken` devuelve `Optional.empty()`, se invoca
  `basicAck(tag, false)` sin haber llamado a `send`.
- Cuando `send` devuelve `false`, se invoca `basicAck(tag, false)` y el log
  contiene `result=SKIPPED_INVALID_TOKEN` con el `userId` y `groupId`
  correctos.
- Cuando `send` devuelve `true`, se invoca `basicAck(tag, false)` y el log
  contiene exactamente `result=SENT`.
- Cuando `getFcmToken` propaga `RuntimeException`, se invoca
  `basicNack(tag, false, false)` y no se invoca `basicAck`.
- Con payload malformado, se invoca `basicNack(tag, false, false)`.
- Con `userId` null o vacío en el payload (campo presente pero en blanco),
  se invoca `basicNack(tag, false, false)`.

**Dependencias:** TASK-N005, TASK-N006, TASK-N007, TASK-N008.

---

## TASK-N012 · Fase 7 · Deploy

**Archivos**
```
Dockerfile
.dockerignore
.env.example
```

**Criterio de done**
- `docker build -t notificaciones .` termina con exit code 0 desde la raíz
  del repo (requiere Docker disponible).
- La imagen final no contiene el directorio `/root/.m2` ni fuentes Java
  (verificado con `docker run --rm notificaciones find /app/src` que
  devuelve "no such file").
- `.env.example` lista exactamente las seis variables de CONSTITUTION §10
  sin valores reales; `RABBITMQ_PORT` tiene `5672` como valor de ejemplo.
- `.dockerignore` excluye `target/`, `.git/` y cualquier archivo `.env*`
  (ninguno de esos paths aparece en el contexto de build al ejecutar
  `docker build`).

**Dependencias:** TASK-N009, TASK-N010, TASK-N011.

---

## Tabla de dependencias y paralelismo

```
N001
 └─ N002
     └─ N003 ─┬─ N004 ─┬─ N007 ─┐
              │         └─ N008 ─┤
              └─ N005 ────────────┼─ N009 ─┐
                                  │  N010 ─┼─ N012
N001                              │  N011 ─┘
 └─ N006 ──────────────────────────┘
```

### Tareas que se pueden hacer en paralelo

| En paralelo | Condición de inicio |
|---|---|
| N003 y N006 | Ambas arrancan en cuanto termina N002 / N001 respectivamente |
| N004 y N005 | Ambas arrancan cuando termina N003 |
| N006 y {N004, N005} | N006 solo necesita N001; puede avanzar durante toda la Fase 2 |
| N007 y N008 | Ambas arrancan cuando termina N004 |
| N009, N010 y N011 | Las tres arrancan cuando terminan N005, N006, N007 y N008 |

### Tareas estrictamente secuenciales

| Secuencia | Motivo |
|---|---|
| N001 → N002 → N003 | Cada una modifica o extiende lo anterior |
| N003 → N004 | `@Value("${firebase...}")` necesita el yml completo |
| N003 → N005 | `AcknowledgeMode` y el conversor van en la misma config |
| N004 → N007 | `FirestoreReadRepository` inyecta el bean `Firestore` |
| N004 → N008 | `FcmNotificationService` usa `FirebaseMessaging.getInstance()` |
| {N005,N006,N007,N008} → N009/N010/N011 | Los consumidores dependen de todo lo anterior |
| {N009,N010,N011} → N012 | El Dockerfile tiene que empaquetar el binario completo |

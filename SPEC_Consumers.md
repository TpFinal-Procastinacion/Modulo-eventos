# Spec: Consumidores RabbitMQ

Clases:
- `com.antiprocrastinacion.notificaciones.consumer.RankingChangedConsumer`
- `com.antiprocrastinacion.notificaciones.consumer.ChallengeEndedConsumer`
- `com.antiprocrastinacion.notificaciones.consumer.StreakBrokenConsumer`

---

## Responsabilidad compartida

Los consumidores son la capa de orquestación. Cada uno:
1. Deserializa el payload JSON al POJO de evento correspondiente.
2. Resuelve destinatarios llamando a `FirestoreReadRepository`.
3. Delega el envío a `FcmNotificationService`.
4. Decide ACK o NACK y lo ejecuta manualmente.

No llaman a `FirebaseMessaging` ni a Firestore directamente.

---

## Regla de oro

**Un problema con un destinatario individual nunca bloquea al resto ni impide
el ACK del mensaje.**

Esto aplica a problemas per-usuario: token ausente, token en blanco, `send()`
devuelve `false`. En esos casos el consumidor loguea, descarta ese destinatario
y continúa con el siguiente.

**No aplica a fallas sistémicas** (Firestore caído): esas afectan a todos los
destinatarios pendientes, por lo que se hace NACK inmediatamente y se detiene
el procesamiento. La distinción está modelada en el tipo de retorno de
`FirestoreReadRepository`: `Optional.empty()` = problema per-usuario,
`RuntimeException` = falla sistémica.

---

## ACK manual — configuración y uso

### Configuración en `RabbitMQConfig`

```java
@Bean
public SimpleRabbitListenerContainerFactory rabbitListenerContainerFactory(
        ConnectionFactory connectionFactory) {
    SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
    factory.setConnectionFactory(connectionFactory);
    factory.setAcknowledgeMode(AcknowledgeMode.MANUAL);
    return factory;
}
```

### Firma de cada método consumidor

```java
@RabbitListener(queues = "<nombre-de-cola>")
public void handle(String payload,
                   Channel channel,
                   @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {
```

El payload se recibe como `String` para poder capturar errores de
deserialización y decidir NACK manualmente. Si Spring deserializara antes de
llamar al método, el error escaparía al framework y no podríamos hacer NACK
con control propio.

### Confirmar y rechazar

```java
channel.basicAck(deliveryTag, false);             // ACK — procesamiento completo
channel.basicNack(deliveryTag, false, false);      // NACK sin requeue
```

El segundo parámetro (`multiple=false`) aplica solo a este mensaje.
El tercer parámetro de `basicNack` (`requeue=false`) descarta el mensaje del
broker; si hay DLQ configurada, el mensaje va allí.

---

## Tabla de manejo de errores

| Caso | Acción | Decisión |
|---|---|---|
| Payload malformado (JSON inválido) | ERROR log + NACK | NACK |
| Campo obligatorio null o vacío tras deserializar | ERROR log + NACK | NACK |
| `previousRanking` null (campo ausente) | ERROR log + NACK | NACK |
| `previousRanking` vacía `[]` | WARN log + ACK (sin notificar) | ACK |
| Firestore caído (`RuntimeException`) | ERROR log + NACK | NACK |
| Usuario no existe en Firestore (`Optional.empty`) | WARN log + continúa | ACK |
| Token ausente o en blanco (`Optional.empty`) | WARN log `result=SKIPPED_NO_TOKEN` + continúa | ACK |
| `winner` ausente o desafío inexistente (`Optional.empty`) | WARN log + ACK | ACK |
| `send()` devuelve `false` | WARN log `result=SKIPPED_INVALID_TOKEN` + continúa | ACK |
| Todos los destinatarios sin token válido | WARN por cada uno + ACK | ACK |
| Todos los envíos exitosos | INFO log `result=SENT` por cada uno + ACK | ACK |

**Regla de log para excepciones:** siempre `ex.getMessage()`, nunca `ex` como
argumento directo al logger (evita stack traces, CONSTITUTION §7).

---

## Formato exacto de logs

### Logs per-usuario (CONSTITUTION §8 — inmutables)

```
[INFO]  FCM userId=uid123 groupId=grp1 event=ranking_changed result=SENT
[WARN]  FCM userId=uid456 groupId=grp1 event=ranking_changed result=SKIPPED_NO_TOKEN
[WARN]  FCM userId=uid789 groupId=grp1 event=challenge_ended result=SKIPPED_INVALID_TOKEN
```

Estos tres son los únicos valores posibles de `result`. Los emite el consumidor
(no `FcmNotificationService`, que no conoce `userId`, `groupId` ni `event`).

Usar siempre los cuatro campos: `userId`, `groupId`, `event`, `result`.
Para `ranking_changed`, `groupId` está en el payload. Para `streak_broken`,
`userId` también está en el payload.

### Logs de nivel evento (no per-usuario)

```
[WARN]  ranking_changed groupId=grp1 previousRanking empty, no recipients
[WARN]  challenge_ended groupId=grp1 challengeId=ch1 winner not found
```

### Logs de error / NACK

```
[ERROR] ranking_changed groupId=grp1 Firestore failed error=<ex.getMessage()>
[ERROR] challenge_ended groupId=grp1 challengeId=ch1 Firestore failed error=<ex.getMessage()>
[ERROR] streak_broken userId=uid123 groupId=grp1 Firestore failed error=<ex.getMessage()>
[ERROR] ranking_changed payload malformed error=<ex.getMessage()>
```

Cuando el error ocurre antes de deserializar (no hay `groupId` disponible),
loguear solo el nombre del evento y el error:

```
[ERROR] ranking_changed payload malformed error=<ex.getMessage()>
```

---

## Consumidor 1: `RankingChangedConsumer`

Cola: `ranking_changed`
POJO: `RankingChangedEvent` con campos `eventType`, `groupId`,
`previousRanking` (lista de `{userId, rank}`), `newRanking` (lista de
`{userId, rank}`), `timestamp`.

### Secuencia exacta

**Paso 1 — Deserializar**
Intentar parsear el `payload` String a `RankingChangedEvent` con
`ObjectMapper`.
- Si lanza excepción → `[ERROR] ranking_changed payload malformed error={}` +
  NACK + retornar.

**Paso 2 — Validar campos obligatorios**
Verificar que `groupId`, `previousRanking` y `newRanking` no sean null.
- Cualquier campo null → `[ERROR] ranking_changed groupId={} missing required
  field error={}` + NACK + retornar.

`previousRanking` null significa que el campo no llegó en el JSON, lo que
es un payload inválido. Se trata igual que malformado.

**Paso 3 — Verificar `previousRanking` no vacía**
Si `previousRanking` está vacía (`size() == 0`):
- `[WARN] ranking_changed groupId={} previousRanking empty, no recipients` +
  ACK + retornar.

Motivo: sin estado previo no hay forma de saber quién bajó. Es estructuralmente
válido (array presente pero vacío) pero no hay ningún destinatario posible.

**Paso 4 — Identificar destinatarios**
Construir un mapa `userId → rankAnterior` desde `previousRanking`.

Para cada entrada de `newRanking`:
- Buscar `userId` en el mapa.
- Si no está (usuario nuevo en el grupo): **saltar sin log**. No existía antes,
  no pudo bajar de posición. Es un caso esperado y normal.
- Si `rankNuevo > rankAnterior`: el usuario bajó → agregar a lista de
  destinatarios.

`rank=1` es la mejor posición. Un rank que aumenta numéricamente significa
caída en el ranking.

**Paso 5 — Notificar a cada destinatario**

Para cada `userId` en la lista de destinatarios:

```
a) Llamar repository.getFcmToken(userId)
     → RuntimeException:
         [ERROR] ranking_changed groupId={} Firestore failed error={}
         NACK sin requeue + retornar
         (detiene el loop: Firestore está caído para todos)
     → Optional.empty():
         [WARN] FCM userId={} groupId={} event=ranking_changed result=SKIPPED_NO_TOKEN
         continuar con el siguiente destinatario

b) Llamar fcmService.send(token, "Ranking del grupo", "Te pasaron en el ranking 📉")
     → false:
         [WARN] FCM userId={} groupId={} event=ranking_changed result=SKIPPED_INVALID_TOKEN
         continuar con el siguiente destinatario
     → true:
         [INFO] FCM userId={} groupId={} event=ranking_changed result=SENT
         continuar con el siguiente destinatario
```

**Paso 6 — ACK**
Si el loop terminó sin NACK:
```java
channel.basicAck(deliveryTag, false);
```

El ACK ocurre una sola vez, al final, después de procesar todos los
destinatarios. Si no hubo ningún destinatario que calificara (nadie bajó),
se llega igualmente al ACK sin haber enviado nada.

### Comportamiento ante NACK en medio del loop

Si Firestore falla para el destinatario N de M, los destinatarios 1..N-1
ya fueron notificados. El NACK sin requeue descarta el mensaje (o lo envía a
DLQ); no se reintenta, por lo que no hay riesgo de duplicados para los
destinatarios 1..N-1. Los destinatarios N..M no recibirán la notificación
en esta ejecución.

---

## Consumidor 2: `ChallengeEndedConsumer`

Cola: `challenge_ended`
POJO: `ChallengeEndedEvent` con campos `eventType`, `groupId`, `challengeId`,
`timestamp`.

### Secuencia exacta

**Paso 1 — Deserializar**
Parsear payload a `ChallengeEndedEvent`.
- Error → `[ERROR] challenge_ended payload malformed error={}` + NACK + retornar.

**Paso 2 — Validar campos obligatorios**
Verificar que `groupId` y `challengeId` no sean null ni vacíos.
- Campo faltante → `[ERROR] challenge_ended groupId={} missing required field
  error={}` + NACK + retornar.

**Paso 3 — Leer el ganador**
Llamar `repository.getChallengeWinner(groupId, challengeId)`.
- RuntimeException →
  `[ERROR] challenge_ended groupId={} challengeId={} Firestore failed error={}` +
  NACK + retornar.
- Optional.empty() →
  `[WARN] challenge_ended groupId={} challengeId={} winner not found` +
  ACK + retornar.

`Optional.empty()` cubre: el documento del desafío no existe, el campo
`winner` está ausente, el campo `winner` es null o vacío. En todos los casos
no hay a quién notificar y reintentar no lo va a arreglar.

**Paso 4 — Leer el token del ganador**
Llamar `repository.getFcmToken(winnerId)`.
- RuntimeException →
  `[ERROR] challenge_ended groupId={} challengeId={} Firestore failed error={}` +
  NACK + retornar.
- Optional.empty() →
  `[WARN] FCM userId={} groupId={} event=challenge_ended result=SKIPPED_NO_TOKEN` +
  ACK + retornar.

**Paso 5 — Enviar notificación**
Llamar `fcmService.send(token, "¡Desafío finalizado!", "¡Ganaste el desafío! 🏆")`.
- `false` → `[WARN] FCM userId={} groupId={} event=challenge_ended result=SKIPPED_INVALID_TOKEN`
- `true`  → `[INFO] FCM userId={} groupId={} event=challenge_ended result=SENT`

**Paso 6 — ACK**
```java
channel.basicAck(deliveryTag, false);
```

El ACK se alcanza desde el paso 3 (`Optional.empty`), desde el paso 4
(`Optional.empty`), o tras el paso 5. En ningún caso de ACK se propaga
excepción.

---

## Consumidor 3: `StreakBrokenConsumer`

Cola: `streak_broken`
POJO: `StreakBrokenEvent` con campos `eventType`, `userId`, `groupId`,
`timestamp`.

Es el consumidor más simple: el destinatario es el propio `userId` del evento.
No se hace ninguna consulta adicional a Firestore para resolver quién debe
recibir la notificación.

### Secuencia exacta

**Paso 1 — Deserializar**
Parsear payload a `StreakBrokenEvent`.
- Error → `[ERROR] streak_broken payload malformed error={}` + NACK + retornar.

**Paso 2 — Validar campos obligatorios**
Verificar que `userId` y `groupId` no sean null ni vacíos.
- Campo faltante → `[ERROR] streak_broken missing required field error={}` +
  NACK + retornar.

**Paso 3 — Leer el token**
Llamar `repository.getFcmToken(userId)`.
- RuntimeException →
  `[ERROR] streak_broken userId={} groupId={} Firestore failed error={}` +
  NACK + retornar.
- Optional.empty() →
  `[WARN] FCM userId={} groupId={} event=streak_broken result=SKIPPED_NO_TOKEN` +
  ACK + retornar.

**Paso 4 — Enviar notificación**
Llamar `fcmService.send(token, "¡Tu racha se interrumpió!", "Perdiste tu racha 😔")`.
- `false` → `[WARN] FCM userId={} groupId={} event=streak_broken result=SKIPPED_INVALID_TOKEN`
- `true`  → `[INFO] FCM userId={} groupId={} event=streak_broken result=SENT`

**Paso 5 — ACK**
```java
channel.basicAck(deliveryTag, false);
```

---

## Lo que los consumidores NO hacen

- No escriben en Firestore.
- No publican eventos en RabbitMQ.
- No calculan rankings ni rachas.
- No llaman a `FirebaseMessaging` directamente.
- No leen documentos de Firestore directamente.
- No construyen el texto de las notificaciones más allá de pasar las cadenas
  literales definidas en CONSTITUTION §6.
- No mantienen estado entre mensajes.

---

## Esquemas de implementación

### RankingChangedConsumer

```java
@Component
@RequiredArgsConstructor
@Slf4j
public class RankingChangedConsumer {

    private final FirestoreReadRepository repository;
    private final FcmNotificationService fcmService;
    private final ObjectMapper objectMapper;

    private static final String EVENT = "ranking_changed";
    private static final String TITLE = "Ranking del grupo";
    private static final String BODY  = "Te pasaron en el ranking 📉";

    @RabbitListener(queues = "ranking_changed")
    public void handle(String payload, Channel channel,
                       @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {

        RankingChangedEvent event;
        try {
            event = objectMapper.readValue(payload, RankingChangedEvent.class);
        } catch (Exception e) {
            log.error("{} payload malformed error={}", EVENT, e.getMessage());
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        if (event.getGroupId() == null || event.getPreviousRanking() == null
                || event.getNewRanking() == null) {
            log.error("{} groupId={} missing required field error=null field after deserialization",
                    EVENT, event.getGroupId());
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        if (event.getPreviousRanking().isEmpty()) {
            log.warn("{} groupId={} previousRanking empty, no recipients", EVENT, event.getGroupId());
            channel.basicAck(deliveryTag, false);
            return;
        }

        Map<String, Integer> previousRankMap = event.getPreviousRanking().stream()
            .collect(Collectors.toMap(RankEntry::getUserId, RankEntry::getRank));

        List<String> recipients = event.getNewRanking().stream()
            .filter(e -> {
                Integer prev = previousRankMap.get(e.getUserId());
                return prev != null && e.getRank() > prev;
            })
            .map(RankEntry::getUserId)
            .collect(Collectors.toList());

        for (String userId : recipients) {
            Optional<String> tokenOpt;
            try {
                tokenOpt = repository.getFcmToken(userId);
            } catch (RuntimeException e) {
                log.error("{} groupId={} Firestore failed error={}",
                        EVENT, event.getGroupId(), e.getMessage());
                channel.basicNack(deliveryTag, false, false);
                return;
            }

            if (tokenOpt.isEmpty()) {
                log.warn("FCM userId={} groupId={} event={} result=SKIPPED_NO_TOKEN",
                        userId, event.getGroupId(), EVENT);
                continue;
            }

            boolean sent = fcmService.send(tokenOpt.get(), TITLE, BODY);
            if (sent) {
                log.info("FCM userId={} groupId={} event={} result=SENT",
                        userId, event.getGroupId(), EVENT);
            } else {
                log.warn("FCM userId={} groupId={} event={} result=SKIPPED_INVALID_TOKEN",
                        userId, event.getGroupId(), EVENT);
            }
        }

        channel.basicAck(deliveryTag, false);
    }
}
```

### ChallengeEndedConsumer

```java
@Component
@RequiredArgsConstructor
@Slf4j
public class ChallengeEndedConsumer {

    private final FirestoreReadRepository repository;
    private final FcmNotificationService fcmService;
    private final ObjectMapper objectMapper;

    private static final String EVENT = "challenge_ended";
    private static final String TITLE = "¡Desafío finalizado!";
    private static final String BODY  = "¡Ganaste el desafío! 🏆";

    @RabbitListener(queues = "challenge_ended")
    public void handle(String payload, Channel channel,
                       @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {

        ChallengeEndedEvent event;
        try {
            event = objectMapper.readValue(payload, ChallengeEndedEvent.class);
        } catch (Exception e) {
            log.error("{} payload malformed error={}", EVENT, e.getMessage());
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        if (!StringUtils.hasText(event.getGroupId()) || !StringUtils.hasText(event.getChallengeId())) {
            log.error("{} groupId={} missing required field error=null or blank field",
                    EVENT, event.getGroupId());
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        Optional<String> winnerOpt;
        try {
            winnerOpt = repository.getChallengeWinner(event.getGroupId(), event.getChallengeId());
        } catch (RuntimeException e) {
            log.error("{} groupId={} challengeId={} Firestore failed error={}",
                    EVENT, event.getGroupId(), event.getChallengeId(), e.getMessage());
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        if (winnerOpt.isEmpty()) {
            log.warn("{} groupId={} challengeId={} winner not found",
                    EVENT, event.getGroupId(), event.getChallengeId());
            channel.basicAck(deliveryTag, false);
            return;
        }

        String winnerId = winnerOpt.get();

        Optional<String> tokenOpt;
        try {
            tokenOpt = repository.getFcmToken(winnerId);
        } catch (RuntimeException e) {
            log.error("{} groupId={} challengeId={} Firestore failed error={}",
                    EVENT, event.getGroupId(), event.getChallengeId(), e.getMessage());
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        if (tokenOpt.isEmpty()) {
            log.warn("FCM userId={} groupId={} event={} result=SKIPPED_NO_TOKEN",
                    winnerId, event.getGroupId(), EVENT);
            channel.basicAck(deliveryTag, false);
            return;
        }

        boolean sent = fcmService.send(tokenOpt.get(), TITLE, BODY);
        if (sent) {
            log.info("FCM userId={} groupId={} event={} result=SENT",
                    winnerId, event.getGroupId(), EVENT);
        } else {
            log.warn("FCM userId={} groupId={} event={} result=SKIPPED_INVALID_TOKEN",
                    winnerId, event.getGroupId(), EVENT);
        }

        channel.basicAck(deliveryTag, false);
    }
}
```

### StreakBrokenConsumer

```java
@Component
@RequiredArgsConstructor
@Slf4j
public class StreakBrokenConsumer {

    private final FirestoreReadRepository repository;
    private final FcmNotificationService fcmService;
    private final ObjectMapper objectMapper;

    private static final String EVENT = "streak_broken";
    private static final String TITLE = "¡Tu racha se interrumpió!";
    private static final String BODY  = "Perdiste tu racha 😔";

    @RabbitListener(queues = "streak_broken")
    public void handle(String payload, Channel channel,
                       @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {

        StreakBrokenEvent event;
        try {
            event = objectMapper.readValue(payload, StreakBrokenEvent.class);
        } catch (Exception e) {
            log.error("{} payload malformed error={}", EVENT, e.getMessage());
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        if (!StringUtils.hasText(event.getUserId()) || !StringUtils.hasText(event.getGroupId())) {
            log.error("{} missing required field error=null or blank field", EVENT);
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        Optional<String> tokenOpt;
        try {
            tokenOpt = repository.getFcmToken(event.getUserId());
        } catch (RuntimeException e) {
            log.error("{} userId={} groupId={} Firestore failed error={}",
                    EVENT, event.getUserId(), event.getGroupId(), e.getMessage());
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        if (tokenOpt.isEmpty()) {
            log.warn("FCM userId={} groupId={} event={} result=SKIPPED_NO_TOKEN",
                    event.getUserId(), event.getGroupId(), EVENT);
            channel.basicAck(deliveryTag, false);
            return;
        }

        boolean sent = fcmService.send(tokenOpt.get(), TITLE, BODY);
        if (sent) {
            log.info("FCM userId={} groupId={} event={} result=SENT",
                    event.getUserId(), event.getGroupId(), EVENT);
        } else {
            log.warn("FCM userId={} groupId={} event={} result=SKIPPED_INVALID_TOKEN",
                    event.getUserId(), event.getGroupId(), EVENT);
        }

        channel.basicAck(deliveryTag, false);
    }
}
```

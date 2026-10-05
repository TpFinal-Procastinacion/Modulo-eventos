# Spec — `EventPublisher` (capa de publicación en RabbitMQ)

Referencias obligatorias: [`CONSTITUTION.md`](../../CONSTITUTION.md) (contrato
de mensajes §4, reglas comunes §6) y
[`specs/001-modulo-eventos/spec.md`](../001-modulo-eventos/spec.md) §2.4–2.6
(timestamp, política de RabbitMQ caído, manejo defensivo). Esta spec no
redefine nada de eso — lo instancia en el diseño concreto de una sola clase:
`EventPublisher`, paquete `com.mtn.eventos.publisher`.

Estado: propuesta, sin código todavía.

---

## 1. Rol de la clase

`EventPublisher` es **la única clase del servicio que toca `RabbitTemplate`**.
Ningún listener, ninguna cache, ningún otro componente publica directamente
en RabbitMQ. Toda publicación pasa por acá.

### 1.1 Decisión de diseño ya tomada (no se renegocia)

`EventPublisher` recibe el DTO del evento **ya construido completo**,
timestamp incluido. No arma payloads, no genera timestamps, no mantiene
estado propio.

**Motivo** (fijado de antemano, se documenta para que no se pierda): el
fan-out de `streak_broken` (spec del módulo, §5.2) publica un evento por
cada `groupId` del usuario cuya racha se cortó, y los N eventos de ese mismo
fan-out tienen que compartir **exactamente** el mismo `timestamp`. Eso solo
es alcanzable generando el timestamp **una vez**, en el listener, antes de
iterar los grupos — nunca dentro de `EventPublisher`, porque si cada
llamada a `publishStreakBroken` generara su propio `Instant.now()`, los N
eventos tendrían N timestamps distintos por unos pocos milisegundos de
diferencia, rompiendo la garantía.

**Consecuencia directa en el diseño de la clase**: `EventPublisher` es
`stateless` — un único campo final inyectado por constructor
(`RabbitTemplate`, más lo necesario para logging de payload, ver §6) y
ningún campo mutable. No hay nada que inicializar ni que limpiar entre
invocaciones; es seguro para concurrencia sin sincronización explícita.

### 1.2 Firmas (dadas, no se renegocian)

```java
void publishRankingChanged(RankingChangedEvent event);
void publishChallengeEnded(ChallengeEndedEvent event);
void publishStreakBroken(StreakBrokenEvent event);
```

Las tres son `void`. Ninguna declara excepción chequeada ni deja escapar una
no chequeada — ver §4. El caller (siempre un listener) nunca tiene que
envolver estas llamadas en `try/catch`.

---

## 2. Los tres métodos públicos

| Método | Cola (= `eventType`) | DTO | Campos de contexto disponibles en el DTO |
|---|---|---|---|
| `publishRankingChanged` | `ranking_changed` | `RankingChangedEvent` | `groupId` (no hay un único `userId`: el payload es una lista de miembros) |
| `publishChallengeEnded` | `challenge_ended` | `ChallengeEndedEvent` | `groupId`, `challengeId` |
| `publishStreakBroken` | `streak_broken` | `StreakBrokenEvent` | `userId`, `groupId` |

El nombre de la cola coincide siempre con el `eventType`, tal como fija
`CONSTITUTION.md` §4. No hay tabla de ruteo adicional ni exchange propio
(ver `specs/001-modulo-eventos/spec.md` §2.5: exchange por defecto,
`routingKey` = nombre de cola).

Los tres métodos hacen exactamente lo mismo, delegando en el mecanismo
común de §3: publican el `event` recibido **tal cual**, sin tocar ninguno
de sus campos, y sin validarlo — ver §7 "qué NO hace". La única diferencia
entre uno y otro es el nombre de cola fijo y los campos de contexto que le
pasan al mecanismo común para loguear (porque cada DTO tiene una forma
distinta y no comparten una interfaz con `getGroupId()`/`getUserId()`).

```java
public void publishRankingChanged(RankingChangedEvent event) {
    publish("ranking_changed", event, "groupId=" + event.getGroupId());
}

public void publishChallengeEnded(ChallengeEndedEvent event) {
    publish("challenge_ended", event,
            "groupId=" + event.getGroupId() + ", challengeId=" + event.getChallengeId());
}

public void publishStreakBroken(StreakBrokenEvent event) {
    publish("streak_broken", event,
            "userId=" + event.getUserId() + ", groupId=" + event.getGroupId());
}
```

`contextFields` es un `String` ya formateado por el método público (el
único lugar con acceso tipado a los getters del DTO concreto) y viaja como
parámetro opaco hacia el método privado común, que lo usa igual en el log
de éxito y en el de error sin necesitar saber qué campos son.

### 2.1 Qué loguea cada método al publicar con éxito

Nivel **INFO** (visible con la config por defecto,
`logging.level.com.mtn.eventos: INFO`, ya fijada en
`specs/001-modulo-eventos/plan.md` FASE 2). Un evento de dominio publicado
correctamente es información operativa normal, no ruido de debug.

Campos, en los tres casos: `eventType`, `queue` (redundante con
`eventType` por contrato, se loguea igual porque hace el log grepeable por
cola sin ambigüedad), los campos de contexto de la tabla de §2 (`groupId`
siempre; `userId` solo en `streak_broken`, que es donde
`CONSTITUTION.md` §6 lo exige explícitamente; `challengeId` en
`challenge_ended` porque identifica unívocamente el recurso de dominio) y
`attempts` (cuántos intentos hicieron falta — 1 si salió a la primera, más
si hubo reintentos; ver §3). **No** se loguea el payload completo en el
caso de éxito — no aporta nada sobre un log ya identificado por sus campos
de contexto, y evita inflar el volumen de logs en el camino feliz (que es
la inmensa mayoría de las publicaciones). El payload completo sí se loguea
en el camino de error — ver §6.

---

## 3. Mecanismo común de publicación y reintento

Método privado, compartido por los tres públicos:

```java
private static final int MAX_ATTEMPTS = 3;
private static final long INITIAL_BACKOFF_MS = 500;

private void publish(String queue, Object event, String contextFields) {
    long backoffMs = INITIAL_BACKOFF_MS;
    for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
        try {
            rabbitTemplate.convertAndSend(queue, event);
            log.info("Evento publicado en RabbitMQ: eventType={}, queue={}, {}, attempts={}",
                    resolveEventType(event), queue, contextFields, attempt);
            return;
        } catch (RuntimeException ex) {
            if (attempt == MAX_ATTEMPTS) {
                logExhausted(queue, event, contextFields, attempt, ex);
                return;
            }
            sleepBackoff(backoffMs);
            backoffMs *= 2;
        }
    }
}
```

### 3.1 Cuántos intentos, con qué backoff

**3 intentos en total** (1 intento inicial + 2 reintentos), backoff
exponencial entre intentos: **500 ms** de espera antes del 2º intento,
**1000 ms** antes del 3º. Sin jitter aleatorio: el jitter existe para
evitar que múltiples instancias reintenten sincronizadas contra el mismo
recurso ("thundering herd"), y este servicio se despliega como instancia
única (`specs/001-modulo-eventos/spec.md` §2.1) — no hay manada que evitar.

Peor caso de bloqueo añadido por el backoff: 1.5 s (500 ms + 1000 ms), sin
contar la duración de los propios intentos de `convertAndSend` (acotada
por los timeouts de conexión del cliente AMQP, fuera del alcance de esta
spec).

### 3.2 Implementado cómo

Loop manual `for` dentro del método privado `publish`, con
`Thread.sleep(backoffMs)` entre intentos fallidos. **No** usa Spring
Retry / `@Retryable` — decisión ya fijada en
`specs/001-modulo-eventos/plan.md` ("Convenciones fijadas") para no sumar
`spring-retry` + `spring-aspects` fuera de la lista de dependencias
cerrada de la constitución. Es Java puro sobre el `RabbitTemplate` ya
inyectado.

`Thread.sleep` puede lanzar `InterruptedException` (chequeada). Se atrapa,
se restaura el flag de interrupción del hilo
(`Thread.currentThread().interrupt()`) y se trata como reintentos
agotados (mismo camino que §5) — no tiene sentido seguir reintentando un
hilo al que se le pidió interrumpirse.

**Qué excepción dispara reintento**: se atrapa `RuntimeException` en
sentido amplio, no solo `AmqpException`. Motivo: `convertAndSend` con el
`Jackson2JsonMessageConverter` configurado puede fallar tanto por
conectividad (`AmqpConnectException`, `AmqpIOException` — subclases de
`AmqpException`) como, en teoría, por conversión
(`MessageConversionException`, también subclase de `AmqpException`). No
se distingue entre ambas ni se da un trato especial a la segunda (que
fallaría igual en los 3 intentos, gastando los 1.5 s de backoff sin
sentido): distinguir tipos de excepción para saltear el reintento en casos
no recuperables agregaría una rama de código para un escenario que, dado
que los DTOs los arma el listener con tipos fijos ya cubiertos por tests
de serialización (`specs/001-modulo-eventos/plan.md` FASE 3), no se espera
que ocurra nunca en producción. Atrapar `RuntimeException` en general
(no solo `AmqpException`) es además lo que sostiene la garantía absoluta
de "nunca propaga" del §4, en vez de dejarla condicionada a que la
excepción real siempre caiga dentro de la jerarquía de `AmqpException`.

---

## 4. RabbitMQ caído: ¿se propaga o se traga?

**Decisión: se traga. Nunca se propaga una excepción hacia el listener
que llamó.**

### Justificación

El callback de un `SnapshotListener` de Firestore (Admin SDK) entrega en
una sola invocación **todos los `DocumentChange` de ese snapshot**, que
pueden corresponder a varios documentos de varios grupos/usuarios
distintos. Los tres listeners de este módulo iteran esa lista y llaman a
`EventPublisher` una o más veces por callback — por ejemplo, el fan-out de
`streak_broken` llama a `publishStreakBroken` una vez por cada `groupId`
del usuario, en un `for` dentro del mismo hilo del callback.

Si `publish(...)` dejara escapar una excepción no atrapada:

- El `for`/`forEach` que itera los `DocumentChange` (o los `groupId` del
  fan-out) se corta ahí. Todo lo que faltaba procesar en **ese mismo
  callback** — que puede incluir usuarios y grupos que no tienen nada que
  ver con el fallo de publicación puntual — queda sin evaluar. Un fallo de
  RabbitMQ en el evento del usuario A terminaría, como efecto colateral,
  con que el usuario B (cuyo documento cambió en el mismo snapshot) nunca
  se evalúe.
- Eso es estrictamente peor que perder el evento de A: perder A por caída
  de RabbitMQ ya es una pérdida aceptada (ver `specs/001-modulo-eventos/spec.md`
  §2.5, "gap de mejor esfuerzo acotado a la ventana de outage"); perder
  además a B, C, D… por un efecto colateral de cómo está armado el loop no
  tiene ninguna justificación — B, C, D no tienen ningún problema de
  RabbitMQ, su publicación hubiera funcionado.

Por eso `publish(...)` **siempre retorna normalmente**, haya podido
publicar o no. El resultado (éxito, reintento, agotado) es observable
únicamente vía logs (§2.1 y §6) — la firma `void` es deliberada, no hay
manera de que el listener se entere del resultado por retorno ni por
excepción, y no la necesita: el listener sigue su loop igual en cualquier
caso, y actualiza su cache igual en cualquier caso (esa es una decisión
del listener, ya fijada en `specs/001-modulo-eventos/spec.md` §2.5 — "el
cache se actualiza siempre" — que esta spec no toca, pero que depende
exactamente de esta garantía de `EventPublisher` para poder cumplirse sin
un `try/catch` en cada listener).

### Alcance de "nunca propaga"

Es un contrato absoluto de la clase, no "salvo casos raros". Cualquier
`RuntimeException` que pueda originarse en `convertAndSend` (conectividad,
conversión, lo que sea) queda dentro del `catch` de §3. `EventPublisher`
no declara ni deja escapar checked exceptions tampoco (`InterruptedException`
de `Thread.sleep` se atrapa dentro, §3.2).

---

## 5. Qué pasa al agotarse los reintentos

Al fallar el 3er y último intento (§3.1): se loguea en **ERROR** (§6) y se
**descarta** el evento. No se persiste en disco, en una cola local, en
Firestore ni en ningún otro lado para reintentar más tarde — no hay outbox
en el stack cerrado de la constitución (`CONSTITUTION.md` §3/§9), y
agregar uno estaría fuera del alcance de esta spec y del módulo.

Consecuencia aceptada explícitamente (ya está en
`specs/001-modulo-eventos/spec.md` §2.5, se repite acá porque es
consecuencia directa del comportamiento de esta clase): si RabbitMQ está
caído más tiempo que la ventana total de reintento (1.5 s de backoff más
la duración de los 3 intentos), esa publicación puntual no se notifica
nunca. Es "mejor esfuerzo" del lado productor.

---

## 6. Logging de errores sin stack trace

Regla dura de `CONSTITUTION.md` §6: "Nunca exponer stack traces ni
credenciales en logs". Forma exacta en que `EventPublisher` la cumple:

**Nunca se pasa el objeto `Throwable` como argumento al logger.** Con
SLF4J/Logback, pasar una excepción como último argumento de
`log.error(msg, ex)` hace que el *appender* imprima el stack trace
completo — es exactamente lo que la regla prohíbe, y es un error fácil de
cometer sin querer (es el patrón "obvio" en Java). Para evitarlo por
construcción, el método que loguea el agotamiento de reintentos **no
recibe `Throwable` en ninguna posición que el logger pueda interpretar
como tal** — se extraen a mano, como `String`, únicamente:

- `ex.getClass().getName()` (el tipo de excepción — p. ej.
  `org.springframework.amqp.AmqpConnectException` — útil para
  diagnosticar sin exponer el "dónde" del stack trace).
- `ex.getMessage()` (el mensaje de la excepción — en excepciones de
  conectividad AMQP tras un `convertAndSend` fallido, este mensaje no
  contiene credenciales: describe el fallo de conexión/canal, no
  reconstruye la cadena de conexión completa con usuario/contraseña, que
  de por sí nunca están hardcodeadas — vienen de `RABBITMQ_USER`/
  `RABBITMQ_PASS`, `CONSTITUTION.md` §8).

```java
private void logExhausted(String queue, Object event, String contextFields,
                           int attempts, RuntimeException ex) {
    log.error("Fallo al publicar evento en RabbitMQ tras agotar reintentos: "
            + "eventType={}, queue={}, {}, attempts={}, exceptionType={}, "
            + "exceptionMessage={}, payload={}",
            resolveEventType(event), queue, contextFields, attempts,
            ex.getClass().getName(), ex.getMessage(), serialize(event));
}
```

`serialize(event)` reusa el mismo `ObjectMapper`/`Jackson2JsonMessageConverter`
que ya está cableado en `RabbitMqConfig` para el `RabbitTemplate` (no se
crea un segundo `ObjectMapper` con configuración propia) — así el JSON que
queda en el log de error es **exactamente** el mismo que se intentó
publicar, útil para reconstruir manualmente el evento perdido si hiciera
falta. Si la propia serialización fallara (no se espera, ver §3.2), se
loguea `exceptionMessage` de esa segunda falla en el mismo formato, sin
stack trace tampoco, y se omite el campo `payload`.

---

## 7. Cómo se garantiza que el JSON publicado no lleva campos de más ni de menos

Esto **no** lo garantiza `EventPublisher` validando nada en runtime — la
spec de arriba (§1.1, y `specs/001-modulo-eventos/spec.md` §7 "Qué NO hace")
es explícita en que esta clase no valida valores de negocio. La garantía
viene de otro lado, por diseño, en capas:

1. **Tipado de la firma**: los tres métodos reciben el DTO concreto
   (`RankingChangedEvent`, `ChallengeEndedEvent`, `StreakBrokenEvent`), no
   un `Map<String, Object>` ni un `Object` genérico en la API pública. El
   conjunto de campos que puede llegar está fijado en tiempo de
   compilación por la forma del DTO (`specs/001-modulo-eventos/plan.md`
   FASE 3: Lombok `@Value @Builder`, exactamente los campos del contrato
   de `CONSTITUTION.md` §4, sin campos extra). `EventPublisher` no puede
   introducir un campo de más aunque quisiera: no tiene acceso a los
   campos internos del DTO más que a través de los getters que ya expone,
   y no construye ningún objeto nuevo para publicar.
2. **`EventPublisher` reenvía la referencia tal cual**: `convertAndSend(queue, event)`
   recibe el mismo objeto `event` que llegó como parámetro — no lo
   copia, no lo envuelve, no le agrega metadata (headers de AMQP
   aparte, que no forman parte del *body* JSON y no están en el alcance
   del contrato de mensajes). Esto es verificable en un test con
   `Mockito.verify(rabbitTemplate).convertAndSend(eq(queue), same(event))`
   — `same()` en vez de `eq()` prueba identidad de referencia, no solo
   igualdad estructural, y descarta por completo la posibilidad de que
   el método haya reconstruido un objeto "parecido" con campos de más o
   de menos en el camino.
3. **Serialización centralizada**: un único `Jackson2JsonMessageConverter`
   (bean de `RabbitMqConfig`, `specs/001-modulo-eventos/plan.md` FASE 2)
   configurado como `messageConverter` del `RabbitTemplate`, con
   `ObjectMapper` por defecto (sin `@JsonAnyGetter`, sin mixins, sin
   visibilidad custom). Serializa exactamente los getters que Lombok
   genera a partir de los campos del DTO, en camelCase porque los nombres
   de campo Java ya coinciden con el contrato — no hace falta
   `@JsonProperty`. La forma exacta del JSON ya quedó comprobada, campo
   por campo, contra el contrato de `CONSTITUTION.md` §4 en los tests de
   serialización de FASE 3 (`specs/001-modulo-eventos/plan.md`) — eso es
   lo que fija el "no de más ni de menos"; `EventPublisher` simplemente
   no interfiere con ese resultado en ningún punto de su código.

---

## 8. Qué NO hace `EventPublisher`

- No lee Firestore.
- No arma DTOs — los recibe completos por parámetro.
- No genera timestamps — ver §1.1, es una decisión de diseño cerrada.
- No decide **cuándo** publicar — esa decisión (qué transición dispara un
  evento) es enteramente del listener que lo llama
  (`specs/001-modulo-eventos/spec.md` §3–§5).
- No mantiene estado — ver §1.1, es `stateless`, sin campos mutables.
- No valida valores de negocio del DTO (rangos de `rank`, formato de
  `groupId`, etc.) — eso, si hiciera falta, es responsabilidad de quien
  construye el DTO, no de quien lo publica.
- No consume mensajes ni hace `ack`/`nack` — esta clase es puramente de
  publicación (productor). El `ack`/`nack` manual (`CONSTITUTION.md` §6)
  aplica del lado consumidor, en el Módulo de Notificaciones, un servicio
  distinto.
- No maneja *publisher confirms* ni *returns* (`publisher-confirm-type:
  correlated`, `publisher-returns: true`, ya configurados a nivel
  `RabbitMqConfig`/connection factory,
  `specs/001-modulo-eventos/spec.md` §2.5). Esos confirms son
  asíncronos — llegan por callback (`ConfirmCallback`/`ReturnCallback`),
  no como excepción en el hilo que llama a `convertAndSend` — y
  engancharlos acá requeriría que la clase mantuviera un mapa de
  correlación en memoria (por `CorrelationData`), lo que contradice
  directamente §1.1 ("no mantiene estado"). El mecanismo de reintento de
  esta spec (§3) reacciona únicamente a lo que `convertAndSend` puede
  fallar **de forma síncrona** (conexión rechazada, canal cerrado,
  conversión). Enganchar confirms asíncronos queda fuera de alcance de
  esta spec.

---

## 9. Fuera de alcance de esta spec

- Nombres finales de métricas/observabilidad más allá de logs (no hay
  requisito de métricas en la constitución).
- Cambios al contrato de mensajes (`CONSTITUTION.md` §4) — esta spec lo
  consume, no lo modifica.
- Cómo cada listener arma el DTO o decide el `timestamp` compartido del
  fan-out de `streak_broken` — eso vive en
  `specs/001-modulo-eventos/spec.md` §5.2, esta spec solo asume que llega
  ya resuelto.

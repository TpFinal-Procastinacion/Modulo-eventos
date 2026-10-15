# CONSTITUTION.md

Referencia obligatoria para el **Módulo de Eventos** y el **Módulo de Notificaciones**
del proyecto "App Anti-Procrastinación" (TP Final, Instituto Politécnico Modelo).

Cualquier cambio a este documento debe reflejarse en ambos repositorios/servicios
a la vez. Ante conflicto entre esta constitución y el código existente, gana la
constitución: el código se corrige.

---

## 1. Alcance

Este repositorio (y su servicio hermano) cubren únicamente dos piezas del sistema:

- **Módulo de Eventos**: escucha cambios en Firestore (snapshot listeners) y
  publica eventos de dominio en RabbitMQ.
- **Módulo de Notificaciones**: consume esos eventos desde RabbitMQ y envía
  notificaciones push vía Firebase Cloud Messaging (FCM).

### Qué NO hacen (fuera de alcance)

- Ninguno de los dos expone endpoints HTTP. Son servicios **headless**.
- Ninguno de los dos escribe en Firestore. Firestore es **solo lectura** para
  ambos.
- No dependen de la API REST de Spring Boot, de la app Android ni del panel
  admin (desarrollados por otro compañero). No se los debe invocar ni asumir
  su disponibilidad.
- No implementan lógica de negocio de ranking, desafíos o rachas: esa lógica
  vive donde se originan los cambios en Firestore. Estos servicios solo
  **detectan**, **traducen a eventos** y **notifican**.

La fuente de verdad del sistema es **Firestore**, no la API REST.

---

## 2. Arquitectura y flujo entre servicios

```
Firestore → [Módulo de Eventos] → RabbitMQ → [Módulo de Notificaciones] → FCM
```

1. El Módulo de Eventos mantiene snapshot listeners activos sobre las
   colecciones relevantes de Firestore.
2. Cuando detecta un cambio relevante (cambio de ranking, fin de desafío,
   corte de racha), construye el mensaje de dominio correspondiente y lo
   publica en la cola RabbitMQ cuyo nombre coincide con el `eventType`.
3. El Módulo de Notificaciones consume esas colas, resuelve los destinatarios
   (vía lectura de Firestore, p. ej. `fcmToken` en `/users/{userId}`), arma el
   payload de FCM y lo envía.
4. Cada mensaje se confirma (ACK) solo tras procesamiento exitoso end-to-end.

Los dos servicios son independientes: se despliegan, escalan y versionan por
separado. Se comunican **únicamente** a través de las tres colas RabbitMQ
definidas en la Sección 4. No hay llamadas directas (HTTP, RPC) entre ellos.

---

## 3. Stack y dependencias

Cerrado, no negociable:

- **Java + Spring Boot**, gestionado con **Maven**, para ambos servicios.
- **Firebase Admin SDK para Java**:
  - Módulo de Eventos → snapshot listeners de Firestore.
  - Módulo de Notificaciones → `FirebaseMessaging` (FCM).
- **RabbitMQ**: colas durables, mensajes persistentes, ACK manual.
- **Hosting**: Railway. Un `Dockerfile` por servicio. Sin `docker-compose`.
- **Lombok** para reducir boilerplate en POJOs/DTOs.

---

## 4. Contrato de mensajes

Acordado entre ambos servicios. Si cambia, se cambia **en los dos a la vez**
(no hay versión parcial del contrato).

Siete colas, todas **durables**. El nombre de la cola es igual al `eventType`.

Cada cola tiene su **cola de fallidos** `<nombre>.dlq` (por ejemplo `streak_broken.dlq`):
la cola principal se declara con `x-dead-letter-exchange: ""` y
`x-dead-letter-routing-key: <nombre>.dlq`, así que todo mensaje que el consumidor
rechaza (NACK sin requeue) RabbitMQ lo mueve solo a su `.dlq` en vez de borrarlo.
**Ambos servicios deben declarar las colas con exactamente esos argumentos**; si
difieren, RabbitMQ rechaza la declaración (`PRECONDITION_FAILED`).
Serialización JSON, campos en **camelCase**, sin campos extra fuera de los
listados, fechas siempre **ISO-8601 en UTC**.

### `ranking_changed`

```json
{
  "eventType": "ranking_changed",
  "groupId": "string",
  "previousRanking": [{ "userId": "string", "rank": 1 }],
  "newRanking":      [{ "userId": "string", "rank": 1 }],
  "timestamp": "ISO-8601"
}
```

### `challenge_ended`

```json
{
  "eventType": "challenge_ended",
  "groupId": "string",
  "challengeId": "string",
  "timestamp": "ISO-8601"
}
```

### `streak_broken`

```json
{
  "eventType": "streak_broken",
  "userId": "string",
  "groupId": "string",
  "timestamp": "ISO-8601"
}
```

### `challenge_started`

Se publica cuando un desafío pasa a `status: "active"` (creado ya activo, o
cambiado a activo). Destinatarios: todos los miembros del grupo.

```json
{
  "eventType": "challenge_started",
  "groupId": "string",
  "challengeId": "string",
  "timestamp": "ISO-8601"
}
```

### `member_joined`

Se publica cuando aparece un documento nuevo en `/groups/{groupId}/members`
(no en la carga inicial). Destinatarios: los demás miembros del grupo.

```json
{
  "eventType": "member_joined",
  "groupId": "string",
  "userId": "string",
  "timestamp": "ISO-8601"
}
```

### `streak_milestone`

Se publica cuando `streakDays` de un usuario alcanza 7, 30, 100 o 365 (si un
cambio cruza varios, solo el mayor). Destinatario: el propio usuario.

```json
{
  "eventType": "streak_milestone",
  "userId": "string",
  "streakDays": 7,
  "timestamp": "ISO-8601"
}
```

### `streak_at_risk`

No nace de un cambio en Firestore sino de un chequeo periódico: desde la hora
configurada (`STREAK_AT_RISK_HOUR`, por defecto 20 en
`America/Argentina/Buenos_Aires`), todo usuario con `streakDays > 0` cuyo
`lastUsageAt` no sea de hoy. Máximo una vez por usuario por día.
**Desactivado por defecto** (`STREAK_AT_RISK_ENABLED=true` para activarlo).
Destinatario: el propio usuario.

```json
{
  "eventType": "streak_at_risk",
  "userId": "string",
  "streakDays": 5,
  "timestamp": "ISO-8601"
}
```

---

## 5. Modelo de datos en Firestore

Solo lectura para ambos servicios. Ninguno escribe en estas colecciones.

```
/users/{userId}
  displayName, email, fcmToken, groupIds[], totalMinutes, streakDays,
  lastUsageAt

/groups/{groupId}
  name, createdBy, inviteCode, appsToTrack[], activeChallenge

/groups/{groupId}/members/{userId}
  displayName, joinedAt, rank

/groups/{groupId}/challenges/{challengeId}
  startDate, endDate, status, strictMode, dailyLimitMin, winner, finalRanking
```

---

## 6. Reglas comunes

- Ninguno de los dos servicios expone endpoints HTTP. Son servicios headless.
- Ninguno de los dos escribe en Firestore. Solo leen.
- **ACK manual siempre**: el mensaje se confirma (`ack`) únicamente tras
  procesamiento exitoso. Ante falla no recuperable, `nack` sin requeue (no
  reencolar mensajes que van a fallar indefinidamente): el mensaje va a la
  cola de fallidos `<nombre>.dlq`, no se pierde.
- Nunca exponer stack traces ni credenciales en logs.
- Todo valor sensible viene de variables de entorno, nunca hardcodeado.
- Logging obligatorio con contexto: siempre incluir `userId` y `groupId`
  cuando estén disponibles.

---

## 7. Convenciones de código

- `camelCase` para métodos y variables.
- `PascalCase` para clases.
- `UPPER_SNAKE_CASE` para constantes.
- Lombok para POJOs y DTOs (evitar getters/setters/constructores manuales).
- Un paquete por responsabilidad. Sin clases sueltas en el paquete raíz.

---

## 8. Variables de entorno

Comunes a ambos servicios:

```
FIREBASE_PROJECT_ID
FIREBASE_SERVICE_ACCOUNT_JSON   (base64 del JSON de service account)
RABBITMQ_HOST
RABBITMQ_PORT
RABBITMQ_USER
RABBITMQ_PASS
```

Ningún valor sensible se hardcodea en el código ni se versiona en el
repositorio.

---

## 9. Decisiones cerradas

No proponer ni discutir alternativas a lo siguiente:

- **RabbitMQ** como cola de mensajes. No Redis, no Kafka.
- **Java** para ambos servicios. No Node.js — el SDK oficial de Firebase
  para Java cubre tanto Firestore como FCM.
- **Dos servicios separados**, no un monolito.
- **Fuente de verdad: Firestore**, no la API REST.

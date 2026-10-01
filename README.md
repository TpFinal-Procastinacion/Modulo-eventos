# Módulo de Notificaciones

Servicio headless Spring Boot que consume eventos de dominio desde RabbitMQ
y envía notificaciones push a dispositivos Android vía Firebase Cloud Messaging.

No expone endpoints HTTP. Se mantiene vivo mientras escucha las tres colas.

---

## Inicio rápido

### 1. Ir a la carpeta del proyecto

```bash
cd /home/Alumno26.SEIJAS.PROCOPIO.Juan@ipm.edu.ar/2026-MTN-UsoCelular-Modulo-Notificaciones
```

### 2. Levantar RabbitMQ
docker start rabbitmq

docker rm -f rabbitmq

```bash
docker run -d --name rabbitmq -p 5672:5672 -p 15672:15672 rabbitmq:3-management
```

### 3. Construir la imagen

```bash
docker build -t notificaciones .
```

### 4. Correr el módulo

```bash
docker run --rm --env-file .env --network host notificaciones
```

El módulo está corriendo cuando aparece esta línea en los logs:

```
Started NotificacionesApplication in X.XXX seconds
```

---

## Requisitos previos

- **Docker Desktop** instalado y corriendo (no hace falta Java ni Maven)
- Proyecto Firebase con Firestore habilitado y una Service Account con los
  roles **Firebase Admin SDK Administrator Service Agent** y **Cloud Datastore User**

---

## Variables de entorno

| Variable | Descripción |
|---|---|
| `FIREBASE_PROJECT_ID` | ID del proyecto Firebase (p. ej. `mi-app-12345`) |
| `FIREBASE_SERVICE_ACCOUNT_JSON` | JSON de la service account codificado en **base64** (sin saltos de línea) |
| `RABBITMQ_HOST` | Host del broker RabbitMQ |
| `RABBITMQ_PORT` | Puerto AMQP (por defecto `5672`) |
| `RABBITMQ_USER` | Usuario de RabbitMQ |
| `RABBITMQ_PASS` | Contraseña de RabbitMQ |

Si alguna variable está ausente, el servicio falla al arrancar con un mensaje
que indica exactamente qué variable falta.

### Cómo obtener `FIREBASE_SERVICE_ACCOUNT_JSON`

1. En la consola de Firebase → Configuración del proyecto → Cuentas de servicio
   → Generar nueva clave privada → descarga el archivo JSON.
2. Codificarlo en base64 sin saltos de línea:

```bash
# Linux
base64 -w 0 service-account.json

# macOS
base64 service-account.json | tr -d '\n'
```

3. El resultado es el valor de `FIREBASE_SERVICE_ACCOUNT_JSON`.

---

## Cómo levantar con Docker (paso a paso)

> Necesitás tener **Docker Desktop** instalado y corriendo antes de empezar.
> No hace falta instalar Java ni Maven.

---

### Paso 1 — clonar el repositorio

```bash
git clone <url-del-repo>
cd 2026-MTN-UsoCelular-Modulo-Notificaciones
```

---

### Paso 2 — levantar RabbitMQ

El módulo necesita un broker de mensajería para funcionar. Levantá uno con Docker:

```bash
docker run -d \
  --name rabbitmq \
  -p 5672:5672 \
  -p 15672:15672 \
  rabbitmq:3-management
```

Verificá que RabbitMQ quedó corriendo:

```bash
docker ps
```

Deberías ver una línea con `rabbitmq` en la columna `NAMES` y `Up` en `STATUS`.

> El panel web de RabbitMQ queda disponible en **http://localhost:15672**
> (usuario: `guest`, contraseña: `guest`). Lo vas a usar más adelante para probar.

---

### Paso 3 — crear y completar el archivo `.env`

Copiá el archivo de ejemplo:

```bash
cp .env.example .env
```

Abrí `.env` con cualquier editor de texto y completalo con tus valores reales:

```
FIREBASE_PROJECT_ID=nombre-de-tu-proyecto-firebase
FIREBASE_SERVICE_ACCOUNT_JSON=el-base64-de-tu-service-account
RABBITMQ_HOST=localhost
RABBITMQ_PORT=5672
RABBITMQ_USER=guest
RABBITMQ_PASS=guest
```

> **Linux:** dejá `RABBITMQ_HOST=localhost`.
> **macOS / Windows:** cambiá `localhost` por `host.docker.internal`, porque
> en esos sistemas Docker corre en una VM y no puede alcanzar el `localhost`
> de tu máquina directamente.

---

### Paso 4 — construir la imagen Docker

Este comando descarga las dependencias y compila el JAR dentro de un contenedor.
La primera vez tarda unos minutos; las siguientes es mucho más rápido.

```bash
docker build -t notificaciones .
```

Cuando termine vas a ver algo como:

```
Successfully built xxxxxxxx
Successfully tagged notificaciones:latest
```

---

### Paso 5 — ejecutar el módulo

**Linux:**
```bash
docker run --rm --env-file .env --network host notificaciones
```

**macOS / Windows:**
```bash
docker run --rm --env-file .env notificaciones
```

> `--network host` en Linux hace que el contenedor use la red de tu máquina
> directamente, así puede hablar con el RabbitMQ de `localhost`.
> En macOS/Windows ese flag no existe, pero ya configuraste `host.docker.internal`
> en el `.env` del paso anterior, así que no hace falta.

---

### Señales de que arrancó bien

En la terminal donde corre el contenedor vas a ver logs similares a estos:

```
o.s.a.r.c.CachingConnectionFactory  : Created new connection: ... localhost:5672
o.s.b.SpringApplication              : Started NotificacionesApplication in 4.321 seconds
```

Si alguna variable del `.env` está vacía o faltante, el servicio para solo
y muestra exactamente cuál es el problema:

```
java.lang.IllegalStateException: Missing required environment variable: FIREBASE_PROJECT_ID
```

En ese caso revisá el `.env`, corregí el valor y volvé a ejecutar el `docker run`.

---

## Tutorial: cómo probar que el módulo funciona

El módulo no expone endpoints HTTP — solo escucha colas de RabbitMQ.
Cada cola tiene una notificación fija asociada:

| Cola | Notificación que envía | A quién |
|---|---|---|
| `streak_broken` | "¡Tu racha se interrumpió!" | Al `userId` del mensaje |
| `challenge_ended` | "¡Ganaste el desafío!" | Al ganador guardado en Firestore |
| `ranking_changed` | "Te pasaron en el ranking" | A quienes bajaron de posición |

La forma de probar es **mandar un mensaje a una cola y leer los logs**.
El campo `routing_key` del comando es el nombre de la cola destino.

---

### Comandos para enviar mensajes (desde la terminal)

**streak_broken** — notifica a un usuario que perdió su racha:

```bash
curl -s -u guest:guest \
  -H "Content-Type: application/json" \
  -X POST http://localhost:15672/api/exchanges/%2F/amq.default/publish \
  -d '{
    "properties":       {"content_type":"text/plain","delivery_mode":2},
    "routing_key":      "streak_broken",
    "payload":          "{\"eventType\":\"streak_broken\",\"userId\":\"juan123\",\"groupId\":\"grupo1\",\"timestamp\":\"2026-09-29T10:00:00Z\"}",
    "payload_encoding": "string"
  }'
```

**challenge_ended** — notifica al ganador de un desafío (lo busca en Firestore):

```bash
curl -s -u guest:guest \
  -H "Content-Type: application/json" \
  -X POST http://localhost:15672/api/exchanges/%2F/amq.default/publish \
  -d '{
    "properties":       {"content_type":"text/plain","delivery_mode":2},
    "routing_key":      "challenge_ended",
    "payload":          "{\"eventType\":\"challenge_ended\",\"groupId\":\"grupo1\",\"challengeId\":\"desafio1\",\"timestamp\":\"2026-09-29T10:00:00Z\"}",
    "payload_encoding": "string"
  }'
```

**ranking_changed** — notifica a quienes bajaron de posición:

```bash
curl -s -u guest:guest \
  -H "Content-Type: application/json" \
  -X POST http://localhost:15672/api/exchanges/%2F/amq.default/publish \
  -d '{
    "properties":       {"content_type":"text/plain","delivery_mode":2},
    "routing_key":      "ranking_changed",
    "payload":          "{\"eventType\":\"ranking_changed\",\"groupId\":\"grupo1\",\"previousRanking\":[{\"userId\":\"juan123\",\"rank\":1}],\"newRanking\":[{\"userId\":\"juan123\",\"rank\":2}],\"timestamp\":\"2026-09-29T10:00:00Z\"}",
    "payload_encoding": "string"
  }'
```

---

### Qué vas a ver en los logs

```
WARN  FCM userId=juan123 groupId=grupo1 event=streak_broken result=SKIPPED_NO_TOKEN
```
→ El mensaje llegó y se procesó. `juan123` no tiene token FCM en Firestore.
**Esto es lo esperado en pruebas** — confirma que el módulo funciona.

```
INFO  FCM userId=juan123 groupId=grupo1 event=streak_broken result=SENT
```
→ La notificación push llegó al celular del usuario.

```
ERROR streak_broken payload malformed error=...
```
→ El JSON que mandaste está mal formado.

---

### Verificar desde el panel de RabbitMQ

Abrí **http://localhost:15672** → pestaña **Queues and Streams**:

- **Ready = 0** en las tres colas → el módulo está consumiendo normalmente.
- El contador **Acked** sube con cada mensaje procesado.
- También podés publicar mensajes desde ahí: clic en una cola → sección **Publish message** → pegá el JSON en **Payload** → **Publish message**.

---

## Eventos que consume

El servicio escucha tres colas durables. Las colas deben existir en el broker
antes de arrancar (el servicio las declara como durables al iniciar).

| Cola | Evento | Destinatario | Notificación enviada |
|---|---|---|---|
| `ranking_changed` | Cambio de posiciones en el ranking del grupo | Usuarios cuyo `rank` aumentó (bajaron de posición) | **Título:** `Ranking del grupo` · **Cuerpo:** `Te pasaron en el ranking 📉` |
| `challenge_ended` | Finalización de un desafío grupal | El `winner` registrado en Firestore para ese desafío | **Título:** `¡Desafío finalizado!` · **Cuerpo:** `¡Ganaste el desafío! 🏆` |
| `streak_broken` | Interrupción de racha de un usuario | El `userId` del evento | **Título:** `¡Tu racha se interrumpió!` · **Cuerpo:** `Perdiste tu racha 😔` |

### Esquema de mensajes

**`ranking_changed`**
```json
{
  "eventType": "ranking_changed",
  "groupId": "string",
  "previousRanking": [{ "userId": "string", "rank": 1 }],
  "newRanking":      [{ "userId": "string", "rank": 1 }],
  "timestamp": "ISO-8601"
}
```

**`challenge_ended`**
```json
{
  "eventType": "challenge_ended",
  "groupId": "string",
  "challengeId": "string",
  "timestamp": "ISO-8601"
}
```

**`streak_broken`**
```json
{
  "eventType": "streak_broken",
  "userId": "string",
  "groupId": "string",
  "timestamp": "ISO-8601"
}
```

---

## Comportamiento ante errores

| Situación | Acción |
|---|---|
| Token FCM ausente en Firestore | Log WARN · ACK (no reintenta) |
| Token rechazado por FCM | Log WARN · ACK (no reintenta) |
| Firestore inaccesible | Log ERROR · NACK sin requeue |
| Payload malformado o campo faltante | Log ERROR · NACK sin requeue |

Los mensajes con NACK van a la Dead Letter Queue si el broker la tiene configurada.

---

## Deploy en Railway

1. Conectar el repositorio en Railway.
2. Railway detecta el `Dockerfile` automáticamente.
3. Configurar las seis variables de entorno en el panel de Railway
   (Settings → Variables).
4. Deploy.

No se necesita `docker-compose` ni configuración adicional.

---

## Logs

Formato canónico por notificación procesada:

```
INFO  FCM userId=uid123 groupId=grp1 event=ranking_changed result=SENT
WARN  FCM userId=uid456 groupId=grp1 event=streak_broken   result=SKIPPED_NO_TOKEN
WARN  FCM userId=uid789 groupId=grp1 event=challenge_ended result=SKIPPED_INVALID_TOKEN
```

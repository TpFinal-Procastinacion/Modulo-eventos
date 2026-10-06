# Módulo de Eventos

Servicio **headless** (sin puertos HTTP) que escucha cambios en Firestore y
publica eventos de dominio en RabbitMQ. Diseño completo en
[`CONSTITUTION.md`](./CONSTITUTION.md) y en las specs bajo
[`specs/`](./specs) — este README solo cubre cómo correrlo.

## Requisitos

- Java 21
- Maven 3.9+ (no hace falta si vas a usar Docker: el build de Maven corre
  dentro del propio `Dockerfile`)
- Un proyecto de Firebase con Firestore habilitado y una service account
  con rol de **solo lectura** sobre Firestore
- Un broker RabbitMQ accesible (local o remoto)

## Variables de entorno

Las seis están listadas, sin valores, en [`.env.example`](./.env.example).
Son todas obligatorias — ninguna tiene un valor por defecto real. Si falta
alguna, el proceso falla al arrancar con un mensaje que nombra la variable
exacta (ver más abajo), no se cuelga ni queda a medio iniciar.

```
FIREBASE_PROJECT_ID=mi-proyecto-firebase
FIREBASE_SERVICE_ACCOUNT_JSON=<JSON del service account, en Base64, en una sola línea>
RABBITMQ_HOST=localhost
RABBITMQ_PORT=5672
RABBITMQ_USER=guest
RABBITMQ_PASS=guest
```

Opcionales, solo para el aviso de racha en riesgo (`streak_at_risk`):

| Variable | Por defecto | Qué hace |
|---|---|---|
| `STREAK_AT_RISK_ENABLED` | `false` | `true` activa el chequeo periódico |
| `STREAK_AT_RISK_HOUR` | `20` | hora desde la que se avisa |
| `STREAK_AT_RISK_ZONE` | `America/Argentina/Buenos_Aires` | zona horaria para "hoy" y la hora |
| `STREAK_AT_RISK_INTERVAL_MS` | `900000` (15 min) | cada cuánto se revisa |

`FIREBASE_SERVICE_ACCOUNT_JSON` se arma a partir del archivo JSON que
descarga la consola de Firebase (**Configuración del proyecto → Cuentas de
servicio → Generar nueva clave privada**), codificado en Base64 de una sola
línea:

```bash
base64 -w 0 service-account.json      # Linux
base64 -i service-account.json        # macOS
```

## Correr local (sin Docker)

```bash
export FIREBASE_PROJECT_ID=...
export FIREBASE_SERVICE_ACCOUNT_JSON=...
export RABBITMQ_HOST=...
export RABBITMQ_PORT=...
export RABBITMQ_USER=...
export RABBITMQ_PASS=...

mvn spring-boot:run
```

Alternativa copiando el archivo de ejemplo y cargándolo en el shell:

```bash
cp .env.example .env
# completar .env con valores reales
set -a; source .env; set +a
mvn spring-boot:run
```

## Correr los tests

```bash
mvn test
```

## Build y run con Docker

`Dockerfile` es multi-stage: una etapa `build` con Maven + JDK que compila
y empaqueta el jar, y una etapa final que solo lleva el JRE y el jar — sin
Maven ni JDK de build en la imagen que se corre.

```bash
docker build -t mtn-eventos .

docker run --rm \
  -e FIREBASE_PROJECT_ID=... \
  -e FIREBASE_SERVICE_ACCOUNT_JSON=... \
  -e RABBITMQ_HOST=... \
  -e RABBITMQ_PORT=... \
  -e RABBITMQ_USER=... \
  -e RABBITMQ_PASS=... \
  mtn-eventos
```

O pasando el archivo completo:

```bash
docker run --rm --env-file .env mtn-eventos
```

No hay `docker-compose.yml` — cada servicio (Eventos, Notificaciones) se
despliega y corre por separado, según `CONSTITUTION.md` §9.

## Qué pasa si falta una variable de entorno

El proceso falla rápido, con un mensaje claro que nombra la variable exacta
que falta, sin stack trace, y termina con código de salida distinto de
cero. Por ejemplo, sin `RABBITMQ_HOST`:

```
APPLICATION FAILED TO START

Description:

Falta la variable de entorno RABBITMQ_HOST

Action:

Configura esa variable de entorno (ver .env.example) y volve a iniciar la aplicacion.
```

## Sobre los puertos

Este servicio **no expone ningún puerto HTTP**. Es headless
(`WebApplicationType.NONE`): no hay endpoints REST, no hay Actuator, no hay
ningún `EXPOSE` en el `Dockerfile`. Si la plataforma de despliegue exige un
healthcheck, tiene que configurarse como chequeo de proceso, no como
chequeo HTTP contra un puerto que no existe.

## Arquitectura, en una línea

```
Firestore → [Módulo de Eventos] → RabbitMQ → [Módulo de Notificaciones] → FCM
```

Seis `SnapshotListener` de Firestore (ranking de grupos, cierre e inicio de
desafíos, corte e hitos de racha, altas de miembros) detectan transiciones de
estado ya persistidas y las publican en las colas `ranking_changed`,
`challenge_ended`, `streak_broken`, `challenge_started`, `member_joined` y
`streak_milestone`. Un chequeo periódico opcional publica `streak_at_risk`
(ver [`ARQUITECTURA.md`](./ARQUITECTURA.md)). Detalle completo en
[`specs/001-modulo-eventos/spec.md`](./specs/001-modulo-eventos/spec.md) y
las specs de componente bajo `specs/002-event-publisher/`,
`specs/003-estado-previo/` y `specs/004-listeners/`.

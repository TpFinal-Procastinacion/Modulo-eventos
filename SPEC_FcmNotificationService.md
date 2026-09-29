# Spec: FcmNotificationService

Ubicación: `com.antiprocrastinacion.notificaciones.service.FcmNotificationService`

---

## Responsabilidad

Único punto de contacto con `FirebaseMessaging`. Ningún otro componente del
servicio llama a FCM directamente.

---

## Firma pública

```java
boolean send(String fcmToken, String title, String body);
```

---

## Construcción del objeto Message

Construye un `com.google.firebase.messaging.Message` con:

```java
Message message = Message.builder()
    .setNotification(Notification.builder()
        .setTitle(title)
        .setBody(body)
        .build())
    .setToken(fcmToken)
    .build();
```

No agrega data payload, prioridad ni TTL. Esos campos están fuera del alcance
de este servicio.

---

## Caso exitoso

Llama a `FirebaseMessaging.getInstance().send(message)`.

- **Devuelve:** `true`.
- **No loguea** en este nivel.

Motivo: `send()` solo recibe token, título y cuerpo. No conoce `userId`,
`groupId` ni `event`, que son los campos requeridos por el formato de log
canónico de CONSTITUTION §8. El log `[INFO] FCM ... result=SENT` es
responsabilidad del consumidor, que sí los tiene.

---

## Regla transversal a todos los errores

El método captura toda excepción, loguea y devuelve `false`.
**Nunca relanza. Nunca propaga.**

### Forma exacta de loguear sin stack trace

```java
log.warn("FCM ... token={} error={}", fcmToken, ex.getMessage());
```

Se usa `ex.getMessage()`. **No** se pasa `ex` como último argumento al
logger. SLF4J detecta un `Throwable` como último argumento y vuelca el stack
trace completo; `ex.getMessage()` imprime solo el mensaje.
Esto cumple la prohibición de CONSTITUTION §7: "Nunca exponer stack traces".

---

## Comportamiento por tipo de error

### UNREGISTERED

El token existió pero fue revocado: app desinstalada, token rotado por FCM.

**Detección:**
```java
ex instanceof FirebaseMessagingException
    && MessagingErrorCode.UNREGISTERED.equals(ex.getMessagingErrorCode())
```

| | |
|---|---|
| Devuelve | `false` |
| Log | `WARN` — `"FCM token unregistered token={}"` |
| Reintento | No |

Reintento no corresponde: el token es irrecuperable; reintentar produce el
mismo error. CONSTITUTION §1 lo prohíbe explícitamente.

---

### INVALID_ARGUMENT

El string `fcmToken` no tiene el formato esperado por FCM: vacío, truncado,
o que nunca fue un token real.

**Detección:**
```java
ex instanceof FirebaseMessagingException
    && MessagingErrorCode.INVALID_ARGUMENT.equals(ex.getMessagingErrorCode())
```

| | |
|---|---|
| Devuelve | `false` |
| Log | `WARN` — `"FCM invalid token format token={}"` |
| Reintento | No |

Un token malformado no se vuelve válido solo. Misma razón que UNREGISTERED.

> Distinción con `SKIPPED_NO_TOKEN` (CONSTITUTION §8): ese resultado se
> emite cuando el token está ausente en Firestore, antes de llamar a
> `FcmNotificationService`. `INVALID_ARGUMENT` ocurre cuando el token existe
> pero FCM lo rechaza. Ambos devuelven `false`; el consumidor elige qué
> loguear según cuál situación ocurrió.

---

### Errores de red o de cuota

Incluye `QUOTA_EXCEEDED`, `UNAVAILABLE`, timeouts de red, e `IOException`
subyacentes envueltas en la excepción del SDK.

**Detección:** cualquier `FirebaseMessagingException` cuyo `getMessagingErrorCode()`
no sea `UNREGISTERED` ni `INVALID_ARGUMENT`, más cualquier `IOException`.

| | |
|---|---|
| Devuelve | `false` |
| Log | `WARN` — `"FCM send failed token={} error={}"` |
| Reintento | No, dentro de este método |

**Por qué no reintenta acá:**

1. Este método no tiene estado para rastrear cuántos reintentos ya hizo.
2. El reintento ante errores transitorios es responsabilidad de la
   infraestructura de mensajería (DLQ en RabbitMQ), no de la capa de envío.
3. Un retry con delay dentro del método bloquearía el hilo del consumidor
   e impediría procesar los mensajes de los demás destinatarios.
4. Agregar reintentos cambiaría la semántica del retorno: `false` dejaría de
   significar "fallé al intentarlo" para significar "fallé tras N intentos",
   lo que oculta información al consumidor.

Si en el futuro se necesita retry de red, se implementa con un
`RetryTemplate` por encima de esta capa, no dentro de ella.

---

### Cualquier otro error inesperado

Cualquier `Throwable` que escape los casos anteriores: bug en el SDK,
`NullPointerException`, error de classpath, etc.

| | |
|---|---|
| Devuelve | `false` |
| Log | `ERROR` — `"FCM unexpected error token={} error={}"` |
| Reintento | No |

Se usa `ERROR` (no `WARN`) porque es un estado que no debería ocurrir. El
nivel diferenciado permite alertar sobre errores sistémicos sin confundirlos
con tokens inválidos normales.

---

## Por qué boolean y no un enum

Los consumidores necesitan exactamente **una decisión**: ¿sigo con el
siguiente destinatario? No necesitan saber por qué falló FCM para tomar esa
decisión.

El detalle del error vive en el log, no en el valor de retorno. Si un
consumidor recibiera `FCM_UNREGISTERED` vs `FCM_NETWORK_ERROR`, actuaría
igual en ambos casos: ACK y continuar. Un enum agregaría complejidad sin
modificar ningún `if` en ningún consumidor.

El único caso donde un enum agregaría valor sería si algún error debiera
causar NACK, pero eso está prohibido por CONSTITUTION §7: "Las excepciones
de FCM nunca se propagan fuera del consumidor" y "Un token inválido no es
motivo de NACK".

---

## Resumen de comportamientos

| Situación | Devuelve | Log nivel | Mensaje |
|---|---|---|---|
| FCM aceptó el mensaje | `true` | — | _(sin log)_ |
| Token revocado (UNREGISTERED) | `false` | WARN | `FCM token unregistered token={}` |
| Token malformado (INVALID_ARGUMENT) | `false` | WARN | `FCM invalid token format token={}` |
| Error de red o cuota | `false` | WARN | `FCM send failed token={} error={}` |
| Error inesperado | `false` | ERROR | `FCM unexpected error token={} error={}` |

En todos los casos de error: `ex.getMessage()`, nunca `ex` como argumento.

---

## Lo que este servicio NO hace

- No lee Firestore.
- No decide a quién notificar.
- No arma el texto de la notificación (los recibe ya formados).
- No hace ACK ni NACK.
- No mantiene estado entre llamadas.
- No loguea `userId`, `groupId` ni `event` (no los conoce).

---

## Esquema de implementación

```java
@Service
@Slf4j
public class FcmNotificationService {

    public boolean send(String fcmToken, String title, String body) {
        try {
            Message message = Message.builder()
                .setNotification(Notification.builder()
                    .setTitle(title)
                    .setBody(body)
                    .build())
                .setToken(fcmToken)
                .build();
            FirebaseMessaging.getInstance().send(message);
            return true;
        } catch (FirebaseMessagingException ex) {
            MessagingErrorCode code = ex.getMessagingErrorCode();
            if (MessagingErrorCode.UNREGISTERED.equals(code)) {
                log.warn("FCM token unregistered token={}", fcmToken);
            } else if (MessagingErrorCode.INVALID_ARGUMENT.equals(code)) {
                log.warn("FCM invalid token format token={}", fcmToken);
            } else {
                log.warn("FCM send failed token={} error={}", fcmToken, ex.getMessage());
            }
            return false;
        } catch (Exception ex) {
            log.error("FCM unexpected error token={} error={}", fcmToken, ex.getMessage());
            return false;
        }
    }
}
```

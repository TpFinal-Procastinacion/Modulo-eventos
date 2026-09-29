# Spec: FirestoreReadRepository

Ubicación: `com.antiprocrastinacion.notificaciones.repository.FirestoreReadRepository`

> **Nota de nomenclatura:** CONSTITUTION §9 lista `FirestoreUserRepository.java`.
> Ese nombre es demasiado estrecho: `getChallengeWinner` lee de la
> subcolección `challenges`, no de usuarios. `FirestoreReadRepository` describe
> mejor la responsabilidad real. La CONSTITUTION debe actualizarse para
> reflejar este nombre.

---

## Responsabilidad

Única clase del servicio que toca Firestore. Ningún consumidor lee documentos
directamente. Solo lectura — nunca escribe.

---

## Firmas públicas

```java
Optional<String> getFcmToken(String userId);
Optional<String> getChallengeWinner(String groupId, String challengeId);
```

---

## Invariante de diseño: ausencia ≠ falla

| Situación | Resultado |
|---|---|
| Documento ausente, campo ausente, valor vacío | `Optional.empty()` |
| Falla de conexión con Firestore | Se propaga la excepción |

**Motivo:** el consumidor hace ACK ante token ausente (reintentar no lo va a
arreglar) y NACK ante Firestore caído (reintentar sí puede servir). Si ambos
casos devolvieran `empty`, esa distinción sería imposible. Si ambos lanzaran
excepción, los tokens legítimamente ausentes causarían NACK innecesarios.

---

## Por qué `Optional` y no `null`

`Optional` hace que la ausencia sea explícita en el tipo: un llamador que no
maneja el caso ausente no compila. `null` no tiene semántica propia — no dice
si el dato no existía o si hubo un error. Acá hay tres casos distintos con
semántica diferente: valor presente, ausente y error (excepción); `Optional`
más excepción los separa sin ambigüedad.

---

## Qué excepción se propaga ante falla de infraestructura

`ApiFuture.get()` del SDK de Firestore puede lanzar `ExecutionException`
(error remoto) e `InterruptedException` (hilo interrumpido). Ambas son
excepciones checked que no forman parte del contrato de la interfaz.

**Regla:** ambas se capturan y se re-lanzan como `RuntimeException`
preservando la causa original:

```java
} catch (ExecutionException e) {
    throw new RuntimeException("Firestore read failed", e);
} catch (InterruptedException e) {
    Thread.currentThread().interrupt();
    throw new RuntimeException("Firestore read interrupted", e);
}
```

El consumidor captura `RuntimeException` para hacer NACK. El tipo concreto
es `RuntimeException` (no un tipo custom) porque no hay lógica de decisión
diferenciada por subtipo de error de Firestore — el consumidor solo necesita
saber "Firestore falló" para decidir NACK.

---

## Regla dura: solo lectura

Ningún método puede invocar `set()`, `update()`, `delete()`, `batch()` ni
`transaction()` sobre ningún objeto Firestore. CONSTITUTION §6 ("este
servicio nunca escribe en Firestore") es absoluta. Un code review que vea
alguna de esas llamadas en esta clase es un bug de diseño.

---

## Método: `getFcmToken`

### Ruta y campo

```
/users/{userId}
  campo leído: fcmToken   (String)
```

### Comportamientos

| Situación | Devuelve | Log |
|---|---|---|
| `fcmToken` existe y tiene valor no-vacío | `Optional.of(token)` | — |
| El documento `/users/{userId}` no existe | `Optional.empty()` | WARN |
| El documento existe pero no tiene el campo `fcmToken` | `Optional.empty()` | WARN |
| El campo existe pero su valor es `null`, `""` o solo blancos | `Optional.empty()` | WARN |
| Falla de conexión con Firestore | lanza `RuntimeException` | — |

Los tres casos de ausencia producen el mismo resultado (`Optional.empty()`)
porque el tratamiento del consumidor es idéntico: ACK y no enviar.

**Mensajes de log para cada caso de ausencia** (todos nivel WARN):

```
Firestore document not found userId={userId}
FCM token absent userId={userId}
FCM token blank userId={userId}
```

> El tercer caso (campo con valor vacío) indica dato corrompido en Firestore:
> se almacenó un string vacío donde debería haber un token. Se loguea con un
> mensaje diferenciado para poder distinguirlo en los logs si fuera necesario
> investigarlo.

**Sin log en el caso exitoso.** El consumidor loguea `result=SENT` o
`result=SKIPPED_*` con `userId` y `groupId` completos (CONSTITUTION §8);
el repositorio no los tiene todos.

**Sin log en el caso de excepción.** La excepción se propaga al consumidor,
que es quien conoce el contexto (`userId`, `groupId`, `event`) y puede formar
un log útil.

### Detección de ausencia en el SDK

```java
DocumentSnapshot doc = future.get();

if (!doc.exists()) {
    log.warn("Firestore document not found userId={}", userId);
    return Optional.empty();
}

String token = doc.getString("fcmToken");   // null si el campo no existe o es null

if (token == null && !doc.contains("fcmToken")) {
    log.warn("FCM token absent userId={}", userId);
    return Optional.empty();
}

if (!StringUtils.hasText(token)) {          // cubre null, "", "   "
    log.warn("FCM token blank userId={}", userId);
    return Optional.empty();
}

return Optional.of(token);
```

`doc.getString()` devuelve `null` tanto si el campo no existe como si su
valor es `null`. `doc.contains()` diferencia ambos casos solo para el log;
el valor de retorno es `empty` en los dos.

---

## Método: `getChallengeWinner`

### Ruta y campo

```
/groups/{groupId}/challenges/{challengeId}
  campo leído: winner   (String — userId del ganador)
```

### Comportamientos

| Situación | Devuelve | Log |
|---|---|---|
| `winner` existe y tiene valor no-vacío | `Optional.of(winnerId)` | — |
| El documento no existe | `Optional.empty()` | WARN |
| El documento existe pero no tiene el campo `winner` | `Optional.empty()` | WARN |
| El campo existe pero su valor es `null`, `""` o solo blancos | `Optional.empty()` | WARN |
| Falla de conexión con Firestore | lanza `RuntimeException` | — |

**Mensajes de log para cada caso de ausencia** (todos nivel WARN):

```
Firestore challenge not found groupId={groupId} challengeId={challengeId}
Challenge winner absent groupId={groupId} challengeId={challengeId}
Challenge winner blank groupId={groupId} challengeId={challengeId}
```

Misma lógica que `getFcmToken`: tres casos de ausencia, mismo resultado,
logs diferenciados para trazabilidad.

**Sin log en el caso exitoso ni en el de excepción**, por la misma razón que
en `getFcmToken`.

---

## Lo que este repositorio NO hace

- No envía notificaciones.
- No decide a quién notificar.
- No hace ACK ni NACK.
- No mantiene caché ni estado entre llamadas.
- No lee `displayName` (disponible en `/users/{userId}` según CONSTITUTION §5,
  pero no hay método que lo exponga porque ningún consumidor lo necesita para
  decidir; si se necesitara para logs, se añadiría un método dedicado).

---

## Esquema de implementación

```java
@Repository
@RequiredArgsConstructor
@Slf4j
public class FirestoreReadRepository {

    private final Firestore firestore;

    public Optional<String> getFcmToken(String userId) {
        try {
            DocumentSnapshot doc = firestore
                .collection("users")
                .document(userId)
                .get().get();

            if (!doc.exists()) {
                log.warn("Firestore document not found userId={}", userId);
                return Optional.empty();
            }

            String token = doc.getString("fcmToken");

            if (token == null && !doc.contains("fcmToken")) {
                log.warn("FCM token absent userId={}", userId);
                return Optional.empty();
            }

            if (!StringUtils.hasText(token)) {
                log.warn("FCM token blank userId={}", userId);
                return Optional.empty();
            }

            return Optional.of(token);

        } catch (ExecutionException e) {
            throw new RuntimeException("Firestore read failed userId=" + userId, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Firestore read interrupted userId=" + userId, e);
        }
    }

    public Optional<String> getChallengeWinner(String groupId, String challengeId) {
        try {
            DocumentSnapshot doc = firestore
                .collection("groups")
                .document(groupId)
                .collection("challenges")
                .document(challengeId)
                .get().get();

            if (!doc.exists()) {
                log.warn("Firestore challenge not found groupId={} challengeId={}", groupId, challengeId);
                return Optional.empty();
            }

            String winner = doc.getString("winner");

            if (winner == null && !doc.contains("winner")) {
                log.warn("Challenge winner absent groupId={} challengeId={}", groupId, challengeId);
                return Optional.empty();
            }

            if (!StringUtils.hasText(winner)) {
                log.warn("Challenge winner blank groupId={} challengeId={}", groupId, challengeId);
                return Optional.empty();
            }

            return Optional.of(winner);

        } catch (ExecutionException e) {
            throw new RuntimeException("Firestore read failed groupId=" + groupId
                + " challengeId=" + challengeId, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Firestore read interrupted groupId=" + groupId
                + " challengeId=" + challengeId, e);
        }
    }
}
```

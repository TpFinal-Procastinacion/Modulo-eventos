package com.mtn.eventos.config;

import com.google.cloud.firestore.Firestore;
import com.google.firebase.FirebaseApp;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FirebaseConfigTest {

    @AfterEach
    void clearInitializedFirebaseApps() {
        for (FirebaseApp app : List.copyOf(FirebaseApp.getApps())) {
            app.delete();
        }
    }

    @Test
    void missingProjectIdThrowsWithVariableName() {
        FirebaseConfig config = new FirebaseConfig("", fakeServiceAccountJsonBase64());

        assertThatThrownBy(config::firebaseApp)
                .isInstanceOf(MissingEnvironmentVariableException.class)
                .hasMessageContaining("FIREBASE_PROJECT_ID");
    }

    @Test
    void missingServiceAccountJsonThrowsWithVariableName() {
        FirebaseConfig config = new FirebaseConfig("test-project", "");

        assertThatThrownBy(config::firebaseApp)
                .isInstanceOf(MissingEnvironmentVariableException.class)
                .hasMessageContaining("FIREBASE_SERVICE_ACCOUNT_JSON");
    }

    @Test
    void validVariablesInitializeFirebaseAppAndFirestoreBean() throws IOException {
        FirebaseConfig config = new FirebaseConfig("test-project", fakeServiceAccountJsonBase64());

        FirebaseApp app = config.firebaseApp();
        Firestore firestore = config.firestore(app);

        assertThat(app).isNotNull();
        assertThat(firestore).isNotNull();
    }

    @Test
    void resolvingFirebaseAppTwiceDoesNotThrow() throws IOException {
        FirebaseConfig config = new FirebaseConfig("test-project", fakeServiceAccountJsonBase64());

        FirebaseApp first = config.firebaseApp();
        FirebaseApp second = config.firebaseApp();

        assertThat(second).isSameAs(first);
    }

    private static String fakeServiceAccountJsonBase64() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair keyPair = generator.generateKeyPair();
            String privateKeyPem = "-----BEGIN PRIVATE KEY-----\n"
                    + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8))
                            .encodeToString(keyPair.getPrivate().getEncoded())
                    + "\n-----END PRIVATE KEY-----\n";

            String json = "{\n"
                    + "  \"type\": \"service_account\",\n"
                    + "  \"project_id\": \"test-project\",\n"
                    + "  \"private_key_id\": \"test-key-id\",\n"
                    + "  \"private_key\": \"" + privateKeyPem.replace("\n", "\\n") + "\",\n"
                    + "  \"client_email\": \"test@test-project.iam.gserviceaccount.com\",\n"
                    + "  \"client_id\": \"123456789\",\n"
                    + "  \"auth_uri\": \"https://accounts.google.com/o/oauth2/auth\",\n"
                    + "  \"token_uri\": \"https://oauth2.googleapis.com/token\",\n"
                    + "  \"auth_provider_x509_cert_url\": \"https://www.googleapis.com/oauth2/v1/certs\",\n"
                    + "  \"client_x509_cert_url\": "
                    + "\"https://www.googleapis.com/robot/v1/metadata/x509/test%40test-project.iam.gserviceaccount.com\"\n"
                    + "}\n";

            return Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("No se pudo generar el fixture de service account de prueba", e);
        }
    }
}

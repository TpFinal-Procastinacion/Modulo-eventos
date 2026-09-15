package com.mtn.eventos.config;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.cloud.firestore.Firestore;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.cloud.FirestoreClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Base64;

@Configuration
public class FirebaseConfig {

    private final String projectId;
    private final String serviceAccountJsonBase64;

    public FirebaseConfig(
            @Value("${firebase.project-id:}") String projectId,
            @Value("${firebase.service-account-json:}") String serviceAccountJsonBase64) {
        this.projectId = projectId;
        this.serviceAccountJsonBase64 = serviceAccountJsonBase64;
    }

    @Bean
    public FirebaseApp firebaseApp() throws IOException {
        requireNonBlank(projectId, "FIREBASE_PROJECT_ID");
        requireNonBlank(serviceAccountJsonBase64, "FIREBASE_SERVICE_ACCOUNT_JSON");

        if (!FirebaseApp.getApps().isEmpty()) {
            return FirebaseApp.getInstance();
        }

        byte[] decoded = Base64.getDecoder().decode(serviceAccountJsonBase64);
        try (InputStream credentialsStream = new ByteArrayInputStream(decoded)) {
            FirebaseOptions options = FirebaseOptions.builder()
                    .setCredentials(GoogleCredentials.fromStream(credentialsStream))
                    .setProjectId(projectId)
                    .build();
            return FirebaseApp.initializeApp(options);
        }
    }

    @Bean
    public Firestore firestore(FirebaseApp firebaseApp) {
        return FirestoreClient.getFirestore(firebaseApp);
    }

    private static void requireNonBlank(String value, String environmentVariableName) {
        if (value == null || value.isBlank()) {
            throw new MissingEnvironmentVariableException(environmentVariableName);
        }
    }
}

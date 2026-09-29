package com.antiprocrastinacion.notificaciones.config;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.cloud.firestore.Firestore;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.cloud.FirestoreClient;
import com.google.firebase.messaging.FirebaseMessaging;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.InputStream;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class FirebaseConfigTest {

    private FirebaseConfig config;

    private static final String FAKE_BASE64 =
            Base64.getEncoder().encodeToString("{\"type\":\"service_account\"}".getBytes());

    @BeforeEach
    void setUp() {
        config = new FirebaseConfig();
    }

    @Test
    void firebaseApp_throwsClearError_whenProjectIdMissing() {
        ReflectionTestUtils.setField(config, "projectId", "");
        ReflectionTestUtils.setField(config, "serviceAccountJsonBase64", FAKE_BASE64);

        assertThatThrownBy(() -> config.firebaseApp())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("FIREBASE_PROJECT_ID");
    }

    @Test
    void firebaseApp_throwsClearError_whenServiceAccountMissing() {
        ReflectionTestUtils.setField(config, "projectId", "test-project");
        ReflectionTestUtils.setField(config, "serviceAccountJsonBase64", "");

        assertThatThrownBy(() -> config.firebaseApp())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("FIREBASE_SERVICE_ACCOUNT_JSON");
    }

    @Test
    void firebaseApp_returnsExistingInstance_whenAlreadyInitialized() throws Exception {
        ReflectionTestUtils.setField(config, "projectId", "test-project");
        ReflectionTestUtils.setField(config, "serviceAccountJsonBase64", FAKE_BASE64);

        FirebaseApp mockApp = mock(FirebaseApp.class);

        try (MockedStatic<FirebaseApp> mockedApp = mockStatic(FirebaseApp.class)) {
            mockedApp.when(FirebaseApp::getApps).thenReturn(List.of(mockApp));
            mockedApp.when(FirebaseApp::getInstance).thenReturn(mockApp);

            FirebaseApp result = config.firebaseApp();

            assertThat(result).isEqualTo(mockApp);
            mockedApp.verify(FirebaseApp::getInstance);
            mockedApp.verify(() -> FirebaseApp.initializeApp(any(FirebaseOptions.class)), never());
        }
    }

    @Test
    void firebaseApp_initializesApp_whenNoExistingApp() throws Exception {
        ReflectionTestUtils.setField(config, "projectId", "test-project");
        ReflectionTestUtils.setField(config, "serviceAccountJsonBase64", FAKE_BASE64);

        FirebaseApp mockApp = mock(FirebaseApp.class);
        GoogleCredentials mockCreds = mock(GoogleCredentials.class);

        try (MockedStatic<FirebaseApp> mockedApp = mockStatic(FirebaseApp.class);
             MockedStatic<GoogleCredentials> mockedCreds = mockStatic(GoogleCredentials.class)) {

            mockedApp.when(FirebaseApp::getApps).thenReturn(List.of());
            mockedApp.when(() -> FirebaseApp.initializeApp(any(FirebaseOptions.class)))
                    .thenReturn(mockApp);
            mockedCreds.when(() -> GoogleCredentials.fromStream(any(InputStream.class)))
                    .thenReturn(mockCreds);

            FirebaseApp result = config.firebaseApp();

            assertThat(result).isEqualTo(mockApp);
            mockedApp.verify(() -> FirebaseApp.initializeApp(any(FirebaseOptions.class)));
        }
    }

    @Test
    void firestore_builtPassingFirebaseApp() {
        FirebaseApp mockApp = mock(FirebaseApp.class);
        Firestore mockFirestore = mock(Firestore.class);

        try (MockedStatic<FirestoreClient> mockedClient = mockStatic(FirestoreClient.class)) {
            mockedClient.when(() -> FirestoreClient.getFirestore(mockApp))
                    .thenReturn(mockFirestore);

            Firestore result = config.firestore(mockApp);

            assertThat(result).isEqualTo(mockFirestore);
            // verifica que se usó el overload con FirebaseApp explícito, no el sin parámetros
            mockedClient.verify(() -> FirestoreClient.getFirestore(mockApp));
            mockedClient.verify(FirestoreClient::getFirestore, never());
        }
    }

    @Test
    void firebaseMessaging_builtFromFirebaseApp() {
        FirebaseApp mockApp = mock(FirebaseApp.class);
        FirebaseMessaging mockMessaging = mock(FirebaseMessaging.class);

        try (MockedStatic<FirebaseMessaging> mockedMessaging = mockStatic(FirebaseMessaging.class)) {
            mockedMessaging.when(() -> FirebaseMessaging.getInstance(mockApp))
                    .thenReturn(mockMessaging);

            FirebaseMessaging result = config.firebaseMessaging(mockApp);

            assertThat(result).isEqualTo(mockMessaging);
            mockedMessaging.verify(() -> FirebaseMessaging.getInstance(mockApp));
        }
    }
}

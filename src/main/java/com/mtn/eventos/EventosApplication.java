package com.mtn.eventos;

import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.util.concurrent.CountDownLatch;

@SpringBootApplication
@EnableScheduling
public class EventosApplication {

    public static void main(String[] args) throws InterruptedException {
        new SpringApplicationBuilder(EventosApplication.class)
                .web(WebApplicationType.NONE)
                .run(args);

        // Sin servidor web ningún hilo no-daemon mantiene vivo el proceso: los listeners
        // de Firestore corren en hilos daemon y la JVM terminaría apenas vuelve main().
        // El shutdown hook de Spring cierra el contexto cuando llega SIGTERM/SIGINT.
        new CountDownLatch(1).await();
    }
}

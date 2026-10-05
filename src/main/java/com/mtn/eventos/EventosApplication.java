package com.mtn.eventos;

import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

@SpringBootApplication
public class EventosApplication {

    public static void main(String[] args) {
        new SpringApplicationBuilder(EventosApplication.class)
                .web(WebApplicationType.NONE)
                .run(args);
    }
}

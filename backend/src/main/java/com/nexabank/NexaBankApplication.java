package com.nexabank;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/** NexaBank REST API: Spring Boot, Spring Security and MySQL. */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class NexaBankApplication {

    public static void main(String[] args) {
        SpringApplication.run(NexaBankApplication.class, args);
    }
}

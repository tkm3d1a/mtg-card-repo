package com.tkforgeworks.cardworks;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Cardworks modular monolith.
 *
 * <p>Modules live in sibling packages ({@code reference}, {@code ingest}, {@code collection},
 * {@code valuation}, {@code auth}, {@code common}). Cross-module access goes through each
 * module's public services only; see the {@code package-info.java} of each module.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class CardworksApplication {

    public static void main(String[] args) {
        SpringApplication.run(CardworksApplication.class, args);
    }
}

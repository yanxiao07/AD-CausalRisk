package com.adcausalrisk.backend.patient;

import com.adcausalrisk.backend.BackendApplication;
import com.adcausalrisk.backend.config.ClockConfig;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

/** Launches a loopback-only H2 fixture for the browser regression. */
@TestConfiguration(proxyBeanMethods = false)
public class PatientCardBrowserFixture {

    public static void main(String[] args) {
        if (args.length != 2) throw new IllegalArgumentException("Expected clock file and local port");
        System.setProperty("patient.card.fixture.clock-file", Path.of(args[0]).toAbsolutePath().toString());
        new SpringApplicationBuilder(BackendApplication.class, PatientCardBrowserFixture.class).run(
                "--spring.profiles.active=card-browser-fixture",
                "--spring.config.location=classpath:/application.yml",
                "--server.address=127.0.0.1",
                "--server.port=" + Integer.parseInt(args[1]),
                "--spring.datasource.url=jdbc:h2:mem:adcr_card_browser;MODE=MySQL;DATABASE_TO_LOWER=TRUE;"
                        + "CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
                "--spring.datasource.username=sa",
                "--spring.datasource.password=",
                "--spring.datasource.driver-class-name=org.h2.Driver",
                "--spring.jpa.hibernate.ddl-auto=validate",
                "--memo.extraction.base-url=");
    }

    @Bean
    @Primary
    Clock browserFixtureClock() {
        return fileClock(Path.of(System.getProperty("patient.card.fixture.clock-file")), ClockConfig.BUSINESS_ZONE);
    }

    private static Clock fileClock(Path file, ZoneId zone) {
        return new Clock() {
            @Override
            public ZoneId getZone() { return zone; }

            @Override
            public Clock withZone(ZoneId newZone) { return fileClock(file, newZone); }

            @Override
            public Instant instant() {
                try {
                    return Instant.parse(Files.readString(file).trim());
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            }
        };
    }
}

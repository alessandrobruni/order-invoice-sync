package dev.orderinvoicesync;

import java.time.Clock;
import java.time.ZoneId;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class OrderInvoiceSyncApplication {

    public static void main(String[] args) {
        SpringApplication.run(OrderInvoiceSyncApplication.class, args);
    }

    // One clock for the invoice date, so tests and production agree on "today" and the year.
    @Bean
    Clock clock(@Value("${app.invoice.zone:Europe/Berlin}") ZoneId zone) {
        return Clock.system(zone);
    }
}

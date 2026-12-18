package dev.orderinvoicesync.accounting;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Connection to the fake accounting API (a DATEV stand-in). */
@ConfigurationProperties(prefix = "app.datev")
public record DatevProperties(
        String baseUrl,
        @DefaultValue("2s") Duration connectTimeout,
        @DefaultValue("5s") Duration readTimeout) {
}

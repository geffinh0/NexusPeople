package com.nexuspeople.shared;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("nexus")
public record NexusProperties(String dataKey, boolean cookieSecure, java.util.List<String> internalHosts, Bootstrap bootstrap, Assistant assistant,
                              @org.springframework.boot.context.properties.bind.DefaultValue("5120") long documentsQuotaMb) {
    /** @param dailyLimit perguntas por empresa em 24 horas */
    public record Assistant(String apiKey, String model, String baseUrl, int dailyLimit) {}
    public record Bootstrap(String email, String password) {}
}

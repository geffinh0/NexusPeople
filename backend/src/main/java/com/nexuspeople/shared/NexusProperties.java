package com.nexuspeople.shared;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("nexus")
public record NexusProperties(String dataKey, boolean cookieSecure, java.util.List<String> internalHosts, Bootstrap bootstrap) {
    public record Bootstrap(String email, String password) {}
}

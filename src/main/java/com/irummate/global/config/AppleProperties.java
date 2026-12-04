package com.irummate.global.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "apple")
@Getter
@Setter
public class AppleProperties {
    private String clientId;
    private String teamId;
    private String keyId;
    private String privateKey;
    private String tokenEncryptionKey;
    private String redirectUri;
}

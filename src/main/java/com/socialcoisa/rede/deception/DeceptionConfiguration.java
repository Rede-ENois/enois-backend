package com.socialcoisa.rede.deception;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Liga {@link DeceptionSettings} (prefixo `rede.deception`) ao contexto. */
@Configuration
@EnableConfigurationProperties(DeceptionSettings.class)
class DeceptionConfiguration {
}

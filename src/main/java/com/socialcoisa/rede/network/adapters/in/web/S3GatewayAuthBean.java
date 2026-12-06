package com.socialcoisa.rede.network.adapters.in.web;

import org.springframework.stereotype.Component;

import com.socialcoisa.rede.network.application.port.out.S3CredentialRepository;
import com.socialcoisa.rede.network.application.port.out.StorageCatalogRepository;
import com.socialcoisa.rede.shared.security.IpRateLimiter;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

import java.time.Clock;

/**
 * O bean do {@link S3GatewayAuth}. A regra está na classe; este invólucro existe porque os
 * colaboradores do gateway são pacote-privados e o Spring só os enxerga quando a classe de criação
 * é pública.
 */
@Component
public class S3GatewayAuthBean {

	private final S3GatewayAuth auth;

	S3GatewayAuthBean(S3CredentialRepository credentials, StorageCatalogRepository catalog,
			CurrentUserResolver currentUserResolver, IpRateLimiter tentativas, Clock clock) {
		this.auth = new S3GatewayAuth(credentials, catalog, currentUserResolver, tentativas, clock);
	}

	S3GatewayAuth gatewayAuth() {
		return auth;
	}

}
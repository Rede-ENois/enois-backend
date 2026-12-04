package com.socialcoisa.rede.network.adapters.in.web;

import com.socialcoisa.rede.network.application.StorageCatalogService;
import com.socialcoisa.rede.network.application.port.out.StorageCatalogRepository;

import org.springframework.stereotype.Component;

/**
 * O bean do {@link S3ObjectCopy}. A regra está na classe; este invólucro existe porque os
 * colaboradores do gateway são pacote-privados e o Spring só os enxerga quando a classe de criação
 * é pública.
 */
@Component
public class S3ObjectCopyBean {

	private final S3ObjectCopy copia;

	S3ObjectCopyBean(StorageCatalogRepository catalog, StorageCatalogService storage, S3GatewayAuthBean authBean) {
		this.copia = new S3ObjectCopy(catalog, storage, authBean.gatewayAuth());
	}

	S3ObjectCopy copia() {
		return copia;
	}

}
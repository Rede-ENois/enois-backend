package com.socialcoisa.rede.network.domain;

import java.time.Instant;

/**
 * Os dados que só existem para um nó {@link NodeKind#BROWSER}: a chave pública do dispositivo, o
 * que ele aceitou ceder e o que ele declarou saber fazer no navegador.
 *
 * <p>O estado e o dono continuam em {@code network_nodes}; este retrato é lido pela identidade do
 * navegador e pelo participante. A chave privada nunca chega aqui — o contrato só aceita JWK
 * público e a prova de posse é feita por assinatura.</p>
 */
public record BrowserNodeRecord(String nodeId, String ownerUserId, String displayName, NodeStatus status,
		String publicKeyX, String publicKeyY, String keyThumbprint, int storageMb, int bandwidthMbps,
		boolean processingEnabled, boolean storageEnabled, String capabilitiesJson, String runtimeVersion,
		Instant lastSeenAt, Instant createdAt) {

	public BrowserNodeRecord {
		if (nodeId == null || nodeId.isBlank() || ownerUserId == null || ownerUserId.isBlank()) {
			throw new IllegalArgumentException("No de navegador sem id ou dono.");
		}
		if (status == null) {
			throw new IllegalArgumentException("Status do no de navegador ausente.");
		}
		if (publicKeyX == null || publicKeyX.isBlank() || publicKeyY == null || publicKeyY.isBlank()
				|| keyThumbprint == null || keyThumbprint.isBlank()) {
			throw new IllegalArgumentException("Chave do dispositivo ausente.");
		}
		if (storageMb < 0 || bandwidthMbps < 0) {
			throw new IllegalArgumentException("Limite negativo.");
		}
	}

	public BrowserNodeLimits limits() {
		return new BrowserNodeLimits(storageMb, bandwidthMbps, processingEnabled, storageEnabled);
	}

	/** A chave pública validada do dispositivo, reconstruída das coordenadas guardadas. */
	public BrowserDeviceKey deviceKey() {
		return BrowserDeviceKey.fromCoordinates(publicKeyX, publicKeyY);
	}
}

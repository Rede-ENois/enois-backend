package com.socialcoisa.rede.network.domain;

/**
 * O que o participante aceitou ceder do próprio navegador.
 *
 * <p>Na etapa de identidade estes números são o teto declarado para as etapas seguintes
 * (processamento e armazenamento cooperativos). O Control Plane guarda os dois consentimentos
 * separados — processar e armazenar são escolhas diferentes — e nenhum deles vira permissão de
 * tarefa ou de réplica por conta própria: a política do {@link NodeKind#BROWSER} continua sendo
 * quem autoriza.</p>
 */
public record BrowserNodeLimits(int storageMb, int bandwidthMbps, boolean processingEnabled,
		boolean storageEnabled) {

	public BrowserNodeLimits {
		if (storageMb < 0) {
			throw new IllegalArgumentException("Limite de armazenamento nao pode ser negativo.");
		}
		if (bandwidthMbps < 0) {
			throw new IllegalArgumentException("Limite de banda nao pode ser negativo.");
		}
	}
}

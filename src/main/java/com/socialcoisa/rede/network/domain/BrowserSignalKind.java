package com.socialcoisa.rede.network.domain;

/**
 * Tipo de mensagem de sinalização trocada entre dois nós {@code BROWSER}.
 *
 * <p>Só existem os três passos do estabelecimento WebRTC: oferta SDP, resposta SDP e candidato
 * ICE. Qualquer outro conteúdo (tarefa, fragmento, texto) é dado de aplicação e não pertence a
 * esta caixa — o Control Plane não é caminho de dados.</p>
 */
public enum BrowserSignalKind {

	OFFER,
	ANSWER,
	ICE;

	/** Lê o tipo sem aceitar variações: valor desconhecido é contrato inválido. */
	public static BrowserSignalKind parse(String raw) {
		if (raw == null || raw.isBlank()) {
			throw new IllegalArgumentException("Tipo de sinal ausente.");
		}
		for (BrowserSignalKind kind : values()) {
			if (kind.name().equals(raw.trim())) {
				return kind;
			}
		}
		throw new IllegalArgumentException("Tipo de sinal desconhecido.");
	}
}

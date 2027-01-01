package com.socialcoisa.rede.mentoring.domain;

/**
 * Como a sala de uma sessão é escolhida.
 *
 * <p>{@link #ENOIS_SESSION} é o padrão e não exige configuração nenhuma do mentor: cada sessão
 * ganha uma chamada P2P própria dentro do próprio Énóis. {@link #ENOIS_PERMANENT} usa uma sala
 * fixa do mentor, reaproveitada entre as sessões (útil para divulgar). {@link #CUSTOM} aponta para
 * uma sala externa — Meet, Zoom, o que o mentor já usa.
 *
 * <p>Os nomes antigos {@code EPAPO_*} e {@code JITSI_*} continuam sendo lidos do banco (linhas
 * gravadas antes da migração) e respondem como os equivalentes nativos.
 */
public enum RoomMode {

	ENOIS_SESSION,

	ENOIS_PERMANENT,

	CUSTOM;

	/** Modo gravado no banco; valor desconhecido (linha antiga ou escrita manual) volta ao padrão. */
	public static RoomMode fromStored(String raw) {
		if (raw == null || raw.isBlank()) {
			return ENOIS_SESSION;
		}
		String value = raw.trim();
		for (RoomMode mode : values()) {
			if (mode.name().equalsIgnoreCase(value)) {
				return mode;
			}
		}
		if (value.equalsIgnoreCase("EPAPO_SESSION") || value.equalsIgnoreCase("JITSI_SESSION")) {
			return ENOIS_SESSION;
		}
		if (value.equalsIgnoreCase("EPAPO_PERMANENT") || value.equalsIgnoreCase("JITSI_PERMANENT")) {
			return ENOIS_PERMANENT;
		}
		return ENOIS_SESSION;
	}

	/** true para salas hospedadas pelo próprio Énóis (mídia P2P entre os participantes). */
	public static boolean isNative(RoomMode mode) {
		return mode == ENOIS_SESSION || mode == ENOIS_PERMANENT;
	}

}

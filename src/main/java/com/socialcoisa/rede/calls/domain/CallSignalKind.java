package com.socialcoisa.rede.calls.domain;

import com.socialcoisa.rede.shared.web.ApiException;

/** Tipo de sinal trocado entre dois navegadores da mesma chamada. */
public enum CallSignalKind {
	OFFER, ANSWER, ICE;

	public static CallSignalKind parse(String raw) {
		if (raw == null || raw.isBlank()) {
			throw new ApiException(400, "INVALID_SIGNAL_KIND", "Tipo de sinal obrigatorio.");
		}
		try {
			return valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
		}
		catch (IllegalArgumentException invalid) {
			throw new ApiException(400, "INVALID_SIGNAL_KIND", "Tipo de sinal invalido.");
		}
	}
}

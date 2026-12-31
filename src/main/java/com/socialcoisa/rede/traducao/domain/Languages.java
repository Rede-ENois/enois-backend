package com.socialcoisa.rede.traducao.domain;

import java.util.Locale;
import java.util.Set;

import com.socialcoisa.rede.shared.web.ApiException;

/** Idiomas que o produto traduz e a conversão entre o locale do app e o código do LibreTranslate. */
public final class Languages {

	public static final Set<String> TARGETS = Set.of("pt-BR", "en", "es");

	private Languages() {
	}

	public static String normalizeTarget(String raw) {
		if (raw == null || raw.isBlank()) {
			throw new ApiException(400, "TARGET_LANGUAGE_REQUIRED", "Informe o idioma de destino.");
		}
		String value = raw.trim().replace('_', '-').toLowerCase(Locale.ROOT);
		if (value.equals("pt") || value.equals("pt-br")) {
			return "pt-BR";
		}
		if (value.equals("en") || value.equals("en-us") || value.equals("en-gb")) {
			return "en";
		}
		if (value.equals("es") || value.equals("es-es")) {
			return "es";
		}
		throw new ApiException(400, "INVALID_TARGET_LANGUAGE",
			"Idioma de destino não suportado. Use pt-BR, en ou es.");
	}

	/** Código aceito pelo LibreTranslate (Argos): "pt", "en" ou "es". */
	public static String toLibre(String locale) {
		return "pt-BR".equals(locale) ? "pt" : locale;
	}
}

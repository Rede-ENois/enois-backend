package com.socialcoisa.rede.traducao.application;

/**
 * Tradução de um post pronta para o card.
 *
 * @param content texto principal traduzido (blocos de código preservados byte a byte)
 * @param articleBody corpo do artigo traduzido, quando o post é ARTICLE; nulo nos demais
 * @param cached true quando veio do catálogo ou o post já estava no idioma de destino
 */
public record PostTranslation(String postId, String sourceLanguage, String targetLanguage, String content,
		String articleBody, boolean cached) {
}

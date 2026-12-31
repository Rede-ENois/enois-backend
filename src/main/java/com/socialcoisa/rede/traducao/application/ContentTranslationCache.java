package com.socialcoisa.rede.traducao.application;

import java.util.Optional;

/** Cache persistente de traduções, chaveado pelo hash do conteúdo e do destino. */
public interface ContentTranslationCache {

	Optional<CachedTranslation> find(String id);

	void save(String id, String contentType, String contentId, String targetLanguage, String contentHash,
			CachedTranslation translation);

	record CachedTranslation(String sourceLanguage, String content, String articleBody) {
	}
}

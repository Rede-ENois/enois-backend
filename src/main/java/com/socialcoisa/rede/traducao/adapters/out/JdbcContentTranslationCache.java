package com.socialcoisa.rede.traducao.adapters.out;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.Optional;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.socialcoisa.rede.traducao.application.ContentTranslationCache;

/** Catálogo de traduções em `content_translations` (chave = hash de tipo/id/destino/conteúdo). */
@Repository
class JdbcContentTranslationCache implements ContentTranslationCache {

	private final JdbcTemplate jdbc;
	private final Clock clock;

	JdbcContentTranslationCache(JdbcTemplate jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	@Override
	public Optional<CachedTranslation> find(String id) {
		return jdbc.query("""
			select source_language, translated_content, translated_article_body
			from content_translations where id = ?
			""", (rs, row) -> new CachedTranslation(rs.getString(1), rs.getString(2), rs.getString(3)), id)
			.stream().findFirst();
	}

	@Override
	public void save(String id, String contentType, String contentId, String targetLanguage, String contentHash,
			CachedTranslation translation) {
		try {
			jdbc.update("""
				insert into content_translations
				(id, content_type, content_id, target_language, content_hash, source_language,
				 translated_content, translated_article_body, created_at)
				values (?, ?, ?, ?, ?, ?, ?, ?, ?)
				""", id, contentType, contentId, targetLanguage, contentHash, translation.sourceLanguage(),
				translation.content(), translation.articleBody(), Timestamp.from(clock.instant()));
		}
		catch (DataIntegrityViolationException race) {
			// Outra requisição gravou a mesma chave ao mesmo tempo: o resultado é equivalente.
		}
	}
}

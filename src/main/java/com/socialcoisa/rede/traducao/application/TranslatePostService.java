package com.socialcoisa.rede.traducao.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.socialcoisa.rede.feed.application.PostView;
import com.socialcoisa.rede.feed.application.port.in.GetPostUseCase;
import com.socialcoisa.rede.feed.domain.UserId;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.traducao.domain.LanguageDetector;
import com.socialcoisa.rede.traducao.domain.Languages;
import com.socialcoisa.rede.traducao.domain.ProseProtector;

/**
 * Traduz o conteúdo de um post sob demanda, com cache por hash.
 *
 * O cliente só dispara a ação (botão "Traduzir" ou a preferência de tradução automática); o texto
 * vai para o LibreTranslate interno, nunca para um widget de terceiro no navegador. Antes de sair,
 * código, HTML, URLs e marcações são trocados por tokens; se a volta não preservar cada token, a
 * tradução é recusada em vez de publicar um post com código mutilado.
 */
@Service
public class TranslatePostService {

	private static final Logger LOG = LoggerFactory.getLogger(TranslatePostService.class);
	private static final String CONTENT_TYPE = "POST";

	private final GetPostUseCase posts;
	private final TranslationEngine engine;
	private final ContentTranslationCache cache;

	public TranslatePostService(GetPostUseCase posts, TranslationEngine engine, ContentTranslationCache cache) {
		this.posts = posts;
		this.engine = engine;
		this.cache = cache;
	}

	public PostTranslation translatePost(String postId, String rawTarget, UserId viewerId) {
		String target = Languages.normalizeTarget(rawTarget);
		PostView post = posts.getPost(postId, viewerId);
		String rawContent = post.content();
		String content = rawContent == null ? "" : rawContent;
		String articleBody = post.articleBody();
		String source = LanguageDetector.detect(content + " " + (articleBody == null ? "" : articleBody));
		if (target.equals(source)) {
			return new PostTranslation(post.id(), source, target, content, articleBody, true);
		}
		if (!engine.available()) {
			throw new ApiException(503, "TRANSLATION_UNAVAILABLE",
				"A tradução de postagens não está habilitada neste ambiente.");
		}
		String hash = hash(content, articleBody);
		String cacheId = hashId(CONTENT_TYPE, post.id(), target, hash);
		Optional<ContentTranslationCache.CachedTranslation> hit = cache.find(cacheId);
		if (hit.isPresent()) {
			ContentTranslationCache.CachedTranslation cached = hit.get();
			return new PostTranslation(post.id(), cached.sourceLanguage(), target, cached.content(),
				cached.articleBody(), true);
		}
		String translatedContent = translateField(content, source, target);
		String translatedBody = articleBody == null ? null : translateField(articleBody, source, target);
		ContentTranslationCache.CachedTranslation saved = new ContentTranslationCache.CachedTranslation(
			source, translatedContent, translatedBody);
		cache.save(cacheId, CONTENT_TYPE, post.id(), target, hash, saved);
		return new PostTranslation(post.id(), source, target, translatedContent, translatedBody, false);
	}

	private String translateField(String field, String source, String target) {
		if (field == null || field.isBlank()) {
			return field;
		}
		ProseProtector.ProtectedText protectedText = ProseProtector.protect(field);
		if (!ProseProtector.hasTranslatableProse(protectedText.text())) {
			return field;
		}
		String translated;
		try {
			translated = engine.translate(protectedText.text(), source, target);
		}
		catch (ApiException failure) {
			throw failure;
		}
		catch (RuntimeException failure) {
			LOG.warn("Falha ao chamar o motor de traducao: {}", failure.getClass().getSimpleName());
			throw new ApiException(502, "TRANSLATION_FAILED",
				"Não foi possível traduzir este post agora. Tente de novo em instantes.");
		}
		try {
			return protectedText.restore(translated);
		}
		catch (IllegalStateException mismatch) {
			LOG.warn("Motor de traducao alterou trecho protegido: {}", mismatch.getMessage());
			throw new ApiException(502, "TRANSLATION_FAILED",
				"A tradução não preservou o conteúdo protegido deste post.");
		}
	}

	private static String hash(String content, String articleBody) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			digest.update((content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
			digest.update((byte) 0);
			digest.update((articleBody == null ? "" : articleBody).getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest.digest());
		}
		catch (NoSuchAlgorithmException unavailable) {
			throw new IllegalStateException("SHA-256 indisponível", unavailable);
		}
	}

	private static String hashId(String type, String contentId, String target, String contentHash) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			digest.update((type + "|" + contentId + "|" + target + "|" + contentHash).getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest.digest());
		}
		catch (NoSuchAlgorithmException unavailable) {
			throw new IllegalStateException("SHA-256 indisponível", unavailable);
		}
	}
}

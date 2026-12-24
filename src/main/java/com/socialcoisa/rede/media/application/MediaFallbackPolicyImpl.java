package com.socialcoisa.rede.media.application;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.socialcoisa.rede.media.application.port.out.MediaFallbackPolicy;

/**
 * Regra do fallback publico de imagem (ver docs/MIDIA-FALLBACK-GITHUB.md).
 *
 * <p>Elegivel = imagem publica de conteudo publicado. O {@code purpose} e o marcador tecnico que o
 * backend ja usa para decidir quem pode ver a midia: {@code REPORT_CAPTURE} (captura de denuncia),
 * {@code PRIVATE_MESSAGE} (anexo de conversa, marcado no envio da mensagem) e qualquer coisa fora
 * da lista conheca de propositos publicos ficam de fora — o fallback nunca vira um caminho para
 * objeto privado, nem temporariamente. Capturas de denuncia (prefixo {@code reports/capture/}) e
 * paginas de PDF em analise ({@code paginas/}) sao negadas tambem pela chave, de forma redundante:
 * o objeto tem de passar por duas classificacoes independentes.</p>
 *
 * <p>Valores do processo: {@code rede.media.fallback.github.enabled} liga a funcionalidade;
 * {@code redeem.media.fallback.github.max-bytes} e o teto de arquivo que aceitamos mandar para o
 * GitHub; a latencia maxima da B7 em rota publica (1s imagem, 5s video) e o gatilho de fallback.</p>
 */
@Component
public class MediaFallbackPolicyImpl implements MediaFallbackPolicy {

	private static final Logger LOG = LoggerFactory.getLogger(MediaFallbackPolicyImpl.class);

	/**
	 * Propositos publicos: a lista e FECHADA de proposito. Adicionar proposito novo aqui e a
	 * unica forma de um objeto novo poder ir para o GitHub; o default de qualquer outro e NEGADO.
	 * Os nomes seguem o que o front ja manda (ver src/lib/use-media-upload.ts e o cadastro de
	 * figurinhas); {@code null} = post/comentario/mensagem legado, que hoje e o caminho de anexo
	 * de mensagem — por isso o envio de mensagem marca PRIVATE_MESSAGE (ver MessagingService).
	 */
	private static final java.util.Set<String> PUBLIC_PURPOSES = java.util.Set.of(
		"POST_IMAGE", "POST_VIDEO", "COMMENT_IMAGE", "AVATAR", "BANNER", "COVER", "BADGE",
		"GAME_ICON", "GAME_BANNER", "MENTOR_BANNER", "FIGURINHA", "EVENT_COVER", "GROUP_AVATAR",
		"GROUP_BANNER", "COMMUNITY_AVATAR", "COMMUNITY_COVER", "COMPANY_LOGO", "COMPANY_COVER",
		"JOB_LOGO", "VLOG_IMAGE", "PORTFOLIO_IMAGE", "BLOG_IMAGE", "COLAGEM_IMAGE");

	/** Prefixos de chave que NUNCA sao publicos. */
	private static final java.util.List<String> PRIVATE_PREFIXES = java.util.List.of("reports/capture/", "paginas/");

	private static final java.util.Set<String> PUBLIC_IMAGE_MIME_TYPES = java.util.Set.of(
		"image/jpeg", "image/png", "image/gif", "image/webp", "image/avif", "image/svg+xml");

	private final boolean enabled;
	private final long maxBytes;
	private final Duration imageLatencyLimit;
	private final Duration videoLatencyLimit;
	private final boolean hasCredential;

	public MediaFallbackPolicyImpl(
			@Value("${rede.media.fallback.github.enabled:false}") boolean enabled,
			@Value("${rede.media.fallback.github.max-bytes:5242880}") long maxBytes,
			@Value("${rede.media.fallback.github.image-latency-ms:1000}") long imageLatencyMs,
			@Value("${rede.media.fallback.github.video-latency-ms:5000}") long videoLatencyMs,
			@Value("${rede.media.fallback.github.token:}") String token,
			@Value("${rede.media.fallback.github.repo:}") String repo) {
		this.enabled = enabled;
		this.maxBytes = Math.max(0, maxBytes);
		this.imageLatencyLimit = Duration.ofMillis(Math.max(100, imageLatencyMs));
		this.videoLatencyLimit = Duration.ofMillis(Math.max(100, videoLatencyMs));
		this.hasCredential = StringUtils.hasText(token) && StringUtils.hasText(repo);
	}

	@Override
	public Verdict classify(String purpose, String objectKey, String mimeType, long bytes) {
		if (!StringUtils.hasText(purpose)) {
			// Sem proposito nao da para provar que o objeto e publico: negado.
			return Verdict.denied("missing-purpose");
		}
		if (objectKey != null) {
			// A chave privada e negada ANTES do proposito: e a barreira mais forte e tem de valer
			// mesmo que alguem passe um proposito publico novo com a chave de denuncia/pagina.
			for (String prefix : PRIVATE_PREFIXES) {
				if (objectKey.startsWith(prefix)) {
					return Verdict.denied("private-key-prefix");
				}
			}
		}
		String cleanPurpose = purpose.trim().toUpperCase(java.util.Locale.ROOT);
		if (!PUBLIC_PURPOSES.contains(cleanPurpose)) {
			return Verdict.denied("purpose-not-public");
		}
		if (objectKey == null || objectKey.isBlank()) {
			return Verdict.denied("missing-key");
		}
		if (mimeType == null || !PUBLIC_IMAGE_MIME_TYPES.contains(mimeType.trim().toLowerCase(java.util.Locale.ROOT))) {
			// O fallback e para IMAGEM publica; video/audio/PDF seguem so na B7.
			return Verdict.denied("not-public-image");
		}
		if (bytes <= 0) {
			return Verdict.denied("empty");
		}
		if (bytes > maxBytes) {
			return Verdict.denied("too-large-for-fallback");
		}
		return Verdict.allowed("public-purpose");
	}

	@Override
	public Duration primaryLatencyLimit(String mimeType) {
		String mime = mimeType == null ? "" : mimeType.trim().toLowerCase(java.util.Locale.ROOT);
		if (mime.startsWith("video/") || mime.startsWith("audio/")) {
			return videoLatencyLimit;
		}
		return imageLatencyLimit;
	}

	@Override
	public boolean available() {
		return enabled && hasCredential;
	}

	boolean enabled() {
		return enabled;
	}
}

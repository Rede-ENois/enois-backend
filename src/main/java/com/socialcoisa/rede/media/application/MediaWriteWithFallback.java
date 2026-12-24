package com.socialcoisa.rede.media.application;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import com.socialcoisa.rede.media.adapters.out.storage.MediaPrimaryStorageException;
import com.socialcoisa.rede.media.application.port.out.MediaAssetRepository;
import com.socialcoisa.rede.media.application.port.out.MediaFallbackPolicy;
import com.socialcoisa.rede.media.application.port.out.MediaObjectStore;
import com.socialcoisa.rede.media.application.port.out.PublicImageFallback;
import com.socialcoisa.rede.media.domain.MediaAsset;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Ponto unico de gravacao de objeto: tenta a B7 (primario) e, SOMENTE para imagem publica e
 * falha operacional elegivel, cai para o GitHub publico (fallback).
 *
 * <p>Segue docs/MIDIA-FALLBACK-GITHUB.md e a arquitetura existente: quem chega aqui e a rota
 * {@code PUT /api/storage/{chave}} e o envio de figurinha, ambos depois de sanitizacao e
 * moderacao. A barreira publico/privado e dupla e tecnica:</p>
 * <ol>
 * <li>{@link MediaFallbackPolicy} classifica purpose + prefixo + mime + tamanho: so imagem
 * publica de proposito conhecido passa; {@code privateContent} no asset (marcado no envio de
 * mensagem) e captura de denuncia e pagina de PDF em analise sao negados.</li>
 * <li>O fallback nunca e chamado para erro de validacao/negocio: so TIMEOUT, CONNECTION ou
 * UNAVAILABLE da B7 sao elegiveis; 4xx e falha desconhecida sobem como erro (comportamento
 * antigo).</li>
 * </ol>
 *
 * <p>Em rota publica (purpose publico e fallback disponivel) a gravacao na B7 corre com teto de
 * latencia: 1s para imagem e 5s para video/audio (configuravel). Se a B7 nao responder nesse
 * tempo, o envio segue para o GitHub sem esperar mais — a gravacao da B7 e cancelada.</p>
 */
@Service
public class MediaWriteWithFallback {

	private static final Logger LOG = LoggerFactory.getLogger(MediaWriteWithFallback.class);

	private final ObjectProvider<MediaObjectStore> storeProvider;
	private final MediaAssetRepository assets;
	private final MediaFallbackPolicy policy;
	private final ObjectProvider<PublicImageFallback> fallbackProvider;
	private final MediaUploadStageMetrics metrics;
	private final Clock clock;
	/** Executor da corrida de latencia: daemon, para nao travar o shutdown do pod. */
	private final ExecutorService raceExecutor = Executors.newCachedThreadPool(runnable -> {
		Thread thread = new Thread(runnable, "midia-fallback-corrida");
		thread.setDaemon(true);
		return thread;
	});

	public MediaWriteWithFallback(ObjectProvider<MediaObjectStore> storeProvider, MediaAssetRepository assets,
			MediaFallbackPolicy policy, ObjectProvider<PublicImageFallback> fallbackProvider,
			MediaUploadStageMetrics metrics, Clock clock) {
		this.storeProvider = storeProvider;
		this.assets = assets;
		this.policy = policy;
		this.fallbackProvider = fallbackProvider;
		this.metrics = metrics;
		this.clock = clock;
	}

	/** Resultado da gravacao: onde o objeto ficou e o endereco publico a usar. */
	public record Stored(MediaStorageProviderUsed provider, String cdnUrl) {
	}

	public enum MediaStorageProviderUsed {
		/** Gravado na B7 (primario). */
		B7,
		/** Gravado no fallback publico (GitHub/jsDelivr); cdnUrl e a URL imutavel. */
		GITHUB,
		/** Asset sem dono de storage (ex.: gravacao de pagina de PDF fora do proxy): nada foi gravado. */
		NONE
	}

	/**
	 * Grava o objeto do asset. Devolve o provedor efetivo; lança {@link ApiException} quando a
	 * gravacao falha (502 {@code MEDIA_STORAGE_WRITE_FAILED}), como antes do fallback.
	 *
	 * @param body os bytes ja sanitizados (a moderacao ja rodou). O stream e fechado se consumido
	 *             pelo primario; em caso de fallback sera lido de novo — por isso a rota passa os
	 *             bytes em memoria (o proxy le a requisicao para ByteArrayInputStream).
	 */
	public MediaStorageProviderUsed write(MediaAsset asset, String objectKey, String mimeType, long length,
			byte[] sanitizedBytes) {
		long startedAt = System.nanoTime();
		MediaObjectStore primary = storeProvider.getIfAvailable();
		if (primary == null) {
			throw new ApiException(503, "MEDIA_STORAGE_DISABLED", "Armazenamento de midia indisponivel.");
		}
		boolean privateContent = asset != null && asset.privateContent();
		MediaFallbackPolicy.Verdict verdict = policy.classify(asset == null ? null : asset.purpose(), objectKey,
			mimeType, length);
		PublicImageFallback fallback = fallbackProvider.getIfAvailable();
		boolean fallbackAvailable = policy.available() && fallback != null && fallback.available();
		boolean eligibleForFallback = verdict.eligible() && !privateContent && fallbackAvailable;
		// Captura de denuncia e pagina de PDF: a politica ja nega; redundancia explicita para o log.
		LOG.info("media_write_start objectKey={} mime={} bytes={} purpose={} privateContent={} fallbackEligible={}",
			objectKey, mimeType, length, asset == null ? null : asset.purpose(), privateContent, eligibleForFallback);

		if (eligibleForFallback) {
			return writePublicWithRace(asset, objectKey, mimeType, length, sanitizedBytes, primary, startedAt);
		}
		try {
			primary.write(objectKey, mimeType, length, new ByteArrayInputStream(sanitizedBytes));
			metrics.recordWrite("b7", "ok", startedAt);
			return MediaStorageProviderUsed.B7;
		}
		catch (RuntimeException failure) {
			MediaPrimaryStorageException classified = MediaPrimaryStorageException.classify(failure);
			metrics.recordWrite("b7", outcomeOf(classified), startedAt);
			logPrimaryFailure(objectKey, mimeType, length, classified, privateContent, verdict, fallbackAvailable);
			throw new ApiException(502, "MEDIA_STORAGE_WRITE_FAILED",
				"Nao foi possivel gravar a midia agora. Tente novamente em instantes.", failure);
		}
	}

	private MediaStorageProviderUsed writePublicWithRace(MediaAsset asset, String objectKey, String mimeType,
			long length, byte[] sanitizedBytes, MediaObjectStore primary, long startedAt) {
		long limitMs = policy.primaryLatencyLimit(mimeType).toMillis();
		CompletableFuture<Void> primaryFuture = CompletableFuture.runAsync(() -> primary.write(objectKey, mimeType,
			length, new ByteArrayInputStream(sanitizedBytes)), raceExecutor);
		boolean primaryFinished = false;
		try {
			primaryFuture.get(limitMs, TimeUnit.MILLISECONDS);
			primaryFinished = true;
			metrics.recordWrite("b7", "ok", startedAt);
			return MediaStorageProviderUsed.B7;
		}
		catch (TimeoutException slowPrimary) {
			// A B7 passou do teto de latencia: cancela e segue para o fallback. Se a escrita ainda
			// terminar depois, o objeto fica no bucket como copia — o cdnUrl aponta para o GitHub.
			primaryFuture.cancel(true);
			metrics.recordWrite("b7", "timeout", startedAt);
			LOG.warn("media_write_primary_slow objectKey={} mime={} limitMs={} -> fallback", objectKey, mimeType, limitMs);
			return tryFallback(asset, objectKey, mimeType, sanitizedBytes, "primary-slow", startedAt);
		}
		catch (java.util.concurrent.ExecutionException failed) {
			Throwable cause = failed.getCause();
			MediaPrimaryStorageException classified = MediaPrimaryStorageException.classify(
				cause instanceof RuntimeException runtime ? runtime : new IllegalStateException(cause));
			metrics.recordWrite("b7", outcomeOf(classified), startedAt);
			if (classified.eligibleForFallback()) {
				LOG.warn("media_write_primary_failed objectKey={} mime={} kind={} -> fallback", objectKey, mimeType,
					classified.kind());
				return tryFallback(asset, objectKey, mimeType, sanitizedBytes, classified.kind().name(), startedAt);
			}
			throw new ApiException(502, "MEDIA_STORAGE_WRITE_FAILED",
				"Nao foi possivel gravar a midia agora. Tente novamente em instantes.", cause);
		}
		catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			primaryFuture.cancel(true);
			throw new ApiException(502, "MEDIA_STORAGE_WRITE_FAILED",
				"Nao foi possivel gravar a midia agora. Tente novamente em instantes.", interrupted);
		}
		finally {
			if (!primaryFinished) {
				// Nao ha nada mais a fazer: o fallback ou o erro ja seguiu; o stream era em memoria.
			}
		}
	}

	private MediaStorageProviderUsed tryFallback(MediaAsset asset, String objectKey, String mimeType,
			byte[] sanitizedBytes, String primaryReason, long startedAt) {
		PublicImageFallback fallback = fallbackProvider.getIfAvailable();
		if (fallback == null || !fallback.available()) {
			metrics.recordWrite("github", "blocked", startedAt);
			LOG.warn("media_fallback_unavailable objectKey={} reason={}", objectKey, primaryReason);
			throw new ApiException(502, "MEDIA_STORAGE_WRITE_FAILED",
				"Nao foi possivel gravar a midia agora. Tente novamente em instantes.");
		}
		try {
			PublicImageFallback.StoredImage stored = fallback.store(objectKey, mimeType, sanitizedBytes);
			metrics.recordWrite("github", "ok", startedAt);
			persistFallback(asset, objectKey, stored, sanitizedBytes);
			LOG.info("media_fallback_success objectKey={} provider=github path={} commitSha={} cdnUrl=present",
				objectKey, stored.path(), stored.commitSha());
			return MediaStorageProviderUsed.GITHUB;
		}
		catch (PublicImageFallback.FallbackException failure) {
			metrics.recordWrite("github", outcomeOf(failure), startedAt);
			LOG.error("media_fallback_failed objectKey={} primaryReason={} kind={} cause={}", objectKey,
				primaryReason, failure.kind(), failure.getMessage());
			throw new ApiException(502, "MEDIA_STORAGE_WRITE_FAILED",
				"Nao foi possivel gravar a midia agora. Tente novamente em instantes.", failure);
		}
	}

	/** Grava no asset o provedor efetivo (GITHUB), caminho, commit, data e hash do conteudo. */
	private void persistFallback(MediaAsset asset, String objectKey, PublicImageFallback.StoredImage stored,
			byte[] bytes) {
		if (asset == null) {
			return;
		}
		String sha256 = sha256(bytes);
		MediaAsset fresh = assets.findById(asset.id()).orElse(asset);
		fresh.markFallbackStored(stored.path(), stored.commitSha(), stored.cdnUrl(), clock.instant(), sha256);
		assets.save(fresh);
		LOG.info("media_fallback_persisted mediaId={} provider=GITHUB path={} commitSha={} sha256={}", fresh.id(),
			stored.path(), stored.commitSha(), sha256);
	}

	private void logPrimaryFailure(String objectKey, String mimeType, long length, MediaPrimaryStorageException failure,
			boolean privateContent, MediaFallbackPolicy.Verdict verdict, boolean fallbackAvailable) {
		LOG.error("media_storage_write_failed objectKey={} mime={} bytes={} kind={} eligible={} privateContent={} "
			+ "fallbackAvailable={} verdict={} cause={}", objectKey, mimeType, length, failure.kind(),
			failure.eligibleForFallback(), privateContent, fallbackAvailable, verdict.reason(),
			failure.getClass().getName());
	}

	private static String outcomeOf(MediaPrimaryStorageException failure) {
		return switch (failure.kind()) {
			case TIMEOUT -> "timeout";
			case CONNECTION -> "connection";
			case UNAVAILABLE -> "unavailable";
			case AUTH -> "auth";
			case REJECTED -> "rejected";
			default -> "error";
		};
	}

	private static String outcomeOf(PublicImageFallback.FallbackException failure) {
		return switch (failure.kind()) {
			case AUTH -> "auth";
			case RATE_LIMITED -> "rate_limited";
			case CONNECTION -> "connection";
			case UNAVAILABLE -> "unavailable";
			case REJECTED -> "rejected";
			case CONFLICT -> "conflict";
			default -> "error";
		};
	}

	static String sha256(byte[] bytes) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			return HexFormat.of().formatHex(digest.digest(bytes));
		}
		catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
	}

	/** Le um InputStream ate o fim (limite opcional) para o fallback; usado nos testes e em chamadas diretas. */
	static byte[] readAll(InputStream body) {
		try {
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			body.transferTo(out);
			return out.toByteArray();
		}
		catch (IOException failure) {
			throw new IllegalStateException(failure);
		}
	}
}

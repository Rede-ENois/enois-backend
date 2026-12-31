package com.socialcoisa.rede.network.domain;

import java.time.Instant;

/**
 * Uma miniatura de mídia delegada a um nó {@code NODE_MEDIA} (fase 3).
 *
 * <p>Mesma autoridade do transcode ({@link MediaTranscodeJob}): o nó declara o que produziu, mas
 * o que fica gravado em {@code resultBytes}/{@code resultSha256} é o que o Control Plane
 * <b>mediu</b> no objeto. O estado é monotônico: {@code PENDING} → {@code VERIFIED} ou
 * {@code REJECTED}; rejeitado volta para a fila como nova tentativa da mesma tarefa.</p>
 */
public record MediaThumbnailJob(String mediaId, String sourceKey, String mimeType, long sourceBytes,
		String sourceSha256, String resultKey, Long resultBytes, String resultSha256, MediaJobStatus status,
		String taskId, String lastError, Instant createdAt, Instant verifiedAt) {

	public MediaThumbnailJob {
		if (mediaId == null || mediaId.isBlank()) {
			throw new IllegalArgumentException("Job de miniatura sem mediaId.");
		}
		if (status == null) {
			throw new IllegalArgumentException("Job de miniatura sem status.");
		}
	}

	/** A origem que o Control Plane fixou no pedido. */
	public MediaThumbnailSpec spec(long resultBudgetBytes) {
		return new MediaThumbnailSpec(mediaId, sourceKey, mimeType, sourceBytes, sourceSha256, resultKey,
			resultBudgetBytes);
	}

	public boolean verified() {
		return status == MediaJobStatus.VERIFIED;
	}

	/** O nó entregou um resultado que não confere com o que ele mesmo gravou. */
	public MediaThumbnailJob rejected(String reason) {
		return new MediaThumbnailJob(mediaId, sourceKey, mimeType, sourceBytes, sourceSha256, resultKey, resultBytes,
			resultSha256, MediaJobStatus.REJECTED, taskId, truncate(reason), createdAt, verifiedAt);
	}

	/** O resultado conferiu: hash e tamanho medidos batem com o que o nó declarou. */
	public MediaThumbnailJob verified(long bytes, String sha256, Instant now) {
		return new MediaThumbnailJob(mediaId, sourceKey, mimeType, sourceBytes, sourceSha256, resultKey, bytes, sha256,
			MediaJobStatus.VERIFIED, taskId, null, createdAt, now);
	}

	/** O nó falhou de forma retentável: a linha continua PENDING e guarda o motivo para o painel. */
	public MediaThumbnailJob failed(String reason) {
		return new MediaThumbnailJob(mediaId, sourceKey, mimeType, sourceBytes, sourceSha256, resultKey, resultBytes,
			resultSha256, MediaJobStatus.PENDING, taskId, truncate(reason), createdAt, verifiedAt);
	}

	private static String truncate(String text) {
		if (text == null) {
			return null;
		}
		return text.length() > 500 ? text.substring(0, 500) : text;
	}
}

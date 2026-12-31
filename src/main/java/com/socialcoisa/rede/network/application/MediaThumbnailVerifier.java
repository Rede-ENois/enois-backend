package com.socialcoisa.rede.network.application;

import com.socialcoisa.rede.network.domain.NetworkTask;

/**
 * Conferência do resultado de {@code MEDIA_THUMBNAIL}: espelha {@link MediaResultVerifier} para o
 * tipo próprio, com job próprio (V422), para as duas verificações não competirem pelo mesmo bean.
 */
public interface MediaThumbnailVerifier {

	MediaResultVerifier.Verification verify(NetworkTask task, String output);

	/** O nó declarou falha: guarda o motivo no job para o painel não perder o rastro. */
	void recordFailure(NetworkTask task, String error, boolean retryable);
}

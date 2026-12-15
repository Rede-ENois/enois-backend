package com.socialcoisa.rede.moderation.application.port.out;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.socialcoisa.rede.moderation.domain.MediaSafetyCheck;

/** Ledger da checagem de conteúdo explícito: uma linha por mídia, sem repetir trabalho. */
public interface MediaSafetyCheckRepository {

	Optional<MediaSafetyCheck> findById(String mediaId);

	MediaSafetyCheck save(MediaSafetyCheck check);

	/**
	 * Ids de imagem ainda não checadas, das mais recentes para as mais antigas. Só o que ainda
	 * existe e não foi apagado — checar mídia já removida não protege ninguém.
	 */
	List<String> findUncheckedMediaIdsSince(Instant since, int limit);

	/**
	 * Donos de mídia no ar enviada na janela que ainda têm algo sem veredito: imagem sem linha no
	 * ledger, ou PDF com folha sem linha. A varredura pergunta o resto por dono, porque documento
	 * recém-desenhado não se alcança por lista ordenada de mídia.
	 */
	List<String> findUncheckedOwnersSince(Instant since, int limit);

	/** Mídias com violação gravada na janela e ainda no ar, das mais recentes para as mais antigas. */
	List<String> findViolatorsSince(Instant since, int limit);

	/** Mídias já barradas, para o painel acompanhar o que a automação derrubou. */
	List<MediaSafetyCheck> findViolationsSince(Instant since, int limit);

	/**
	 * Documentos cuja peça foi decidida desde {@code notBefore} e que estão SEM folha esperando
	 * veredito. O que sai de uma leva não volta à próxima por render atrasado: a barreira já fechou o
	 * documento, e a página que o render gravar depois é removida em vez de reabri-lo.
	 */
	Set<String> settledDocumentIdsSince(Instant notBefore);
}
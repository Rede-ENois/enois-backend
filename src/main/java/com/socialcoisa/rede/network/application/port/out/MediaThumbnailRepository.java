package com.socialcoisa.rede.network.application.port.out;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import com.socialcoisa.rede.network.domain.MediaJobStatus;
import com.socialcoisa.rede.network.domain.MediaThumbnailJob;

/**
 * Estado das miniaturas delegadas a nós {@code NODE_MEDIA} (V422).
 *
 * <p>Escritas condicionais por estado, como {@link MediaJobRepository}: só uma tentativa marca
 * {@code VERIFIED} e um resultado rejeitado não sobrescreve um já verificado.</p>
 */
public interface MediaThumbnailRepository {

	Optional<MediaThumbnailJob> findByMediaId(String mediaId);

	Optional<MediaThumbnailJob> findByTaskId(String taskId);

	/** Cria a linha em PENDING. A PK é o mediaId: pedir de novo não duplica o job. */
	void create(MediaThumbnailJob job);

	/** Grava o que o Control Plane MEDIU do arquivo entregue; não muda o status. */
	int markMeasured(String mediaId, long resultBytes, String resultSha256);

	/** Marca verificada. Condicional: só grava se a linha ainda não estiver VERIFIED. */
	int markVerified(String mediaId, long resultBytes, String resultSha256, Instant now);

	/** Marca rejeitada com o motivo. Condicional: não rebaixa um job já verificado. */
	int markRejected(String mediaId, String reason, Instant now);

	/** Guarda o motivo de uma falha retentável sem mudar o estado. */
	int recordFailure(String mediaId, String reason);

	List<MediaThumbnailJob> listRecent(int limit);

	long countByStatus(MediaJobStatus status);
}

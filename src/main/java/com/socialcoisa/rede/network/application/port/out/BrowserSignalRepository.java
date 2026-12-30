package com.socialcoisa.rede.network.application.port.out;

import java.time.Instant;
import java.util.List;

/**
 * Caixa de entrada curta da sinalização WebRTC entre nós {@code BROWSER}.
 *
 * <p>O sinal só existe até ser retirado pelo destinatário ou expirar; não há histórico. O payload
 * é o SDP ou o candidato ICE, nunca dado de aplicação.</p>
 */
public interface BrowserSignalRepository {

	void insert(SignalRecord signal);

	/** Sinais ainda válidos do destinatário, mais antigos primeiro; {@code sessionId} nulo = todos. */
	List<SignalRecord> listPending(String toNodeId, String sessionId, Instant now, int limit);

	long countPending(String toNodeId, Instant now);

	/** Remove o sinal só se ele for do destinatário; devolve linhas apagadas (0 = não existe). */
	int deleteForTarget(String id, String toNodeId);

	/** Poda global de sinais vencidos; chamada oportunista antes de gravar. */
	int deleteExpired(Instant now);

	record SignalRecord(String id, String fromNodeId, String toNodeId, String sessionId, String kind,
			String payload, Instant createdAt, Instant expiresAt) {
	}
}

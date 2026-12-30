package com.socialcoisa.rede.network.domain;

import java.time.Instant;

/**
 * Disponibilidade classificada de um nó {@code BROWSER}, separada da capacidade declarada.
 *
 * <p>Capacidade (armazenamento, processamento, banda) é o que o participante se compromete a
 * ceder. Disponibilidade é se o navegador está no ar agora e pode ser usado — e um navegador pode
 * ter capacidade declarada e estar offline, ou estar no ar e ter retirado o consentimento de
 * processamento. A etapa E traz essa classificação para o painel de moderação e para a descoberta.</p>
 *
 * <p>A classificação considera o status do nó, o último heartbeat e a janela de "vivo"
 * ({@code staleAfter}), mas <b>não</b> consulta métricas de CPU/memória: um navegador com 99% de CPU
 * continua "ativo" se bateu coração, e o scheduler já trata a saturação por outro caminho.</p>
 */
public record BrowserAvailability(String nodeId, String status, String availability,
		Instant lastSeenAt, boolean alive) {

	/** Disponibilidade: o navegador está no ar e pode ser usado. */
	public static final String ACTIVE = "ACTIVE";

	/** O navegador existe e está ativo, mas sem heartbeat recente: pode estar em segundo plano. */
	public static final String BACKGROUND = "BACKGROUND";

	/** Sem heartbeat recente, ou suspenso/quarentenado: não responde a descoberta. */
	public static final String OFFLINE = "OFFLINE";

	/** Revogado: terminal, nunca mais responde. */
	public static final String REVOKED = "REVOKED";

	/** Classifica com base no status, último heartbeat e janela de vivo. */
	public static BrowserAvailability of(String nodeId, NodeStatus status, Instant lastSeenAt,
			Instant now, long staleAfterSeconds) {
		boolean alive = lastSeenAt != null
				&& lastSeenAt.isAfter(now.minusSeconds(staleAfterSeconds));

		String availability;
		switch (status) {
			case REVOKED -> availability = REVOKED;
			case ACTIVE -> availability = alive ? ACTIVE : BACKGROUND;
			case PAUSED, SUSPENDED, QUARANTINED -> availability = OFFLINE;
			default -> availability = OFFLINE;
		}

		return new BrowserAvailability(nodeId, status.name(), availability, lastSeenAt, alive);
	}
}

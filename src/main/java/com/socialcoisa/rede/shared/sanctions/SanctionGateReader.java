package com.socialcoisa.rede.shared.sanctions;

import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Leitura de sancao ativa para enforcement (publicar, comentar, logar).
 *
 * Fica em `shared` pelo mesmo motivo do {@code BlockedUsersReader}: feed e identidade precisam da
 * mesma resposta sem depender do modulo de moderacao, que e o dono da escrita.
 */
public interface SanctionGateReader {

	/** Conta com sancao ativa (restricao ou ban): nao publica nem comenta. */
	boolean restricted(String userId);

	/** Acesso normal bloqueado: SUSPENDED, BAN ou PERMABAN. */
	boolean banned(String userId);

	/** Suspensão ativa permite somente autenticação para a própria decisão e recurso. */
	boolean suspended(String userId);

	/** The banned among these accounts, for a list (the adapter answers in one query). */
	default Set<String> bannedAmong(Collection<String> userIds) {
		return userIds.stream().filter(this::banned).collect(Collectors.toSet());
	}

	/** Motivo da sancao ativa, para a mensagem ao usuario. Vazio quando livre. */
	Optional<String> activeReason(String userId);

	/**
	 * A sancao ativa com o que a mensagem ao usuario precisa: tipo (texto do enum), motivo,
	 * criacao e duracao explicita (quando escolhida no painel) para o prazo de revisao da
	 * suspensao. Vazia quando livre.
	 */
	Optional<ActiveSanctionSummary> activeSanctionOf(String userId);

	/** O que o enforcement precisa contar a quem é punido (tipo como texto do enum de dominio). */
	record ActiveSanctionSummary(String type, String reason, Instant createdAt, Integer durationDays) {
		public ActiveSanctionSummary(String type, String reason, Instant createdAt) {
			this(type, reason, createdAt, null);
		}
	}
}

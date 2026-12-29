package com.socialcoisa.rede.moderation.domain;

import java.time.Duration;
import java.time.Instant;

/**
 * Sancao de um usuario por moderacao. RESTRICTION trava publicar/comentar e pode ser revista
 * (recurso); SUSPENDED bloqueia o acesso normal e tem prazo de recurso (graca configurada ou
 * duracao explicita escolhida no painel administrativo) antes da conversao para BAN. BAN e
 * permanente e pode vir do recurso NEGADO por um humano.
 */
public record UserSanction(String id, String userId, String reportId, SanctionType type, String reason,
		SanctionStatus status, Instant createdAt, Instant removedAt, String removedBy, Integer durationDays) {

	/** Compatibilidade com o contrato anterior (sancoes sem duracao explicita). */
	public UserSanction(String id, String userId, String reportId, SanctionType type, String reason,
			SanctionStatus status, Instant createdAt, Instant removedAt, String removedBy) {
		this(id, userId, reportId, type, reason, status, createdAt, removedAt, removedBy, null);
	}

	public static UserSanction create(String id, String userId, String reportId, String reason, Instant now) {
		return new UserSanction(id, userId, reportId, SanctionType.RESTRICTION, reason, SanctionStatus.ACTIVE,
			now, null, null, null);
	}

	/** Suspensao com prazo: bloqueia como o BAN; sem recurso no prazo, vira BAN definitivo. */
	public static UserSanction suspended(String id, String userId, String reportId, String reason, Instant now) {
		return suspended(id, userId, reportId, reason, now, null);
	}

	/** Suspensão com duração explícita em dias; nulo mantém a graça configurada do servidor. */
	public static UserSanction suspended(String id, String userId, String reportId, String reason, Instant now,
			Integer durationDays) {
		return new UserSanction(id, userId, reportId, SanctionType.SUSPENDED, reason, SanctionStatus.ACTIVE,
			now, null, null, normalizedDuration(durationDays));
	}

	public static UserSanction restore(String id, String userId, String reportId, SanctionType type, String reason,
			SanctionStatus status, Instant createdAt, Instant removedAt, String removedBy) {
		return restore(id, userId, reportId, type, reason, status, createdAt, removedAt, removedBy, null);
	}

	public static UserSanction restore(String id, String userId, String reportId, SanctionType type, String reason,
			SanctionStatus status, Instant createdAt, Instant removedAt, String removedBy, Integer durationDays) {
		return new UserSanction(id, userId, reportId, type, reason, status, createdAt, removedAt, removedBy,
			type == SanctionType.SUSPENDED ? normalizedDuration(durationDays) : null);
	}

	public boolean isActive() {
		return status == SanctionStatus.ACTIVE;
	}

	/** Banimento (BAN ou PERMABAN): sem sessao nova e sem recurso. */
	public boolean isBan() {
		return type == SanctionType.BAN || type == SanctionType.PERMABAN;
	}

	/** Sem acesso normal; SUSPENDED admite apenas consulta/recurso com autenticacao limitada. */
	public boolean isBlocked() {
		return isBan() || type == SanctionType.SUSPENDED;
	}

	/**
	 * Fim do prazo de revisão da suspensão: usa a duração explícita quando gravada e, sem ela,
	 * mantém a graça configurada do servidor. O worker usa o mesmo cálculo.
	 */
	public Instant suspensionDeadline(Duration defaultGrace) {
		Duration fallback = defaultGrace == null ? Duration.ofDays(7) : defaultGrace;
		int fallbackDays = (int) Math.max(1, Math.min(365, fallback.toDays()));
		int days = durationDays == null ? fallbackDays : Math.max(1, Math.min(365, durationDays));
		return createdAt.plus(Duration.ofDays(days));
	}

	/**
	 * PERMABAN direto do painel admin: mesmo efeito do BAN (sessoes revogadas, sem login) e
	 * marcado como decisao definitiva — o painel nao oferece recurso.
	 */
	public static UserSanction permaBan(String id, String userId, String reportId, String reason, Instant now) {
		return new UserSanction(id, userId, reportId, SanctionType.PERMABAN, reason, SanctionStatus.ACTIVE,
			now, null, null, null);
	}

	/**
	 * Banimento por decisao humana. Nasce BAN: quem foi banido depois de uma revisao humana nao
	 * ganha recurso nem caminho de "suspensao que vira ban".
	 */
	public static UserSanction ban(String id, String userId, String reportId, String reason, Instant now) {
		return new UserSanction(id, userId, reportId, SanctionType.BAN, reason, SanctionStatus.ACTIVE,
			now, null, null, null);
	}

	/** Recurso aceito: restricao sai e a conta volta ao normal. */
	public UserSanction remove(String reviewerId, Instant at) {
		return new UserSanction(id, userId, reportId, type, reason, SanctionStatus.REMOVED, createdAt, at,
			reviewerId, durationDays);
	}

	/** Recurso negado: restricao vira BAN permanente. */
	public UserSanction escalateToBan() {
		return escalateTo(SanctionType.BAN, reason);
	}

	/**
	 * Escala a sancao ativa para outro tipo, mantendo o MESMO id. Criar outra linha deixaria duas
	 * sancoes ACTIVE para o usuario e a mais recente mascararia a anterior em findActiveByUser.
	 */
	public UserSanction escalateTo(SanctionType type, String reason) {
		return escalateTo(type, reason, null);
	}

	/** Escala mantendo a duração explícita apenas quando o novo tipo ainda é suspensão. */
	public UserSanction escalateTo(SanctionType type, String reason, Integer durationDays) {
		return escalateTo(type, reason, durationDays, null);
	}

	/** Escala para suspensão reiniciando o prazo na data da decisão quando ela é informada. */
	public UserSanction escalateTo(SanctionType type, String reason, Integer durationDays, Instant startedAt) {
		Instant base = type == SanctionType.SUSPENDED && startedAt != null ? startedAt : createdAt;
		return new UserSanction(id, userId, reportId, type, reason, SanctionStatus.ACTIVE, base,
			removedAt, removedBy,
			type == SanctionType.SUSPENDED ? normalizedDuration(durationDays) : null);
	}

	private static Integer normalizedDuration(Integer days) {
		if (days == null) {
			return null;
		}
		return Math.max(1, Math.min(365, days));
	}
}

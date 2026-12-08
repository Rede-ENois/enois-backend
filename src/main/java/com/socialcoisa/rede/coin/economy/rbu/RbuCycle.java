package com.socialcoisa.rede.coin.economy.rbu;

import java.time.Instant;

/**
 * O fechamento de UM dia do RBU (idempotência do dia inteiro).
 *
 * <ul>
 *   <li>{@code RUNNING}: uma execução pegou o dia (chave primária = o dia, INSERT único).
 *   Duas execuções em paralelo: só uma consegue;</li>
 *   <li>{@code DONE}: todos os elegíveis do dia foram pagos;</li>
 *   <li>{@code INSUFFICIENT}: o orçamento do mês não cobriu todo o dia. Nada é pago pela
 *   metade do dia: fica registrado (e o admin é avisado), o dia continua PENDENTE e a próxima
 *   execução tenta de novo quando houver orçamento. Nenhuma redução silenciosa.</li>
 * </ul>
 */
public record RbuCycle(String day, State state, int eligible, int paid, int waived, long amountPerUserMf,
		long paidMf, long missingMf, String policyId, Instant attemptedAt, Instant finishedAt, String message) {

	public enum State {
		RUNNING, DONE, INSUFFICIENT
	}

	public static RbuCycle running(String day, int eligible, long amountPerUserMf, long missingMf, String policyId,
			Instant now) {
		return new RbuCycle(day, State.RUNNING, eligible, 0, 0, amountPerUserMf, 0, missingMf, policyId, now, null,
			null);
	}

	/** Fecha como INSUFFICIENT: nada pago, o que faltou do orçamento vai em {@code missingMf}. */
	public RbuCycle insufficient(long missingMf, String message, Instant now) {
		return new RbuCycle(day, State.INSUFFICIENT, eligible, paid, waived, amountPerUserMf, paidMf, missingMf,
			policyId, attemptedAt, now, message == null ? null : message.substring(0, Math.min(300, message.length())));
	}

	public RbuCycle done(int paid, int waived, long paidMf, Instant now) {
		return new RbuCycle(day, State.DONE, eligible, paid, waived, amountPerUserMf, paidMf, 0, policyId,
			attemptedAt, now, null);
	}

	public RbuCycle insufficient(String message, Instant now) {
		return new RbuCycle(day, State.INSUFFICIENT, eligible, paid, waived, amountPerUserMf, paidMf, missingMf,
			policyId, attemptedAt, now, message == null ? null : message.substring(0, Math.min(300, message.length())));
	}
}
package com.socialcoisa.rede.coin.economy.rbu;

import java.time.Instant;

import com.socialcoisa.rede.shared.web.ApiException;

/**
 * O parâmetro do RBU numa data: quanto por dia e qual o orçamento mensal de emissão.
 *
 * <p>É um registro HISTÓRICO: mudar o valor cria uma revisão nova; o que já foi pago continuou
 * pago com o valor da época (cada crédito guarda o valor e a revisão usados).</p>
 *
 * @param dailyMf valor diário em milésimos de faísca (1 faísca = 1.000)
 * @param monthlyBudgetMf teto de emissão do RBU por mês; o distribuidor nunca passa dele
 */
public record RbuPolicy(String id, long dailyMf, long monthlyBudgetMf, int revision, String note,
		String changedBy, Instant effectiveAt, Instant createdAt) {

	/** Índice da revisão inicial (semeada pela primeira leitura do RBU, via {@code RbuStore}). */
	public static final String INITIAL_ID = "rbu_policy_initial";

	public RbuPolicy {
		if (dailyMf <= 0) {
			throw new ApiException(400, "INVALID_RBU_VALUE", "O valor diário do RBU precisa ser positivo.");
		}
		if (monthlyBudgetMf < 0) {
			throw new ApiException(400, "INVALID_RBU_BUDGET", "O orçamento do RBU não pode ser negativo.");
		}
	}

	/**
	 * A revisão inicial. O teto mensal vem de configuração ({@code rede.coin.rbu.monthly-budget-mf};
	 * a referência é {@link #DEFAULT_MONTHLY_BUDGET_MF}) para que o ambiente — testes ou um
	 * piloto — ajuste o ORÇAMENTO sem tocar no VALOR diário, que é decisão de produto.
	 */
	public static RbuPolicy initial(Instant from, long monthlyBudgetMf) {
		return new RbuPolicy(INITIAL_ID, DEFAULT_DAILY_MF, monthlyBudgetMf, 0,
			"Valor inicial da Renda Básica Universal", null, from, from);
	}

	/** Valor de referência da iteração: 3 faíscas por dia. */
	public static final long DEFAULT_DAILY_MF = 3_000L;
	/**
	 * Orçamento inicial: o RBU cobre até ~40 mil pessoas ativas no mês com folga. Não é um teto
	 * econômico definitivo — é o que autoriza a emissão sem a administração ter pensado no caso;
	 * o admin sobe quando a base crescer (a simulação em docs/economia rbu-*.md mostra a conta).
	 */
	public static final long DEFAULT_MONTHLY_BUDGET_MF = 10_000_000_000L;

	/** A conta de reserva de emissão do RBU (o que sai do cofre para o RBU passa por aqui). */
	public static final String RESERVE_ACCOUNT = "coin_rbu_reserva";
}
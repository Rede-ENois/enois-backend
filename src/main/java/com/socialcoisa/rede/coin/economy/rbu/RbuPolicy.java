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
 * @param trigger "auto" quando a revisão veio do cálculo dinâmico, "manual" quando foi o admin
 * @param basisJson a vista do cálculo ({@code RbuValueCalculator.Basis.view()}) em JSON, para o painel
 */
public record RbuPolicy(String id, long dailyMf, long monthlyBudgetMf, int revision, String note,
		String changedBy, Instant effectiveAt, Instant createdAt, String trigger, String basisJson) {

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
			"Valor inicial da Renda Básica Universal", null, from, from, "manual", null);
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

	/**
	 * Id da revisão que guarda o valor DINÂMICO calculado (distinta das revisões manuais).
	 */
	public static final String AUTO_ID = "auto";

	/** true quando a revisão é a do valor dinâmico calculado (e não uma decisão manual do admin). */
	public boolean automatic() {
		return AUTO_ID.equals(id);
	}

	/**
	 * true quando a revisão ainda está sob o cálculo dinâmico: a automática ou a inicial (3 faíscas,
	 * antes do primeiro cálculo). Uma revisão manual vence até o admin devolver o controle.
	 */
	public boolean dynamical() {
		return automatic() || INITIAL_ID.equals(id);
	}
}
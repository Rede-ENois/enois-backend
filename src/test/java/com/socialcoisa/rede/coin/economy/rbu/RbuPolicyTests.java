package com.socialcoisa.rede.coin.economy.rbu;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

/**
 * Os nomes que ficam no histórico da política do RBU: o tipo de gatilho e a origem que o painel
 * mostra existem como enum/constante, e a revisão inicial vale como dinâmica (é o ponto de partida
 * do cálculo, não uma decisão manual do admin).
 */
class RbuPolicyTests {

	@Test
	void revisaoInicialEAutomaticaSaoDinamicasEManualNao() {
		assertThat(RbuPolicy.initial(Instant.EPOCH, RbuPolicy.DEFAULT_MONTHLY_BUDGET_MF).dynamical()).isTrue();
		assertThat(new RbuPolicy(RbuPolicy.AUTO_ID, 5_000, RbuPolicy.DEFAULT_MONTHLY_BUDGET_MF, 1, "auto",
			"calculo-automatico", Instant.EPOCH, Instant.EPOCH, "auto", null).dynamical()).isTrue();
		assertThat(new RbuPolicy("reajuste-admin", 7_000, RbuPolicy.DEFAULT_MONTHLY_BUDGET_MF, 2, "manual",
			"admin", Instant.EPOCH, Instant.EPOCH, "manual", null).dynamical()).isFalse();
	}

	@Test
	void valorInicialVigenteECompatibleComOHistorico() {
		RbuPolicy inicial = RbuPolicy.initial(Instant.EPOCH, RbuPolicy.DEFAULT_MONTHLY_BUDGET_MF);
		assertThat(inicial.id()).isEqualTo(RbuPolicy.INITIAL_ID);
		assertThat(inicial.dailyMf()).isEqualTo(RbuPolicy.DEFAULT_DAILY_MF);
		assertThat(inicial.monthlyBudgetMf()).isEqualTo(RbuPolicy.DEFAULT_MONTHLY_BUDGET_MF);
	}

	@Test
	void faixaDoCalculoEValidaEOResultadoFicaDentroDela() {
		assertThat(RbuParams.DEFAULTS.minDailyMf()).isPositive();
		assertThat(RbuParams.DEFAULTS.maxDailyMf()).isGreaterThan(RbuParams.DEFAULTS.minDailyMf());
		RbuValueCalculator.Basis semLastro = RbuValueCalculator.calculate(0, 0, 10, RbuValueCalculator.REFERENCE_MICROS,
			RbuPolicy.DEFAULT_DAILY_MF, RbuParams.DEFAULTS);
		assertThat(semLastro.dailyMf()).isBetween(RbuParams.DEFAULTS.minDailyMf(), RbuParams.DEFAULTS.maxDailyMf());
		assertThat(semLastro.noBudget()).isTrue();
	}
}

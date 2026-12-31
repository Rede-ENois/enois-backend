package com.socialcoisa.rede.coin.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.coin.domain.CoinRate;
import com.socialcoisa.rede.dailygames.DailyGameRewardsService;

/**
 * Recompensa passiva e emissão automática têm valor FIXO em faíscas: a cotação não infla nem
 * encolhe presença, sequência, resposta ou bônus de microprojeto. Prêmio de jogo diário é
 * definido em reais (R$ 5/3/1/0,50) e convertido pela cotação com teto de R$ 0,50 por faísca.
 * A conversão ({@link CoinService#scaleReward(long, long)}) continua como ferramenta de preço.
 */
class CoinRewardScalingTests {

	@Test
	void recompensasPassivasTemValorFixoEmFaiscas() {
		assertThat(CoinService.DAILY_PRESENCE).isEqualTo(CoinService.FAIS(3));
		assertThat(CoinService.STREAK_BONUS).isEqualTo(CoinService.FAIS(3));
	}

	@Test
	void premioDosJogosDiariosEPagoEmReaisPelaCotacao() {
		long initial = CoinRate.INITIAL_BRL_MICROS;
		assertThat(DailyGameRewardsService.faiscasForBrlCents(DailyGameRewardsService.PRIZE_TOP1_BRL_CENTS, initial))
			.isEqualTo(CoinService.FAIS(500));
		assertThat(DailyGameRewardsService.faiscasForBrlCents(DailyGameRewardsService.PRIZE_SECOND_BRL_CENTS, initial))
			.isEqualTo(CoinService.FAIS(300));
		assertThat(DailyGameRewardsService.faiscasForBrlCents(DailyGameRewardsService.PRIZE_THIRD_BRL_CENTS, initial))
			.isEqualTo(CoinService.FAIS(100));
		assertThat(DailyGameRewardsService.faiscasForBrlCents(
			DailyGameRewardsService.PRIZE_PARTICIPATION_BRL_CENTS, initial)).isEqualTo(CoinService.FAIS(50));
		// Acima de R$ 0,50/faísca os prêmios em reais são multiplicados por cotação/50 centavos:
		// a R$ 0,60/faísca (multiplicador 1,2), R$ 5 viram R$ 6,00, pagos em 10 faíscas.
		assertThat(DailyGameRewardsService.prizeBrlMicrosAfterMultiplier(500, 600_000)).isEqualTo(6_000_000L);
		assertThat(DailyGameRewardsService.faiscasForBrlCents(500, 600_000)).isEqualTo(CoinService.FAIS(10));
		long doubleCap = 2 * DailyGameRewardsService.PRIZE_RATE_CAP_MICROS;
		assertThat(DailyGameRewardsService.faiscasForBrlCents(DailyGameRewardsService.PRIZE_TOP1_BRL_CENTS, doubleCap))
			.isEqualTo(CoinService.FAIS(10));
		assertThat(DailyGameRewardsService.faiscasForBrlCents(DailyGameRewardsService.PRIZE_SECOND_BRL_CENTS, doubleCap))
			.isEqualTo(CoinService.FAIS(6));
		assertThat(DailyGameRewardsService.faiscasForBrlCents(DailyGameRewardsService.PRIZE_THIRD_BRL_CENTS, doubleCap))
			.isEqualTo(CoinService.FAIS(2));
		assertThat(DailyGameRewardsService.faiscasForBrlCents(
			DailyGameRewardsService.PRIZE_PARTICIPATION_BRL_CENTS, doubleCap)).isEqualTo(CoinService.FAIS(1));
	}

	@Test
	void conversaoDePrecoEmReaisContinuaDisponivelParaServicoPago() {
		assertThat(CoinService.scaleReward(CoinService.FAIS(5), CoinRate.INITIAL_BRL_MICROS))
			.isEqualTo(CoinService.FAIS(5));
		assertThat(CoinService.scaleReward(CoinService.FAIS(5), 2 * CoinRate.MICROS_PER_CENT))
			.isEqualTo(2500);
		assertThat(CoinService.scaleReward(CoinService.FAIS(5), 3 * CoinRate.MICROS_PER_CENT))
			.isEqualTo(1667);
		assertThat(CoinService.scaleReward(CoinService.FAIS(5), CoinRate.MICROS_PER_CENT / 2))
			.isEqualTo(CoinService.FAIS(10));
		assertThat(CoinService.scaleReward(1, 100 * CoinRate.MICROS_PER_CENT)).isEqualTo(1);
	}
}

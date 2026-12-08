package com.socialcoisa.rede.coin.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.coin.domain.CoinRate;
import com.socialcoisa.rede.dailygames.DailyGameRewardsService;

/**
 * Recompensa passiva e emissão automática têm valor FIXO em faíscas: a cotação não infla nem
 * encolhe presença, sequência, jogo, resposta ou bônus de microprojeto. A conversão
 * ({@link CoinService#scaleReward(long, long)}) existe só para preço definido em reais e é
 * testada aqui como ferramenta, não como caminho da emissão.
 */
class CoinRewardScalingTests {

	@Test
	void recompensasPassivasTemValorFixoEmFaiscas() {
		assertThat(CoinService.DAILY_PRESENCE).isEqualTo(CoinService.FAIS(3));
		assertThat(CoinService.STREAK_BONUS).isEqualTo(CoinService.FAIS(3));
		// Jogo: 1 faísca por posição, sem bônus maior no topo.
		assertThat(DailyGameRewardsService.PRIZE_TOP1).isEqualTo(CoinService.FAIS(1));
		assertThat(DailyGameRewardsService.prizeFor(1)).isEqualTo(CoinService.FAIS(1));
		assertThat(DailyGameRewardsService.prizeFor(2)).isEqualTo(CoinService.FAIS(1));
		assertThat(DailyGameRewardsService.prizeFor(3)).isEqualTo(CoinService.FAIS(1));
		assertThat(DailyGameRewardsService.prizeFor(10)).isEqualTo(CoinService.FAIS(1));
		assertThat(DailyGameRewardsService.prizeFor(500)).isEqualTo(CoinService.FAIS(1));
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

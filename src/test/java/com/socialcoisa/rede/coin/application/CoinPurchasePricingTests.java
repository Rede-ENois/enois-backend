package com.socialcoisa.rede.coin.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.coin.application.CoinPurchasePricing.Params;

/** Compra com Pix: taxa, cotação, impacto crescente e limite de fatia do cofre. */
class CoinPurchasePricingTests {

	private static final long TREASURY = 2_000_000_000L; // 2.000.000 faíscas em milésimos
	private static final long BASE_RATE = 10_000L; // R$ 0,01 por faísca (cotação inicial)
	private final Params params = new Params(500, 15_000, 2_000, 1_000, 1_000_000);

	@Test
	void presetsSaoOsCincoValoresPedidos() {
		assertThat(CoinPurchasePricing.PRESET_CENTS).containsExactly(500L, 1_000L, 2_500L, 5_000L, 10_000L);
	}

	@Test
	void descontaATaxaDoValorPagoAntesDeConverter() {
		var quote = CoinPurchasePricing.quote(500, BASE_RATE, TREASURY, params);

		assertThat(quote.feeCents()).isEqualTo(25); // 5% de R$ 5
		assertThat(quote.netCents()).isEqualTo(475);
		assertThat(quote.allowed()).isTrue();
		// R$ 4,75 / R$ 0,01 = 475 faíscas, menos o pequeno impacto de preço.
		assertThat(quote.sparkAmountMf()).isBetween(474_000L, 475_000L);
	}

	@Test
	void comprarMaisFaiscasSobeOPrecoMedio() {
		var pequena = CoinPurchasePricing.quote(500, BASE_RATE, TREASURY, params);
		var grande = CoinPurchasePricing.quote(10_000, BASE_RATE, TREASURY, params);

		assertThat(grande.shareBps()).isGreaterThan(pequena.shareBps());
		assertThat(grande.impactBps()).isGreaterThan(pequena.impactBps());
		assertThat(grande.effectiveRateMicros()).isGreaterThan(pequena.effectiveRateMicros());
		// Menos faíscas por centavo pago na compra maior (o impacto sobe o preço unitário).
		assertThat(grande.sparkAmountMf() * pequena.netCents())
			.isLessThan(pequena.sparkAmountMf() * grande.netCents());
	}

	@Test
	void cofreMenorAumentaOPrecoEfetivo() {
		var cofreCheio = CoinPurchasePricing.quote(10_000, BASE_RATE, TREASURY, params);
		var cofrePelaMetade = CoinPurchasePricing.quote(10_000, BASE_RATE, TREASURY / 2, params);

		assertThat(cofrePelaMetade.effectiveRateMicros()).isGreaterThan(cofreCheio.effectiveRateMicros());
		assertThat(cofrePelaMetade.sparkAmountMf()).isLessThan(cofreCheio.sparkAmountMf());
	}

	@Test
	void bloqueiaCompraQuePassariaDaFatiaMaximaDoCofre() {
		// Cofre com só 100 faíscas: R$ 100 pediria mais que os 20% permitidos.
		var quote = CoinPurchasePricing.quote(10_000, BASE_RATE, 100_000L, params);

		assertThat(quote.allowed()).isFalse();
	}

	@Test
	void respeitaPisoETetoDaCotacao() {
		var baixa = CoinPurchasePricing.quote(500, 1, TREASURY, params);
		var alta = CoinPurchasePricing.quote(500, 99_000_000, TREASURY, params);

		assertThat(baixa.baseRateMicros()).isEqualTo(1_000);
		assertThat(alta.baseRateMicros()).isEqualTo(1_000_000);
	}
}

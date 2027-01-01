package com.socialcoisa.rede.coin.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.coin.application.CoinEconomyCalculator.FloorState;
import com.socialcoisa.rede.coin.application.CoinEconomyCalculator.Metrics;
import com.socialcoisa.rede.coin.application.CoinEconomyCalculator.Params;

/**
 * A cotação automática: sobe com giro e escassez, desce com emissão e com economia parada, com
 * passo multiplicativo mais volátil (+8%/−5% por 6 h), piso evolutivo (5% do pico) e piso
 * reforçado de R$ 0,10 por 30 dias ao encostar em R$ 1,00.
 */
class CoinEconomyCalculatorTests {

	private static final Instant NOW = Instant.parse("2026-10-01T03:10:00Z");

	private final Params params = Params.defaults();

	private static Metrics metrics(long escrow, long p2p, long inflow, long issuance, long circulation,
			long treasury) {
		return new Metrics(escrow, p2p, inflow, issuance, circulation, treasury);
	}

	@Test
	void parametrosPadraoFicamMaisVolateisEComPisoReforcado() {
		assertThat(params.sensitivity()).isEqualTo(0.5);
		assertThat(params.maxUpStep()).isEqualTo(0.08);
		assertThat(params.maxDownStep()).isEqualTo(0.05);
		assertThat(params.floorFraction()).isEqualTo(0.05);
		assertThat(params.boostTriggerMicros()).isEqualTo(1_000_000L);
		assertThat(params.boostFloorMicros()).isEqualTo(100_000L);
		assertThat(params.boostDays()).isEqualTo(30);
	}

	@Test
	void economiaParadaDerrubaAteOPassoDeBaixa() {
		// Ninguém usa e nada volta ao cofre: o preço cede 5% (o cofre precisa de retorno).
		var result = CoinEconomyCalculator.evaluate(20_000,
			metrics(0, 0, 0, 0, 1_000_000, 1_000_000), params);

		assertThat(result.index()).isZero();
		assertThat(result.suggestedMicros()).isEqualTo(19_000);
	}

	@Test
	void noPisoOPrecoNaoDesceMais() {
		var result = CoinEconomyCalculator.evaluate(10_000,
			metrics(0, 0, 0, 10_000_000, 1_000_000, 1_000_000), params);

		assertThat(result.suggestedMicros()).isEqualTo(10_000); // piso: 1 centavo
	}

	@Test
	void usoAcimaDaMetaSobeAteOPassoDeAlta() {
		var result = CoinEconomyCalculator.evaluate(10_000,
			metrics(200_000, 0, 0, 0, 1_000_000, 1_000_000), params);

		assertThat(result.index()).isGreaterThan(1);
		assertThat(result.suggestedMicros()).isEqualTo(10_800);
	}

	@Test
	void pisoEfetivoLimitaAQuedaEMesmoEmpurraDeVolta() {
		var result = CoinEconomyCalculator.evaluate(15_000,
			metrics(0, 0, 0, 0, 1_000_000, 1_000_000), params, 20_000);

		assertThat(result.suggestedMicros()).isEqualTo(20_000);
	}

	@Test
	void retornoAoCofreSozinhoAgoraMoveACotacaoPelaUtilidade() {
		// O retorno de taxa sem uso real continua informativo, mas o gasto na loja e a compra com
		// Pix são utilidade e entram no giro.
		var taxaSozinha = CoinEconomyCalculator.evaluate(20_000,
			metrics(0, 0, 50_000, 0, 1_000_000, 1_000_000), params);
		assertThat(taxaSozinha.index()).isZero();
		assertThat(taxaSozinha.suggestedMicros()).isEqualTo(19_000);

		var gastoNaLoja = new Metrics(0, 0, 50_000, 0, 1_000_000, 1_000_000, 0, 50_000);
		assertThat(CoinEconomyCalculator.coreOf(gastoNaLoja, params).index()).isGreaterThan(0);

		var compraComPix = new Metrics(0, 0, 0, 0, 1_000_000, 1_000_000, 100_000, 0);
		assertThat(CoinEconomyCalculator.coreOf(compraComPix, params).index())
			.isGreaterThan(CoinEconomyCalculator.coreOf(gastoNaLoja, params).index());
	}

	@Test
	void taxaDeTransferenciaNaoDuplicaOGiro() {
		var uso = new Metrics(100_000, 0, 0, 0, 1_000_000, 30_000_000);
		var usoMaisTaxa = new Metrics(100_000, 0, 10_000, 0, 1_000_000, 30_000_000);

		assertThat(CoinEconomyCalculator.coreOf(uso, params).index())
			.isEqualTo(CoinEconomyCalculator.coreOf(usoMaisTaxa, params).index());
	}

	@Test
	void menosNoCofreAumentaOValorParaOMesmoGiro() {
		var cofreCheio = CoinEconomyCalculator.evaluate(10_000,
			metrics(50_000, 0, 0, 0, 1_000_000, 1_500_000), params);
		var cofreVazio = CoinEconomyCalculator.evaluate(10_000,
			metrics(50_000, 0, 0, 0, 1_000_000, 500_000), params);

		assertThat(cofreVazio.scarcity()).isGreaterThan(cofreCheio.scarcity());
		assertThat(cofreVazio.index()).isGreaterThan(cofreCheio.index());
	}

	@Test
	void emissaoAltaDilui() {
		var result = CoinEconomyCalculator.evaluate(20_000,
			metrics(50_000, 0, 0, 1_000_000, 1_000_000, 1_000_000), params);

		assertThat(result.index()).isLessThan(1);
		assertThat(result.suggestedMicros()).isEqualTo(19_000);
	}

	@Test
	void poeiraEntreContasNaoEstouraOCalculo() {
		var result = CoinEconomyCalculator.evaluate(10_000,
			metrics(10_000_000, 0, 0, 0, 1_000_000, 1_000_000), params);

		assertThat(result.effectiveUsage()).isEqualTo(1_000_000);
		assertThat(result.suggestedMicros()).isEqualTo(10_800);
	}

	@Test
	void p2pEntraComPesoMenorQueOConsumo() {
		var p2pOnly = CoinEconomyCalculator.evaluate(10_000,
			metrics(0, 200_000, 0, 0, 1_000_000, 1_000_000), params);
		var escrowOnly = CoinEconomyCalculator.evaluate(10_000,
			metrics(200_000, 0, 0, 0, 1_000_000, 1_000_000), params);

		assertThat(p2pOnly.index()).isLessThan(escrowOnly.index());
	}

	@Test
	void respeitaTetoDePreco() {
		var ceiling = new Params(30, 0.05, 0.5, 1.0, 0.5, 0.25, 0.01, 0.01, 1_000, 999_900,
			0.05, 1_000_000, 100_000, 30);
		var result = CoinEconomyCalculator.evaluate(999_900,
			metrics(10_000_000, 0, 0, 0, 1_000_000, 1_000_000), ceiling);

		assertThat(result.suggestedMicros()).isEqualTo(999_900);
	}

	@Test
	void semCirculacaoNaoReavalia() {
		var result = CoinEconomyCalculator.evaluate(12_345,
			metrics(500_000, 0, 0, 0, 0, 2_000_000), params);

		assertThat(result.suggestedMicros()).isEqualTo(12_345);
	}

	// ===== Piso evolutivo e piso reforçado de R$ 0,10 por 30 dias.

	@Test
	void pisoEvoluiComOPicoEMesmoQuandoOPrecoCaiNaoDesce() {
		var initial = new FloorState(10_000, 10_000, null);
		var subiu = CoinEconomyCalculator.updateFloor(initial, 500_000, NOW, params);
		assertThat(subiu.state().peakMicros()).isEqualTo(500_000);
		assertThat(subiu.state().floorMicros()).isEqualTo(25_000); // 5% do pico
		assertThat(subiu.effectiveFloorMicros()).isEqualTo(25_000);
		assertThat(subiu.boostActive()).isFalse();

		var caiu = CoinEconomyCalculator.updateFloor(subiu.state(), 200_000, NOW, params);
		assertThat(caiu.state().peakMicros()).isEqualTo(500_000);
		assertThat(caiu.state().floorMicros()).isEqualTo(25_000); // piso só sobe
		assertThat(caiu.effectiveFloorMicros()).isEqualTo(25_000);
	}

	@Test
	void pisoNuncaFicaAbaixoDeUmCentavo() {
		var initial = new FloorState(10_000, 10_000, null);
		var update = CoinEconomyCalculator.updateFloor(initial, 50_000, NOW, params);
		// 5% de 50.000 = 2.500, mas o mínimo é 10.000.
		assertThat(update.state().floorMicros()).isEqualTo(10_000);
		assertThat(update.effectiveFloorMicros()).isEqualTo(10_000);
	}

	@Test
	void encostarEmUmRealReforcaOPisoParaDezCentavosPor30Dias() {
		var initial = new FloorState(10_000, 10_000, null);
		var trigger = CoinEconomyCalculator.updateFloor(initial, 1_000_000, NOW, params);
		assertThat(trigger.boostTriggered()).isTrue();
		assertThat(trigger.boostActive()).isTrue();
		assertThat(trigger.state().floorMicros()).isEqualTo(50_000); // 5% do pico
		assertThat(trigger.effectiveFloorMicros()).isEqualTo(100_000); // reforço de R$ 0,10
		assertThat(trigger.state().boostUntil()).isEqualTo(NOW.plus(Duration.ofDays(30)));
		assertThat(CoinEconomyCalculator.effectiveFloor(trigger.state(), NOW.plus(Duration.ofDays(29)), params))
			.isEqualTo(100_000);

		// Depois dos 30 dias o reforço expira e vale o piso normal evolutivo (5% do pico).
		Instant depois = NOW.plus(Duration.ofDays(31));
		assertThat(CoinEconomyCalculator.effectiveFloor(trigger.state(), depois, params))
			.isEqualTo(50_000);
		var expirado = CoinEconomyCalculator.updateFloor(trigger.state(), 200_000, depois, params);
		assertThat(expirado.boostActive()).isFalse();
		assertThat(expirado.state().boostUntil()).isNull();
		assertThat(expirado.effectiveFloorMicros()).isEqualTo(50_000);
	}

	@Test
	void voltarAUmRealRenovaOReforcoPorMais30Dias() {
		var initial = new FloorState(10_000, 10_000, null);
		var first = CoinEconomyCalculator.updateFloor(initial, 1_000_000, NOW, params);
		Instant later = NOW.plus(Duration.ofDays(20));
		var renewed = CoinEconomyCalculator.updateFloor(first.state(), 1_000_000, later, params);
		assertThat(renewed.boostActive()).isTrue();
		assertThat(renewed.state().boostUntil()).isEqualTo(later.plus(Duration.ofDays(30)));
	}

	// ===== A rodada COMPLETA mensal (cálculo absoluto): o preço sai da janela, não do último valor.

	@Test
	void oCalculoCompletoNaoDependeDoUltimoValor() {
		var m = metrics(200_000, 0, 0, 0, 1_000_000, 1_000_000);
		var primeira = CoinEconomyCalculator.absoluteEvaluate(10_000, m, params);
		var segunda = CoinEconomyCalculator.absoluteEvaluate(10_000, m, params);

		assertThat(primeira.suggestedMicros()).isEqualTo(segunda.suggestedMicros());
		assertThat(primeira.suggestedMicros()).isEqualTo(50_000);
	}

	@Test
	void oCalculoCompletoNaoRespeitaOPassoMaximo() {
		var m = metrics(200_000, 0, 0, 0, 1_000_000, 1_000_000);
		var result = CoinEconomyCalculator.absoluteEvaluate(50_000, m, params);

		assertThat(result.suggestedMicros()).isEqualTo(250_000);
	}

	@Test
	void oCalculoCompletoRespeitaPisoETeto() {
		var resultNoPiso = CoinEconomyCalculator.absoluteEvaluate(10_000,
			metrics(0, 0, 0, 0, 1_000_000, 2_000_000), params);

		assertThat(resultNoPiso.suggestedMicros()).isEqualTo(10_000);
		var resultComPisoReforcado = CoinEconomyCalculator.absoluteEvaluate(10_000,
			metrics(0, 0, 0, 0, 1_000_000, 2_000_000), params, 100_000);
		assertThat(resultComPisoReforcado.suggestedMicros()).isEqualTo(100_000);
	}
}

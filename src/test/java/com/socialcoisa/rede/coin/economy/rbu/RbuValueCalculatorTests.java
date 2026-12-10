package com.socialcoisa.rede.coin.economy.rbu;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.coin.economy.rbu.RbuValueCalculator.Basis;
import com.socialcoisa.rede.coin.economy.rbu.RbuValueCalculator.Inputs;

/**
 * A regra do valor DINÂMICO do RBU, sem banco: lastro (cofre + reserva, menos a reserva
 * operacional) ÷ horizonte ÷ elegíveis, ajustado pela cotação, limitado pela faixa e pela
 * variação de um dia para o outro.
 */
class RbuValueCalculatorTests {

	/** Faixa larga e sem limite de variação: isola o efeito do lastro e da cotação. */
	private static final RbuParams LIVRE = new RbuParams(true, 1_000L, 10_000_000L, 365, 10, 100);

	private static final long REF = RbuValueCalculator.REFERENCE_MICROS;

	@Test
	void lastroDividePeloHorizonteEPelaBaseELevantaSoQuandoNecessario() {
		// 10 mil pessoas, cofre de 1 milhão de faíscas: 1.000.000.000 × 0,9 / 365 / 10.000 = 246 mf
		// por pessoa — abaixo do piso de 1 faísca.
		Basis cheap = RbuValueCalculator.calculate(new Inputs(fais(1_000_000), 0, 10_000, REF), 0, LIVRE);
		assertThat(cheap.maxPerPersonMf()).isEqualTo(246);
		assertThat(cheap.dailyMf()).as("lastro por pessoa abaixo do piso vai ao piso").isEqualTo(1_000);
		assertThat(cheap.boundedByFloor()).isTrue();
		assertThat(cheap.noBudget()).isFalse();

		// O mesmo cofre com 10 pessoas: 246.575 mf por dia por pessoa (sob o teto de 100 mil faíscas).
		Basis rich = RbuValueCalculator.calculate(new Inputs(fais(1_000_000), 0, 10, REF), 0, LIVRE);
		assertThat(rich.dailyMf()).isEqualTo(246_575);
		assertThat(rich.boundedByFloor()).isFalse();
	}

	@Test
	void reservaOperacionalFicaDeForaEDividirPorMaisGenteAbaixa() {
		Inputs cem = new Inputs(fais(2_000_000), 0, 100, REF);
		Inputs duzentos = new Inputs(fais(2_000_000), 0, 200, REF);
		long cemMf = RbuValueCalculator.calculate(cem, 0, LIVRE).dailyMf();
		long duzentosMf = RbuValueCalculator.calculate(duzentos, 0, LIVRE).dailyMf();
		assertThat(cemMf).isEqualTo(49_315); // 2.000.000.000 × 90% / 365 / 100
		assertThat(duzentosMf).isEqualTo(24_657); // divisão inteira para baixo, nunca acima
		assertThat(duzentosMf).isLessThan(cemMf);
	}

	@Test
	void aCotacaoSoAbaixaODireito() {
		Inputs base = new Inputs(fais(2_000_000), 0, 100, REF);
		Basis referencia = RbuValueCalculator.calculate(base, 0, LIVRE);
		Basis caro = RbuValueCalculator.calculate(new Inputs(base.treasuryMf(), 0, 100, REF * 2), 0, LIVRE);
		Basis barato = RbuValueCalculator.calculate(new Inputs(base.treasuryMf(), 0, 100, REF / 2), 0, LIVRE);
		assertThat(caro.dailyMf()).as("faísca valendo o dobro: metade das faíscas, mesmo valor em reais")
			.isEqualTo(referencia.dailyMf() / 2);
		assertThat(caro.trend()).isEqualTo(Basis.Trend.MAIS_VALIOSA);
		assertThat(barato.dailyMf()).as("faísca valendo a metade: o dobro das faíscas")
			.isEqualTo(referencia.dailyMf() * 2);
		assertThat(barato.trend()).isEqualTo(Basis.Trend.MENOS_VALIOSA);
		// A cotação de referência é o teto do multiplicador: faísca mais barata não paga mais do
		// que 2× o cálculo do lastro, e faísca mais cara nunca paga mais do que o cálculo do lastro.
		Basis carissimo = RbuValueCalculator.calculate(new Inputs(base.treasuryMf(), 0, 100, REF * 100), 0, LIVRE);
		assertThat(carissimo.rawDailyMf()).isEqualTo(1_000);
	}

	@Test
	void variacaoDeUmDiaParaOOutroLimitaOSalto() {
		RbuParams dez = new RbuParams(true, 1_000L, 10_000_000L, 365, 10, 10);
		Basis saltou = RbuValueCalculator.calculate(new Inputs(fais(2_000_000), 0, 10, REF), 10_000, dez);
		assertThat(saltou.rawDailyMf()).isEqualTo(493_150);
		assertThat(saltou.dailyMf()).as("no máximo +10% de um dia para o outro").isEqualTo(11_000);
		assertThat(saltou.boundedByChange()).isTrue();
		Basis caiu = RbuValueCalculator.calculate(new Inputs(fais(10), 0, 10, REF), 10_000, dez);
		assertThat(caiu.dailyMf()).as("no máximo −10% de um dia para o outro").isEqualTo(9_000);
	}

	@Test
	void semLastroOuSemElegiveisOValorFicaNoPisoEFicaMarcado() {
		Basis vazio = RbuValueCalculator.calculate(new Inputs(0, 0, 100, REF), 5_000, LIVRE);
		assertThat(vazio.noBudget()).isTrue();
		assertThat(vazio.dailyMf()).isEqualTo(1_000);
		Basis semGente = RbuValueCalculator.calculate(new Inputs(fais(1_000), 0, 0, REF), 5_000, LIVRE);
		assertThat(semGente.eligible()).isZero();
		assertThat(semGente.noBudget()).as("sem elegíveis não é falta de lastro").isFalse();
		assertThat(semGente.dailyMf()).isEqualTo(1_000);
	}

	@Test
	void aReservaDoRbuContaComoLastroDeNovo() {
		// O que saiu do cofre para a reserva e não foi pago continua disponível para o cálculo.
		Basis comReserva = RbuValueCalculator.calculate(new Inputs(fais(500_000), fais(500_000), 10, REF), 0,
			LIVRE);
		Basis semTudo = RbuValueCalculator.calculate(new Inputs(0, 0, 10, REF), 0, LIVRE);
		Basis soCofre = RbuValueCalculator.calculate(new Inputs(fais(1_000_000), 0, 10, REF), 0, LIVRE);
		assertThat(comReserva.dailyMf()).as("cofre + reserva contam o mesmo que o cofre inteiro")
			.isEqualTo(soCofre.dailyMf());
		assertThat(semTudo.dailyMf()).isGreaterThan(0);
	}

	@Test
	void vistaDoCalculoExplicaOValorParaOPainel() {
		Basis basis = RbuValueCalculator.calculate(new Inputs(fais(2_000_000), fais(50), 100, REF), 3_000, LIVRE);
		assertThat(basis.view()).containsKeys("cofreMf", "reservaRbuMf", "lastroDisponivelMf", "horizonteDias",
			"elegiveis", "cotacaoMicros", "tendenciaCotacao", "valorDiarioMf", "semLastro", "nota");
		assertThat(basis.view().get("lastroDisponivelMf")).isEqualTo(1_800_045_000L); // (2.000.000.000 + 50) × 90%
	}

	private static long fais(long faiscas) {
		return faiscas * 1_000L;
	}
}
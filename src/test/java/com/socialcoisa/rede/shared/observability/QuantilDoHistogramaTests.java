package com.socialcoisa.rede.shared.observability;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * A conta do quantil sobre as fronteiras do histograma ({@code http.server.requests}).
 *
 * <p>O painel de latência mostra p50/p95/p99 por rota e é ele que decide se uma rota encabeça a lista
 * (ordem por p99). O número sai do mesmo registry que o Prometheus lê, mas a conta é nossa — e uma
 * conta errada é silenciosa: o painel mostra um número plausível e falso.</p>
 */
class QuantilDoHistogramaTests {

	/** Acumulado por fronteira, como a régua a recebe: [0.1s, 0.5s, 1s, +Inf] com as contagens. */
	private static LatenciaPorRota.Regua regua(double[] limites, long... acumulados) {
		return new LatenciaPorRota.Regua(limites, acumulados);
	}

	@Test
	void sem_amostra_nem_regua_devolve_menos_um() {
		assertThat(QuantilDoHistograma.de(0, regua(new double[] { 0.1, 1.0, Double.POSITIVE_INFINITY }, 3, 5, 5), 0.5))
			.isEqualTo(-1);
		assertThat(QuantilDoHistograma.de(5, null, 0.5)).isEqualTo(-1);
		assertThat(QuantilDoHistograma.de(5, regua(new double[0]), 0.5)).isEqualTo(-1);
	}

	@Test
	void interpolacao_dentro_do_bucket_usa_a_meia_posicao_como_o_prometheus() {
		// Cinco observações, todas no bucket (0.1, 0.5]: a mediana cai na posição 3 de 5 desse
		// bucket, ou seja no meio simples do intervalo.
		var r = regua(new double[] { 0.1, 0.5, Double.POSITIVE_INFINITY }, 0, 5, 5);

		assertThat(QuantilDoHistograma.de(5, r, 0.5)).isCloseTo(0.3, org.assertj.core.data.Offset.offset(1e-9));
		// O p99 de 5 observações pede a posição 5 (0,99 × 5 = 4,95 → 5) — ainda o mesmo bucket, na
		// posição 4 de 5: a interpolação para antes da fronteira superior, por construção (meia
		// posição, como o Prometheus). O limite superior é o TETO do bucket, não o valor do p99.
		assertThat(QuantilDoHistograma.de(5, r, 0.99)).isCloseTo(0.46, org.assertj.core.data.Offset.offset(1e-9));
	}

	@Test
	void o_bucket_do_alvo_e_o_primeiro_com_acumulado_suficiente_e_nao_o_proximo() {
		// Quarenta no primeiro bucket e dez no segundo: o p95 (posição 48 de 50) está no segundo;
		// o p50 (posição 25) no primeiro, e a resposta tem de refletir a fronteira de CADA um.
		var r = regua(new double[] { 0.1, 0.5, Double.POSITIVE_INFINITY }, 40, 50, 50);

		double p50 = QuantilDoHistograma.de(50, r, 0.5);
		double p95 = QuantilDoHistograma.de(50, r, 0.95);
		assertThat(p50).isBetween(0.0, 0.1);
		assertThat(p95).isBetween(0.1, 0.5);
	}

	@Test
	void bucket_final_infinito_devolve_o_piso_conhecido_nunca_infinito() {
		// Serie que salta (acumulado pulando o último bucket finito) ou observação acima do maior
		// limite: o topo é +Inf, e devolver infinito quebraria a ordenação e o JSON do painel.
		var salto = regua(new double[] { 0.1, 0.5, Double.POSITIVE_INFINITY }, 0, 0, 10);
		assertThat(QuantilDoHistograma.de(10, salto, 0.5)).isEqualTo(0.5);

		var acima = regua(new double[] { 0.1, 0.5, Double.POSITIVE_INFINITY }, 1, 2, 10);
		double p90 = QuantilDoHistograma.de(10, acima, 0.9);
		assertThat(Double.isFinite(p90)).isTrue();
		assertThat(p90).isEqualTo(0.5);
	}

	@Test
	void o_quantil_nao_passa_do_maior_limite_observado_nem_fica_abaixo_do_piso() {
		// Propriedade que o painel depende: o número tem de caber entre as fronteiras do bucket
		// onde caiu — acima do piso e no máximo na fronteira superior.
		var r = regua(new double[] { 0.05, 0.2, 0.8, Double.POSITIVE_INFINITY }, 3, 9, 20, 20);
		for (double q : new double[] { 0.01, 0.25, 0.5, 0.75, 0.95, 0.99 }) {
			double valor = QuantilDoHistograma.de(20, r, q);
			assertThat(valor).as("quantil %s", q).isBetween(0.0, 0.8);
		}
		// E é monótono: quantil maior nunca devolve número menor.
		assertThat(QuantilDoHistograma.de(20, r, 0.99))
			.isGreaterThanOrEqualTo(QuantilDoHistograma.de(20, r, 0.5));
	}
}

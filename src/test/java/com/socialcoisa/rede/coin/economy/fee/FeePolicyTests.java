package com.socialcoisa.rede.coin.economy.fee;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.coin.economy.fee.FeePolicy.Exemption;
import com.socialcoisa.rede.coin.domain.CoinEntry;
import com.socialcoisa.rede.shared.web.ApiException;

/** A regra da taxa, em inteiros, sem banco: franquia acumulada, gorjeta isenta, arredondamento. */
class FeePolicyTests {

	private final FeePolicy policy = FeePolicy.initial(Instant.EPOCH);

	@Test
	void dentroDaFranquiaNaoPaga() {
		var decision = policy.decide(300_000, 0, false);
		assertThat(decision.feeMf()).isZero();
		assertThat(decision.exempt()).isTrue();
		assertThat(decision.exemption()).isEqualTo(Exemption.FRANCHISE);
		assertThat(decision.franchiseUsedMf()).isEqualTo(300_000);
	}

	@Test
	void acimaDaFranquiaPaga2PorCentoSoDoExcedente() {
		// 350 faíscas: 300 cobertas, 50 tributáveis -> 2% de 50 = 1 faísca.
		var decision = policy.decide(350_000, 0, false);
		assertThat(decision.feeMf()).isEqualTo(1_000);
		assertThat(decision.taxableMf()).isEqualTo(50_000);
		assertThat(decision.exemption()).isEqualTo(Exemption.PARTIAL_FRANCHISE);
		assertThat(decision.exempt()).isFalse();
	}

	@Test
	void franquiaEAcumuladaNoMesENaoReiniciaACadaEnvio() {
		// 100 + 100 + 100 de hoje e 100 de amanhã: nenhuma taxa; o 401º é que paga.
		long used = 0;
		for (int i = 0; i < 3; i++) {
			var d = policy.decide(100_000, used, false);
			assertThat(d.feeMf()).as("envio %d", i + 1).isZero();
			used += d.franchiseUsedMf();
		}
		assertThat(used).isEqualTo(300_000);
		var excedent = policy.decide(100_000, used, false);
		assertThat(excedent.taxableMf()).isEqualTo(100_000);
		assertThat(excedent.feeMf()).isEqualTo(2_000);
	}

	@Test
	void franquiaParcialCobreParteDaTransferencia() {
		// já usou 250 de 300; envia 100: 50 cobertas, 50 tributáveis -> 1 faísca.
		var decision = policy.decide(100_000, 250_000, false);
		assertThat(decision.franchiseUsedMf()).isEqualTo(50_000);
		assertThat(decision.taxableMf()).isEqualTo(50_000);
		assertThat(decision.feeMf()).isEqualTo(1_000);
	}

	@Test
	void franquiaEsgotadaEQualquerEnvioPaga() {
		var decision = policy.decide(1_000, 300_000, false);
		assertThat(decision.taxableMf()).isEqualTo(1_000);
		assertThat(decision.feeMf()).isEqualTo(20);
	}

	@Test
	void gorjetaAte10FaiscasEIsentaENaoConsomeFranquia() {
		var tip = policy.decide(10_000, 0, true);
		assertThat(tip.feeMf()).isZero();
		assertThat(tip.exemption()).isEqualTo(Exemption.TIP);
		assertThat(tip.taxableMf()).isZero();
		// Gorjeta acima do limite é tratada como transferência normal.
		var bigTip = policy.decide(400_000, 0, true);
		assertThat(bigTip.feeMf()).isEqualTo(2_000);
	}

	@Test
	void valorAbaixoDeMilésimoArredondaParaBaixo() {
		// 1 mf tributável a 2% = 0,02 mf -> 0. Nada de fração de faísca.
		assertThat(policy.decide(300_001, 0, false).feeMf()).isZero();
		// 49 mf = 0,98 -> 0; 50 mf = 1,0 -> 1.
		assertThat(policy.decide(300_049, 0, false).feeMf()).isZero();
		assertThat(policy.decide(300_050, 0, false).feeMf()).isEqualTo(1);
	}

	@Test
	void calculoEMantidoEmLongESemEstouro() {
		// maior valor possível do ledger em faíscas malhes
		long amount = 2_000_000_000L;
		var decision = policy.decide(amount, 0, false);
		// floor((amount - 300.000) × 2%) sem passar por double: 1.999.700.000 × 200 / 10.000.
		assertThat(decision.feeMf()).isEqualTo(Math.floorDiv(amount - 300_000, 10_000L) * 200
			+ ((amount - 300_000) % 10_000L) * 200 / 10_000L);
	}

	@Test
	void taxaZeroNaoCobraNada() {
		FeePolicy free = new FeePolicy("x", 0, 300_000, 10_000, true, 1, null, null, Instant.EPOCH, Instant.EPOCH);
		assertThat(free.decide(1_000_000, 0, false).feeMf()).isZero();
		assertThat(FeePolicy.initial(Instant.EPOCH).feeBps()).isEqualTo(200);
	}

	@Test
	void validaParametros() {
		org.junit.jupiter.api.Assertions.assertThrows(ApiException.class,
			() -> new FeePolicy("x", -1, 0, 0, true, 1, null, null, Instant.EPOCH, Instant.EPOCH));
		org.junit.jupiter.api.Assertions.assertThrows(ApiException.class,
			() -> new FeePolicy("x", 200, -1, 0, true, 1, null, null, Instant.EPOCH, Instant.EPOCH));
	}

	@Test
	void configuracaoInicialVigenteECompativelComOHistorico() {
		// O sinalizador que a V397 grava como true é o da franquia ACUMULADA (ver {@link #decide}).
		FeePolicy vigente = FeePolicy.initial(Instant.EPOCH);
		assertThat(vigente.franchisePerTransfer()).isTrue();
		assertThat(vigente.decide(100_000, 250_000, false).feeMf()).as("usa os 50 restantes")
			.isEqualTo(1_000);
	}

	@Test
	void tipoDaTaxaExisteNoLedger() {
		// FEE_OUT debita quem paga; FEE_IN credita o cofre (é o mesmo tipo do marketplace).
		assertThat(CoinEntry.Kind.valueOf("FEE_OUT")).isNotNull();
		assertThat(CoinEntry.Kind.valueOf("FEE_IN")).isNotNull();
	}
}

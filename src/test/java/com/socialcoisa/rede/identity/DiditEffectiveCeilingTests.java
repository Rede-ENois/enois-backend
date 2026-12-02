package com.socialcoisa.rede.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.identity.application.DiditCapacityService;
import com.socialcoisa.rede.identity.application.DiditConfig;
import com.socialcoisa.rede.identity.application.port.out.IdentityVerificationRepository;
import com.socialcoisa.rede.identity.domain.IdentityVerification;

/**
	* O teto que vale de verdade: o MENOR entre a contagem mensal e o orçamento.
	*
	* <p>Prod ficou com a contagem em 2.500 e o orçamento no padrão de US$ 10, e o teto real era ~30 —
	* o número grande não liberava nada. O serviço é montado à mão, com limites fixos: contagem alta
	* com orçamento baixo continua valendo o orçamento, e o orçamento do teto de 2.500 é o que deixa a
	* contagem valer.</p>
	*/
class DiditEffectiveCeilingTests {

	private static DiditCapacityService servico(int contagem, String orcamento, int iniciados) {
		DiditConfig config = new DiditConfig("sk_test_teto", "22222222-3333-4444-5555-666666666666",
				"https://verification.didit.me", "segredo-do-webhook-de-teste", contagem,
				new BigDecimal(orcamento), false, new BigDecimal("0.33"));
		return new DiditCapacityService(new Iniciadas(iniciados), config,
				Clock.fixed(Instant.parse("2026-12-02T12:00:00Z"), ZoneId.of("UTC")));
	}

	@Test
	void contagemAltaComOrcamentoBaixoValePeloOrcamento() {
		DiditCapacityService capacity = servico(2500, "10.00", 0);

		assertThat(capacity.countLimit()).isEqualTo(2500);
		// 10,00 / 0,33 = 30,30 → 30: é este o teto do mês, não 2.500.
		assertThat(capacity.budgetLimitCount()).isEqualTo(30);
		assertThat(capacity.remaining()).isEqualTo(30);
	}

	@Test
	void orcamentoQueCobreAContagemDeixaAContagemValer() {
		DiditCapacityService capacity = servico(2500, "850.00", 0);

		assertThat(capacity.budgetLimitCount()).isEqualTo(2500);
		assertThat(capacity.remaining()).isEqualTo(2500);
	}

	@Test
	void oTetoDoMesEncolhePeloGastoERespeitaAContagem() {
		// 850,00 / 0,33 = 2575 pelo orçamento, então o que limita é a contagem: 2500 − 2490 = 10.
		DiditCapacityService capacity = servico(2500, "850.00", 2490);

		assertThat(capacity.estimatedSpentUsd()).isEqualByComparingTo("821.70");
		assertThat(capacity.remaining()).isEqualTo(10);
	}

	@Test
	void orcamentoIgualAContagemVezesPrecoCobreOMes() {
		// 2.500 × 0,33 = 825,00: a conta do orçamento fixo no deploy cobre a contagem inteira.
		DiditCapacityService capacity = servico(2500, "825.00", 0);

		assertThat(capacity.remaining()).isEqualTo(2500);
	}

	/** O repositório só responde quantas sessões já começaram neste mês. */
	private record Iniciadas(int quantos) implements IdentityVerificationRepository {

		@Override
		public int countStartedSince(String provider, Instant since) {
			return quantos;
		}

		@Override
		public Optional<IdentityVerification> findByUserId(String userId) {
			throw new UnsupportedOperationException();
		}

		@Override
		public Optional<IdentityVerification> findByAttemptId(String attemptId) {
			throw new UnsupportedOperationException();
		}

		@Override
		public void save(IdentityVerification verification) {
			throw new UnsupportedOperationException();
		}

		@Override
		public boolean isVerified(String userId) {
			throw new UnsupportedOperationException();
		}

		@Override
		public Set<String> verifiedAmong(Collection<String> userIds) {
			throw new UnsupportedOperationException();
		}

		@Override
		public List<String> pendingStartedBefore(Instant since, int limit) {
			throw new UnsupportedOperationException();
		}
	}
}

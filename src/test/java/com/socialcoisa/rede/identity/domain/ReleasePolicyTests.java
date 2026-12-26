package com.socialcoisa.rede.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

/**
 * A politica que nasce quando o banco ainda nao tem linha: o teto diario vem do ambiente (QA 100,
 * producao 1000) e o resto dos numeros e o combinado historico. Os valores sao a "porta de
 * entrada" — depois da primeira gravacao quem manda e a linha do banco, editada no painel.
 */
class ReleasePolicyTests {

	private static final Instant AGORA = Instant.parse("2026-12-25T12:00:00Z");

	@Test
	void oNascimentoUsaOTetoDiarioDoAmbiente() {
		ReleasePolicy qa = ReleasePolicy.defaults(AGORA, 100).sanitized();
		ReleasePolicy prod = ReleasePolicy.defaults(AGORA, 1000).sanitized();

		assertThat(qa.dailyLimit()).isEqualTo(100);
		assertThat(prod.dailyLimit()).isEqualTo(1000);
		assertThat(qa.usersPerRound()).isEqualTo(5);
		assertThat(qa.intervalMinutes()).isEqualTo(60 * 24);
		assertThat(qa.paused()).isFalse();
	}

	@Test
	void oTetoDiarioAceitaSemTetoEAteDezMil() {
		assertThat(ReleasePolicy.defaults(AGORA, 0).sanitized().dailyLimit()).isZero();
		assertThat(ReleasePolicy.defaults(AGORA, 10_000).sanitized().dailyLimit()).isEqualTo(10_000);
		assertThat(ReleasePolicy.defaults(AGORA, 50_000).sanitized().dailyLimit()).isEqualTo(10_000);
		assertThat(ReleasePolicy.defaults(AGORA, -1).sanitized().dailyLimit()).isZero();
	}
}

package com.socialcoisa.rede.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

/** O prazo da tentativa: PENDING além de 24h é cancelada. */
class IdentityVerificationWindowTests {

	private static final Instant INICIO = Instant.parse("2026-11-30T10:00:00Z");

	private IdentityVerification pendente(Instant startedAt) {
		return new IdentityVerification("verif-1", "user-1", "didit", IdentityVerificationStatus.PENDING,
			"attempt-1", null, startedAt, null, null, null, "v1", startedAt);
	}

	@Test
	void pendenteAteVinteEQuatroHorasContinuaValida() {
		assertThat(pendente(INICIO).pendingBeyondWindow(INICIO.plus(IdentityVerification.PRAZO).minusSeconds(1))).isFalse();
		assertThat(pendente(INICIO).pendingBeyondWindow(INICIO.plusSeconds(23 * 3600 + 3599))).isFalse();
		assertThat(pendente(INICIO).pendingBeyondWindow(INICIO.plusSeconds(23 * 3600))).isFalse();
	}

	@Test
	void pendenteDepoisDeVinteEQuatroHorasVenceu() {
		assertThat(pendente(INICIO).pendingBeyondWindow(INICIO.plus(IdentityVerification.PRAZO).plusSeconds(1)))
			.isTrue();
	}

	@Test
	void tentativaDeSessaoAntigaContaPelaUltimaAtualizacao() {
		IdentityVerification semInicio = new IdentityVerification("verif-2", "user-1", "didit",
			IdentityVerificationStatus.PENDING, "attempt-2", null, null, null, null, null, "v1", INICIO);

		assertThat(semInicio.pendingBeyondWindow(INICIO.plusSeconds(3600))).isFalse();
		assertThat(semInicio.pendingBeyondWindow(INICIO.plus(IdentityVerification.PRAZO).plusSeconds(1))).isTrue();
	}

	@Test
	void novaTentativaDepoisDeVencidaContaDaAgoraENaoAbreVencida() {
		// O ciclo que a producao vive primeiro: venceu, foi cancelada e a pessoa tentou de novo.
		Instant t1 = INICIO;
		IdentityVerification vencida = pendente(t1).transitionTo(IdentityVerificationStatus.EXPIRED, null, null,
			t1.plusSeconds(25 * 3600)).transitionTo(IdentityVerificationStatus.NOT_VERIFIED, null, null,
				t1.plusSeconds(25 * 3600));
		Instant t2 = t1.plusSeconds(30 * 3600);
		IdentityVerification nova = vencida.transitionTo(IdentityVerificationStatus.PENDING, "didit", "attempt-2", t2);

		assertThat(nova.startedAt()).isEqualTo(t2);
		assertThat(nova.pendingBeyondWindow(t2)).isFalse();
		assertThat(nova.pendingBeyondWindow(t2.plusSeconds(23 * 3600))).isFalse();
		assertThat(nova.pendingBeyondWindow(t2.plus(IdentityVerification.PRAZO))).isTrue();
	}

	@Test
	void verificadaOuJaResolvidaNaoTemPrazo() {
		IdentityVerification verificada = pendente(INICIO).transitionTo(IdentityVerificationStatus.VERIFIED, null,
			null, INICIO.plusSeconds(60));

		assertThat(verificada.pendingBeyondWindow(INICIO.plus(IdentityVerification.PRAZO).plusSeconds(1))).isFalse();
	}
}

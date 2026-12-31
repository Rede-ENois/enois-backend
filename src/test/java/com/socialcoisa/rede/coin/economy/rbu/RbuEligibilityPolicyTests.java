package com.socialcoisa.rede.coin.economy.rbu;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;

import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.moderation.domain.SanctionStatus;
import com.socialcoisa.rede.moderation.domain.SanctionType;
import com.socialcoisa.rede.moderation.domain.UserSanction;
import com.socialcoisa.rede.profile.domain.UserProfile;

/**
 * A política de elegibilidade do RBU, sem banco: cada motivo tem seu teste porque cada um é uma
 * regra econômica ("quem recebe") que não pode ser inferida de outro teste de caminho feliz.
 */
class RbuEligibilityPolicyTests {

	private static final LocalDate DAY = LocalDate.of(2026, 12, 3);
	private static final Instant CREATED_LONG_AGO = Instant.parse("2026-01-01T12:00:00Z");

	private final RbuEligibilityPolicy policy = new RbuEligibilityPolicy(2);

	@Test
	void contaVerificadaAntigaRecebe() {
		assertThat(policy.evaluate(new RbuEligibilityPolicy.AccountSnapshot(profile("u1", CREATED_LONG_AGO, true),
			null), DAY)).isEqualTo(RbuEligibility.ELIGIBLE);
	}

	@Test
	void contaCriadaHojeNaoRecebeAinda() {
		Instant now = DAY.atStartOfDay(com.socialcoisa.rede.coin.economy.PlatformClock.ZONE).toInstant()
			.plusSeconds(3600);
		assertThat(policy.evaluate(new RbuEligibilityPolicy.AccountSnapshot(profile("u2", now, true), null), DAY))
			.isEqualTo(RbuEligibility.ACCOUNT_TOO_NEW);
	}

	@Test
	void diaAnteriorAoNascimentoDaContaNaoPaga() {
		Instant later = DAY.plusDays(3).atStartOfDay(com.socialcoisa.rede.coin.economy.PlatformClock.ZONE)
			.toInstant();
		assertThat(policy.evaluate(new RbuEligibilityPolicy.AccountSnapshot(profile("u3", later, true), null), DAY))
			.isEqualTo(RbuEligibility.CREATED_DURING_PERIOD);
	}

	@Test
	void identidadeNaoVerificadaNaoRecebe() {
		assertThat(policy.evaluate(new RbuEligibilityPolicy.AccountSnapshot(profile("u4", CREATED_LONG_AGO, false),
			null), DAY)).isEqualTo(RbuEligibility.IDENTITY_UNVERIFIED);
	}

	@Test
	void suspendidaPausaSemConfiscar() {
		var sanction = UserSanction.suspended("s1", "u5", null, "revisão", CREATED_LONG_AGO);
		assertThat(policy.evaluate(new RbuEligibilityPolicy.AccountSnapshot(profile("u5", CREATED_LONG_AGO, true),
			sanction), DAY)).isEqualTo(RbuEligibility.SUSPENDED);
	}

	@Test
	void banidaNaoRecebe() {
		var ban = UserSanction.ban("s2", "u6", null, "fraude", CREATED_LONG_AGO);
		assertThat(policy.evaluate(new RbuEligibilityPolicy.AccountSnapshot(profile("u6", CREATED_LONG_AGO, true),
			ban), DAY)).isEqualTo(RbuEligibility.BANNED);
	}

	@Test
	void sançãoRemovidaVoltaAReceber() {
		var removed = UserSanction.restore("s3", "u7", null, SanctionType.SUSPENDED, "ok", SanctionStatus.REMOVED,
			CREATED_LONG_AGO, CREATED_LONG_AGO, "admin");
		assertThat(policy.evaluate(new RbuEligibilityPolicy.AccountSnapshot(profile("u7", CREATED_LONG_AGO, true),
			removed), DAY)).isEqualTo(RbuEligibility.ELIGIBLE);
	}

	@Test
	void contaExcluidaNaoRecebe() {
		UserProfile removed = profile("u8", CREATED_LONG_AGO, true);
		removed.anonymize("x@anon.invalid", "removed-u8", CREATED_LONG_AGO);
		assertThat(policy.evaluate(new RbuEligibilityPolicy.AccountSnapshot(removed, null), DAY))
			.isEqualTo(RbuEligibility.DELETED);
	}

	@Test
	void quemNaoLogaNoDiaNaoRecebe() {
		assertThat(policy.evaluate(new RbuEligibilityPolicy.AccountSnapshot(profile("u11", CREATED_LONG_AGO, true),
			null, false), DAY)).isEqualTo(RbuEligibility.INACTIVE);
	}

	@Test
	void tallyContaCadaMotivo() {
		var tally = RbuEligibilityPolicy.tally(java.util.Map.of("a", RbuEligibility.ELIGIBLE, "b",
			RbuEligibility.ELIGIBLE, "c", RbuEligibility.BANNED));
		assertThat(tally.get(RbuEligibility.ELIGIBLE)).isEqualTo(2);
		assertThat(tally.get(RbuEligibility.BANNED)).isEqualTo(1);
	}

	@Test
	void soElegivelEPagavel() {
		for (RbuEligibility value : RbuEligibility.values()) {
			assertThat(value.payable()).isEqualTo(value == RbuEligibility.ELIGIBLE);
		}
	}

	@Test
	void politicaInicialTemOsCampoDeConfiguracao() {
		assertThat(RbuPolicy.DEFAULT_DAILY_MF).isEqualTo(3_000L);
		assertThat(new RbuEligibilityPolicy(5).evaluate(new RbuEligibilityPolicy.AccountSnapshot(profile("u9",
			CREATED_LONG_AGO.plusSeconds(6 * 86400), true), null), DAY)).isEqualTo(RbuEligibility.ELIGIBLE);
		assertThat(new RbuEligibilityPolicy(5).evaluate(new RbuEligibilityPolicy.AccountSnapshot(
			profile("u10", DAY.atStartOfDay(com.socialcoisa.rede.coin.economy.PlatformClock.ZONE).toInstant(), true),
			null), DAY.plusDays(4)))
			.as("conta aberta em 03/12 com idade mínima de 5 dias só recebe a partir de 08/12")
			.isEqualTo(RbuEligibility.ACCOUNT_TOO_NEW);
	}

	@Test
	void listaDeMotivosCobreOEnumInteiro() {
		assertThat(policy.allReasons()).containsExactlyInAnyOrder(RbuEligibility.values());
		assertThat(RbuEligibility.values()).isNotEmpty();
	}

	private static UserProfile profile(String id, Instant createdAt, boolean verified) {
		UserProfile profile = UserProfile.create(id, "user-" + id, id + "@test.com", "Nome", null, createdAt);
		if (verified) {
			profile.markEmailVerified(createdAt);
		}
		return profile;
	}
}
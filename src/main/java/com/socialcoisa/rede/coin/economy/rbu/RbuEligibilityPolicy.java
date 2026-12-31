package com.socialcoisa.rede.coin.economy.rbu;

import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.socialcoisa.rede.coin.economy.PlatformClock;
import com.socialcoisa.rede.moderation.domain.SanctionType;
import com.socialcoisa.rede.moderation.domain.UserSanction;
import com.socialcoisa.rede.profile.domain.UserProfile;

/**
 * A lista de contas que podem receber RBU num período, e por quê (ver {@link RbuEligibility}).
 *
 * <p>Lê o estado ATUAL do perfil e da sanção ativa: suspensão, banimento e exclusão são estado
 * de conta, não histórico. Reativada (sanção removida) volta a receber do dia seguinte.</p>
 */
@Component
public class RbuEligibilityPolicy {

	private final int minimumAccountAgeDays;

	public RbuEligibilityPolicy(@Value("${rede.coin.rbu.min-account-age-days:2}") int minimumAccountAgeDays) {
		this.minimumAccountAgeDays = Math.max(0, minimumAccountAgeDays);
	}

	/** Um perfil e a sanção ativa dele (se houver). */
	public record AccountSnapshot(UserProfile profile, UserSanction activeSanction, boolean activeOnDay) {
		public AccountSnapshot(UserProfile profile, UserSanction activeSanction) {
			this(profile, activeSanction, true);
		}
	}

	/** O veredito desta conta para o dia {@code day} (data de São Paulo). */
	public RbuEligibility evaluate(AccountSnapshot account, LocalDate day) {
		UserProfile profile = account.profile();
		if (profile.removed()) {
			return RbuEligibility.DELETED;
		}
		UserSanction sanction = account.activeSanction();
		if (sanction != null && sanction.isActive()) {
			SanctionType type = sanction.type();
			if (type == SanctionType.BAN || type == SanctionType.PERMABAN) {
				return RbuEligibility.BANNED;
			}
			if (type == SanctionType.SUSPENDED) {
				return RbuEligibility.SUSPENDED;
			}
		}
		if (!profile.identityVerified()) {
			return RbuEligibility.IDENTITY_UNVERIFIED;
		}
		if (profile.createdAt() == null) {
			return RbuEligibility.CREATED_DURING_PERIOD;
		}
		LocalDate createdOn = profile.createdAt().atZone(PlatformClock.ZONE).toLocalDate();
		if (createdOn.isAfter(day)) {
			// O dia pedido é antes de a conta existir.
			return RbuEligibility.CREATED_DURING_PERIOD;
		}
		if (createdOn.plusDays(minimumAccountAgeDays).isAfter(day)) {
			return RbuEligibility.ACCOUNT_TOO_NEW;
		}
		if (!account.activeOnDay()) {
			return RbuEligibility.INACTIVE;
		}
		return RbuEligibility.ELIGIBLE;
	}

	/** Classifica as contas para o dia; quem não pode receber aparece com o motivo. */
	public Map<String, RbuEligibility> classify(Collection<AccountSnapshot> accounts, LocalDate day) {
		Map<String, RbuEligibility> result = new HashMap<>();
		for (AccountSnapshot account : accounts) {
			result.put(account.profile().id(), evaluate(account, day));
		}
		return result;
	}

	/** Agrupa por motivo (contagem para a view do ciclo). */
	public static Map<RbuEligibility, Integer> tally(Map<String, RbuEligibility> classified) {
		Map<RbuEligibility, Integer> counts = new java.util.EnumMap<>(RbuEligibility.class);
		for (RbuEligibility eligibility : classified.values()) {
			counts.merge(eligibility, 1, Integer::sum);
		}
		return counts;
	}

	public List<RbuEligibility> allReasons() {
		return List.of(RbuEligibility.values());
	}
}
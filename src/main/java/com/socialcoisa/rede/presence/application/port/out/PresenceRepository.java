package com.socialcoisa.rede.presence.application.port.out;

import java.time.Instant;
import java.util.Optional;

import com.socialcoisa.rede.presence.domain.PresenceStatus;
import com.socialcoisa.rede.presence.domain.UserPresence;

public interface PresenceRepository {

	Optional<UserPresence> findByUserId(String userId);

	void setStatus(String userId, PresenceStatus status, Instant seenAt);

	void touch(String userId, Instant seenAt);

	/** Registra que a pessoa logou/esteve ativa naquele dia (São Paulo). */
	void markDay(String userId, java.time.LocalDate day);

	/** Contas com presença no dia pedido. */
	java.util.Set<String> usersSeenOn(java.time.LocalDate day);

	/** Contas com pelo menos um login no intervalo [fromInclusive, toExclusive). */
	java.util.Set<String> usersSeenBetween(java.time.LocalDate fromInclusive, java.time.LocalDate toExclusive);
}

package com.socialcoisa.rede.coin.domain;

import java.time.Instant;

/**
 * Estado persistido da economia da faísca: piso normal (evolutivo, nunca desce), maior cotação já
 * atingida (base do piso evolutivo) e até quando vale o piso reforçado de R$ 0,10 (30 dias após a
 * cotação encostar em R$ 1,00).
 */
public record CoinEconomyState(long floorMicros, long peakMicros, Instant boostUntil, Instant updatedAt) {

	public static CoinEconomyState initial(long minMicros, long peakMicros, Instant now) {
		return new CoinEconomyState(Math.max(1, minMicros), Math.max(minMicros, peakMicros), null, now);
	}
}

package com.socialcoisa.rede.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.shared.web.ApiException;

class UserRateLimiterTests {

	@Test
	void sinalDeChamadaTemLimitePorUsuario() {
		UserRateLimiter limiter = new UserRateLimiter(
			Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC), event -> {},
			10, 60, 30, 60, 100, 30, 10, 60, 60, 1, 3, 60, 20, 60, 2, 1, 20, 1.0);

		limiter.require("user-a", UserRateLimiter.CALL_SIGNAL);
		limiter.require("user-a", UserRateLimiter.CALL_SIGNAL);
		assertThatThrownBy(() -> limiter.require("user-a", UserRateLimiter.CALL_SIGNAL))
			.isInstanceOf(ApiException.class)
			.satisfies(error -> {
				ApiException api = (ApiException) error;
				assertThat(api.status()).isEqualTo(429);
				assertThat(api.code()).isEqualTo("RATE_LIMIT_EXCEEDED");
			});

		// O teto é por conta: outra pessoa segue podendo sinalizar.
		limiter.require("user-b", UserRateLimiter.CALL_SIGNAL);
	}
}

package com.socialcoisa.rede.calls;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.calls.application.CallMediaSettings;

/** Parâmetros ICE da chamada P2P: STUN sempre que configurado e TURN efêmero pelo HMAC do coturn. */
class CallMediaSettingsTests {

	@Test
	void onlyStunWhenNoTurnIsConfigured() {
		CallMediaSettings media = new CallMediaSettings("stun:a.example:3478, stun:b.example:3478", "", "", 3600, 180);
		var servers = media.iceServers("user_1", Instant.parse("2027-01-01T00:00:00Z"));
		assertThat(servers).hasSize(1);
		assertThat(servers.get(0).urls()).containsExactly("stun:a.example:3478", "stun:b.example:3478");
		assertThat(servers.get(0).username()).isNull();
		assertThat(servers.get(0).credential()).isNull();
		assertThat(media.signalPollIntervalMs()).isEqualTo(1_500);
		assertThat(media.signalTtlSeconds()).isEqualTo(180);
	}

	@Test
	void turnGetsShortLivedCoturnCredentialNeverTheSharedSecret() throws Exception {
		CallMediaSettings media = new CallMediaSettings("stun:stun.example:19302",
			"turn:turn.example:3478?transport=udp,turns:turn.example:5349", "shared-secret", 3600, 180);
		Instant now = Instant.parse("2027-01-01T00:00:00Z");
		var servers = media.iceServers("user_42", now);

		assertThat(servers).hasSize(2);
		var turn = servers.get(1);
		assertThat(turn.urls()).containsExactly("turn:turn.example:3478?transport=udp",
			"turns:turn.example:5349");
		long expiry = now.getEpochSecond() + 3600;
		String username = expiry + ":user_42";
		assertThat(turn.username()).isEqualTo(username);

		Mac mac = Mac.getInstance("HmacSHA1");
		mac.init(new SecretKeySpec("shared-secret".getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
		String expected = Base64.getEncoder().encodeToString(mac.doFinal(username.getBytes(StandardCharsets.UTF_8)));
		assertThat(turn.credential()).isEqualTo(expected);
		assertThat(turn.credential()).isNotEqualTo("shared-secret");
	}

	@Test
	void turnWithoutSecretIsOmittedAndTtlHasAFloor() {
		CallMediaSettings noSecret = new CallMediaSettings("stun:stun.example:19302", "turn:turn.example:3478", "", 3600, 180);
		assertThat(noSecret.iceServers("user_1", Instant.now())).hasSize(1);

		CallMediaSettings shortTtl = new CallMediaSettings("", "turn:turn.example:3478", "s", 5, 1);
		Instant now = Instant.parse("2027-01-01T00:00:00Z");
		var turn = shortTtl.iceServers("u", now).get(0);
		// Sem STUN configurado, sobra só o TURN; o prazo mínimo é 60 s e o TTL do sinal, 30 s.
		assertThat(turn.username()).isEqualTo((now.getEpochSecond() + 60) + ":u");
		assertThat(shortTtl.signalTtlSeconds()).isEqualTo(30);
		assertThat(shortTtl.signalPollIntervalMs()).isPositive();
	}
}

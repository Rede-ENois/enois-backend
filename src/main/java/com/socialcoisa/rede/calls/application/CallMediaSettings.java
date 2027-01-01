package com.socialcoisa.rede.calls.application;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Objects;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Parâmetros das chamadas P2P: servidores ICE que o navegador usa e prazos da sinalização.
 *
 * <p>Não existe servidor de mídia do Énóis: o áudio/vídeo vai direto de um navegador ao outro. O
 * TURN, quando configurado, é só retransmissão para NAT restritivo — nunca hospeda a chamada nem
 * controla quem entra. A credencial do TURN é efêmera e derivada do HMAC do coturn REST, para o
 * segredo compartilhado nunca sair do backend.
 */
@Component
public class CallMediaSettings {

	public static final int SIGNAL_MAX_BYTES = 32_768;
	public static final int SIGNAL_TTL_SECONDS_FALLBACK = 180;
	public static final long SIGNAL_POLL_INTERVAL_MS = 1_500;

	private final List<String> stunUrls;
	private final List<String> turnUrls;
	private final String turnSharedSecret;
	private final long turnTtlSeconds;
	private final int signalTtlSeconds;

	public CallMediaSettings(@Value("${rede.calls.p2p.stun-urls:stun:stun.l.google.com:19302}") String stunUrls,
			@Value("${rede.calls.p2p.turn-urls:}") String turnUrls,
			@Value("${rede.calls.p2p.turn-shared-secret:}") String turnSharedSecret,
			@Value("${rede.calls.p2p.turn-ttl-seconds:3600}") long turnTtlSeconds,
			@Value("${rede.calls.p2p.signal-ttl-seconds:180}") int signalTtlSeconds) {
		this.stunUrls = splitUrls(stunUrls);
		this.turnUrls = splitUrls(turnUrls);
		this.turnSharedSecret = turnSharedSecret == null ? "" : turnSharedSecret.trim();
		this.turnTtlSeconds = Math.max(60, turnTtlSeconds);
		this.signalTtlSeconds = Math.max(30, signalTtlSeconds);
	}

	/** ICE servers para um usuário: STUN fixo e, se configurado, TURN com credencial curta. */
	public List<IceServer> iceServers(String userId, Instant now) {
		List<IceServer> servers = new ArrayList<>();
		if (!stunUrls.isEmpty()) {
			servers.add(new IceServer(stunUrls, null, null));
		}
		if (!turnUrls.isEmpty() && !turnSharedSecret.isEmpty()) {
			long expiry = now.getEpochSecond() + turnTtlSeconds;
			String username = expiry + ":" + userId;
			servers.add(new IceServer(turnUrls, username, turnCredential(username)));
		}
		return List.copyOf(servers);
	}

	public int signalTtlSeconds() {
		return signalTtlSeconds;
	}

	public long signalPollIntervalMs() {
		return SIGNAL_POLL_INTERVAL_MS;
	}

	/** Fórmula do coturn `static-auth-secret`: base64(HMAC-SHA1(secret, username)). */
	private String turnCredential(String username) {
		try {
			Mac mac = Mac.getInstance("HmacSHA1");
			mac.init(new SecretKeySpec(turnSharedSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
			byte[] digest = mac.doFinal(username.getBytes(StandardCharsets.UTF_8));
			return Base64.getEncoder().encodeToString(digest);
		}
		catch (java.security.GeneralSecurityException failure) {
			// HmacSHA1 é obrigatório em toda JVM; se não existir, não há TURN utilizável.
			return "";
		}
	}

	private static List<String> splitUrls(String raw) {
		if (raw == null || raw.isBlank()) {
			return List.of();
		}
		return Arrays.stream(raw.split(","))
			.map(String::trim)
			.filter(value -> !value.isEmpty())
			.filter(Objects::nonNull)
			.toList();
	}

	/** Um servidor ICE no formato consumido por `RTCPeerConnection`. */
	public record IceServer(List<String> urls, String username, String credential) {
	}
}

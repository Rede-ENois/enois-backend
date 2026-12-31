package com.socialcoisa.rede.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.socialcoisa.rede.shared.web.TrustedOriginCors;

/**
 * Etapa D: limite de taxa próprio nas rotas públicas do nó BROWSER.
 *
 * <p>O que fica travado aqui: cada rota pública (desafio, credencial, heartbeat, permissões) tem
 * balde por IP; ao estourar devolve 429 com {@code BROWSER_RATE_LIMITED}, {@code Retry-After} e
 * CORS refletido só para origem confiável; o IP vizinho não paga pelo ataque de outro; GET de
 * permissões e POST de consumo dividem o balde de permissões; e o filtro não intercepta métodos
 * que não são POST/GET dessas rotas.</p>
 */
@Tag("critico")
class BrowserNodeRateLimitTests {

	private final Clock clock = Clock.fixed(Instant.parse("2026-12-29T12:00:00Z"), ZoneOffset.UTC);
	private final ClientIpResolver resolver = new ClientIpResolver();

	private BrowserNodeRateLimitFilter filter(int challengeLimit, int credentialLimit, int heartbeatLimit,
			int permissionLimit) {
		return filter(challengeLimit, credentialLimit, heartbeatLimit, permissionLimit, 600);
	}

	private BrowserNodeRateLimitFilter filter(int challengeLimit, int credentialLimit, int heartbeatLimit,
			int permissionLimit, int signalLimit) {
		IpRateLimiter limiter = new IpRateLimiter(clock, 5, 60, 20, 15, 5, 15, 5, 15, 10, 15, 20, 15, 5, 60,
			120, 15, 30, 60, 3, 60, 10, 15, 10, 5, 20, 5, 600, 1,
			challengeLimit, 15, credentialLimit, 5, heartbeatLimit, 5, permissionLimit, 5, signalLimit, 5, 60, 15);
		return new BrowserNodeRateLimitFilter(limiter, resolver);
	}

	private static MockHttpServletRequest request(String method, String path, String ip, boolean trustedOrigin) {
		MockHttpServletRequest request = new MockHttpServletRequest(method, path);
		request.addHeader("Origin", "https://enois.ia.br");
		request.addHeader("X-Forwarded-For", ip);
		if (trustedOrigin) {
			TrustedOriginCors.markTrusted(request, "https://enois.ia.br");
		}
		return request;
	}

	private static MockHttpServletResponse call(BrowserNodeRateLimitFilter filter, MockHttpServletRequest request)
			throws Exception {
		MockHttpServletResponse response = new MockHttpServletResponse();
		filter.doFilter(request, response, new MockFilterChain());
		return response;
	}

	@Test
	void desafio_e_limitado_por_ip_com_429_code_retry_after_e_cors() throws Exception {
		BrowserNodeRateLimitFilter filter = filter(2, 2, 3, 2);

		assertThat(call(filter, request("POST", "/network/browser-nodes/challenge", "203.0.113.50", true))
			.getStatus()).isEqualTo(200);
		assertThat(call(filter, request("POST", "/network/browser-nodes/challenge", "203.0.113.50", true))
			.getStatus()).isEqualTo(200);
		MockHttpServletResponse blocked = call(filter,
			request("POST", "/network/browser-nodes/challenge", "203.0.113.50", true));
		assertThat(blocked.getStatus()).isEqualTo(429);
		assertThat(blocked.getHeader("Retry-After")).isEqualTo("60");
		assertThat(blocked.getHeader("Access-Control-Allow-Origin")).isEqualTo("https://enois.ia.br");
		assertThat(blocked.getHeader("Access-Control-Allow-Credentials")).isEqualTo("true");
		assertThat(blocked.getHeader("Vary")).contains("Origin");
		assertThat(blocked.getHeader("Access-Control-Allow-Headers")).isNotBlank();
		assertThat(blocked.getContentAsString()).contains("BROWSER_RATE_LIMITED");

		// O vizinho não paga pelo ataque de outro IP.
		assertThat(call(filter, request("POST", "/network/browser-nodes/challenge", "203.0.113.51", true))
			.getStatus()).isEqualTo(200);
	}

	@Test
	void origem_nao_confiavel_nao_recebe_cors_credenciado() throws Exception {
		BrowserNodeRateLimitFilter filter = filter(1, 1, 1, 1);

		assertThat(call(filter, request("POST", "/network/browser-nodes/challenge", "203.0.113.60", false))
			.getStatus()).isEqualTo(200);
		MockHttpServletResponse blocked = call(filter,
			request("POST", "/network/browser-nodes/challenge", "203.0.113.60", false));
		assertThat(blocked.getStatus()).isEqualTo(429);
		assertThat(blocked.getHeader("Access-Control-Allow-Origin")).isNull();
		assertThat(blocked.getHeader("Access-Control-Allow-Credentials")).isNull();
		assertThat(blocked.getContentAsString()).contains("BROWSER_RATE_LIMITED");
	}

	@Test
	void cada_rota_publica_tem_balde_proprio_e_permissao_conta_get_e_post() throws Exception {
		BrowserNodeRateLimitFilter filter = filter(1, 1, 2, 2);

		// Desafio e credencial têm baldes independentes.
		assertThat(call(filter, request("POST", "/network/browser-nodes/challenge", "203.0.113.70", true))
			.getStatus()).isEqualTo(200);
		assertThat(call(filter, request("POST", "/network/browser-nodes/challenge", "203.0.113.70", true))
			.getStatus()).isEqualTo(429);
		assertThat(call(filter, request("POST", "/network/browser-nodes/me/credential", "203.0.113.70", true))
			.getStatus()).isEqualTo(200);
		assertThat(call(filter, request("POST", "/network/browser-nodes/me/credential", "203.0.113.70", true))
			.getStatus()).isEqualTo(429);

		// Heartbeat: dois passam, o terceiro é barrado; outro IP segue livre.
		assertThat(call(filter, request("POST", "/network/browser-nodes/me/heartbeat", "203.0.113.70", true))
			.getStatus()).isEqualTo(200);
		assertThat(call(filter, request("POST", "/network/browser-nodes/me/heartbeat", "203.0.113.70", true))
			.getStatus()).isEqualTo(200);
		assertThat(call(filter, request("POST", "/network/browser-nodes/me/heartbeat", "203.0.113.70", true))
			.getStatus()).isEqualTo(429);
		assertThat(call(filter, request("POST", "/network/browser-nodes/me/heartbeat", "203.0.113.71", true))
			.getStatus()).isEqualTo(200);

		// GET de permissões e POST de consumo dividem o mesmo balde.
		assertThat(call(filter, request("GET", "/network/browser-nodes/me/permissions", "203.0.113.72", true))
			.getStatus()).isEqualTo(200);
		assertThat(call(filter, request("POST", "/network/browser-nodes/me/permissions/consume", "203.0.113.72",
			true)).getStatus()).isEqualTo(200);
		assertThat(call(filter, request("GET", "/network/browser-nodes/me/permissions", "203.0.113.72", true))
			.getStatus()).isEqualTo(429);
		assertThat(call(filter, request("POST", "/network/browser-nodes/me/permissions/consume", "203.0.113.72",
			true)).getStatus()).isEqualTo(429);

		// Método fora das regras não é contado; OPTIONS não vira 429.
		for (int i = 0; i < 5; i++) {
			assertThat(call(filter, request("GET", "/network/browser-nodes/challenge", "203.0.113.73", true))
				.getStatus()).isEqualTo(200);
			assertThat(call(filter, request("OPTIONS", "/network/browser-nodes/me/permissions/consume",
				"203.0.113.73", true)).getStatus()).isEqualTo(200);
		}

		// Barra no fim e prefixo de contexto são normalizados antes de casar a regra.
		assertThat(call(filter, request("POST", "/network/browser-nodes/challenge/", "203.0.113.74", true))
			.getStatus()).isEqualTo(200);
		assertThat(call(filter, request("POST", "/network/browser-nodes/challenge/", "203.0.113.74", true))
			.getStatus()).isEqualTo(429);

		MockHttpServletRequest withContext = new MockHttpServletRequest("POST",
			"/api/network/browser-nodes/me/heartbeat");
		withContext.setContextPath("/api");
		withContext.addHeader("Origin", "https://enois.ia.br");
		withContext.addHeader("X-Forwarded-For", "203.0.113.75");
		TrustedOriginCors.markTrusted(withContext, "https://enois.ia.br");
		assertThat(call(filter, withContext).getStatus()).isEqualTo(200);
		assertThat(call(filter, withContext).getStatus()).isEqualTo(200);
		assertThat(call(filter, withContext).getStatus()).isEqualTo(429);
	}

	@Test
	void sinalizacao_e_descoberta_de_pares_dividem_o_balde_de_sinal() throws Exception {
		BrowserNodeRateLimitFilter filter = filter(10, 10, 10, 10, 2);

		// GET de pares, POST de sinal, GET da caixa e DELETE de confirmação dividem o mesmo balde.
		assertThat(call(filter, request("GET", "/network/browser-nodes/me/peers", "203.0.113.80", true))
			.getStatus()).isEqualTo(200);
		assertThat(call(filter, request("POST", "/network/browser-nodes/me/signals", "203.0.113.80", true))
			.getStatus()).isEqualTo(200);
		assertThat(call(filter, request("GET", "/network/browser-nodes/me/signals", "203.0.113.80", true))
			.getStatus()).isEqualTo(429);
		assertThat(call(filter, request("DELETE", "/network/browser-nodes/me/signals/nbs_1", "203.0.113.80",
			true)).getStatus()).isEqualTo(429);

		// Outro IP tem o próprio orçamento, e OPTIONS não é contado como sinal.
		assertThat(call(filter, request("GET", "/network/browser-nodes/me/peers", "203.0.113.81", true))
			.getStatus()).isEqualTo(200);
		for (int i = 0; i < 5; i++) {
			assertThat(call(filter, request("OPTIONS", "/network/browser-nodes/me/signals", "203.0.113.82",
				true)).getStatus()).isEqualTo(200);
		}
		assertThat(call(filter, request("POST", "/network/browser-nodes/me/signals", "203.0.113.82", true))
			.getStatus()).isEqualTo(200);
	}
}

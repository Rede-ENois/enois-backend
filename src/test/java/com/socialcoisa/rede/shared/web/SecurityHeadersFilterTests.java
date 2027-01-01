package com.socialcoisa.rede.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import jakarta.servlet.http.Cookie;

class SecurityHeadersFilterTests {

	private MockHttpServletResponse run(MockHttpServletRequest request) throws Exception {
		MockHttpServletResponse response = new MockHttpServletResponse();
		new SecurityHeadersFilter().doFilter(request, response, new MockFilterChain());
		return response;
	}

	@Test
	void setsIsolationHeadersOnEveryResponse() throws Exception {
		MockHttpServletResponse response = run(new MockHttpServletRequest("GET", "/posts"));
		assertThat(response.getHeader("Cross-Origin-Opener-Policy")).isEqualTo("same-origin");
		assertThat(response.getHeader("Cross-Origin-Resource-Policy")).isEqualTo("same-site");
		assertThat(response.getHeader("Cache-Control")).isNull();
	}

	@Test
	void authenticatedByHeaderIsNotCached() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/auth/me");
		request.addHeader("X-Session-Token", "token");
		assertThat(run(request).getHeader("Cache-Control")).isEqualTo("no-store");
	}

	@Test
	void authenticatedByCookieIsNotCached() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/auth/me");
		request.setCookies(new Cookie("enois_session", "token"));
		assertThat(run(request).getHeader("Cache-Control")).isEqualTo("no-store");
	}

	@Test
	void aMidiaFicaSoNaPropriaPagina() throws Exception {
		String policy = run(new MockHttpServletRequest("GET", "/version")).getHeader("Permissions-Policy");
		assertThat(policy).isEqualTo(
			"geolocation=(), microphone=(self), camera=(self), display-capture=(self)");
	}

	@Test
	void oQuadroDoKofNaoECaminhoDesteBackend() throws Exception {
		// O quadro do KofScript e servido pelo front (`/kof/*` da propria app): aqui e um caminho
		// comum, e caminho comum leva a fechadura contra embutir como qualquer outro.
		MockHttpServletResponse response = run(new MockHttpServletRequest("GET", "/kof/kof-sandbox.html"));
		assertThat(response.getHeader("X-Frame-Options")).isEqualTo("DENY");
		assertThat(response.getHeader("Content-Security-Policy")).isEqualTo(
			"default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");
	}

	@Test
	void paginaDeDocumentacaoFicaForaDaCspRestritiva() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/swagger-ui/index.html");
		request.setRequestURI("/swagger-ui/index.html");
		assertThat(run(request).getHeader("Content-Security-Policy")).isEqualTo("frame-ancestors 'none'");
	}

	@Test
	void paginaDeDocumentacaoComContextoDaAplicacaoTambemFicaFora() throws Exception {
		// Em producao a aplicacao roda sob `/api`: o URI cru comeca com o contexto.
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/swagger-ui/index.html");
		request.setContextPath("/api");
		request.setRequestURI("/api/swagger-ui/index.html");
		assertThat(run(request).getHeader("Content-Security-Policy")).isEqualTo("frame-ancestors 'none'");
	}

	@Test
	void caminhoParecidoComDocumentacaoNaoGanhaACspAberta() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/swagger-ui-evil/index.html");
		request.setRequestURI("/swagger-ui-evil/index.html");
		assertThat(run(request).getHeader("Content-Security-Policy")).isEqualTo(
			"default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");
	}
}

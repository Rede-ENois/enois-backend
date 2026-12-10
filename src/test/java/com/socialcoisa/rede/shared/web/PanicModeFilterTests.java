package com.socialcoisa.rede.shared.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.socialcoisa.rede.shared.security.PanicModeService;

/**
 * O 429 do pânico cai no navegador como "falha de rede" e esconde o motivo quando sai sem os
 * cabeçalhos de CORS (#1322): a recusa do upload em comunidade aparecia como erro de rede. Só a
 * origem que o portão marcou como confiável é refletida — a recusa não abre a API para terceiro.
 */
@Tag("critico")
class PanicModeFilterTests {

	private final PanicModeService panic = mock(PanicModeService.class);

	private PanicModeFilter filter() {
		return new PanicModeFilter(panic);
	}

	private static MockHttpServletRequest post() {
		var request = new MockHttpServletRequest("POST", "/feed/posts");
		request.setRequestURI("/feed/posts");
		return request;
	}

	@Test
	void refusalCarriesCorsForTheOriginTheGateMarkedTrusted() throws Exception {
		when(panic.active()).thenReturn(true);
		var request = post();
		TrustedOriginCors.markTrusted(request, "https://enois.ia.br");
		var response = new MockHttpServletResponse();

		filter().doFilter(request, response, new MockFilterChain());

		assertThat(response.getStatus()).isEqualTo(429);
		assertThat(response.getHeader("Access-Control-Allow-Origin")).isEqualTo("https://enois.ia.br");
		assertThat(response.getHeader("Access-Control-Allow-Credentials")).isEqualTo("true");
		assertThat(response.getContentAsString()).contains("PANIC_MODE");
	}

	@Test
	void refusalCarriesNoCorsForAnOriginTheGateDidNotMark() throws Exception {
		when(panic.active()).thenReturn(true);
		var response = new MockHttpServletResponse();

		filter().doFilter(post(), response, new MockFilterChain());

		assertThat(response.getStatus()).isEqualTo(429);
		assertThat(response.getHeader("Access-Control-Allow-Origin")).isNull();
		assertThat(response.getHeader("Access-Control-Allow-Credentials")).isNull();
	}

	@Test
	void readsPassThroughWhileThePanicIsOn() {
		when(panic.active()).thenReturn(true);
		var chain = new MockFilterChain();

		try {
			filter().doFilter(new MockHttpServletRequest("GET", "/feed"), new MockHttpServletResponse(), chain);
		}
		catch (Exception failure) {
			throw new AssertionError(failure);
		}

		assertThat(chain.getRequest()).isNotNull();
	}
}
package com.socialcoisa.rede.apiv1.origins;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * A recusa do portão de origem em rota de admin saía sem CORS, e o navegador mostrava "falha de
 * rede" no lugar do {@code ORIGIN_NOT_TRUSTED} (#1322). A origem confiável — aqui um subdomínio de
 * curinga aceito nas rotas normais, mas não em admin — recebe a recusa legível com o cabeçalho,
 * sem credencial. Origem não cadastrada continua sem o cabeçalho: ali a recusa é a própria recusa.
 */
@Tag("critico")
class RequestOriginFilterCorsTests {

	private static final String WILDCARD = "https://subdominio.b7cloud.com.br";
	private static final String STRANGER = "https://evil.example";

	private final DeveloperOriginService origins = mock(DeveloperOriginService.class);
	private final OriginAbuseGuard abuse = mock(OriginAbuseGuard.class);
	private final AppOriginRegistry registry = new AppOriginRegistry("https://enois.ia.br",
		"https://*.b7cloud.com.br", true);

	private RequestOriginFilter filter() {
		when(origins.allowedOrigins()).thenReturn(java.util.Set.of());
		return new RequestOriginFilter(origins, abuse, registry, true);
	}

	private static MockHttpServletRequest get(String path, String origin) {
		var request = new MockHttpServletRequest("GET", path);
		request.setRequestURI(path);
		request.addHeader("Origin", origin);
		return request;
	}

	@Test
	void adminRefusalCarriesCorsForATrustedOriginWithoutCredentials() throws Exception {
		var response = new MockHttpServletResponse();

		filter().doFilter(get("/admin/panic", WILDCARD), response, new MockFilterChain());

		assertThat(response.getStatus()).isEqualTo(403);
		assertThat(response.getContentAsString()).contains("ORIGIN_NOT_TRUSTED");
		assertThat(response.getHeader("Access-Control-Allow-Origin")).isEqualTo(WILDCARD);
		assertThat(response.getHeader("Access-Control-Allow-Credentials")).isNull();
	}

	@Test
	void refusalOfAnUnregisteredOriginCarriesNoCors() throws Exception {
		var response = new MockHttpServletResponse();

		filter().doFilter(get("/admin/panic", STRANGER), response, new MockFilterChain());

		assertThat(response.getStatus()).isEqualTo(403);
		assertThat(response.getContentAsString()).contains("ORIGIN_NOT_ALLOWED");
		assertThat(response.getHeader("Access-Control-Allow-Origin")).isNull();
		assertThat(response.getHeader("Access-Control-Allow-Credentials")).isNull();
	}
}
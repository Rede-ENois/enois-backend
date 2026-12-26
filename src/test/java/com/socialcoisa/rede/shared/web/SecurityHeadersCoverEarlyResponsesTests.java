package com.socialcoisa.rede.shared.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Os headers de seguranca precisam estar em TODA resposta, inclusive nas que um filtro responde e
 * sai sem chamar o resto da cadeia: a recusa do portao de origem (403, JSON de erro), o preflight
 * (204), a superficie fora da rota (200 em branco) e o panic mode (503). O
 * {@link SecurityHeadersFilter} roda primeiro exatamente por isso — sem a ordem, so o controller
 * recebia os headers e essas respostas saiam sem CSP nenhuma.
 */
@Tag("critico")
@SpringBootTest(properties = {
		"rede.origins.enforce=true",
		"rede.cors.allowed-origins=https://enois-qa.b7cloud.tech"
})
@AutoConfigureMockMvc
class SecurityHeadersCoverEarlyResponsesTests {

	private static final String APP_ORIGIN = "https://enois-qa.b7cloud.tech";
	private static final String STRANGER = "https://teste-validacao.example";
	private static final String STRICT_CSP = "default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'";

	@Autowired
	private MockMvc mockMvc;

	@Test
	void recusaDoPortaoDeOrigemLevaOsHeadersDeSeguranca() throws Exception {
		mockMvc.perform(post("/auth/signup")
				.header("Origin", STRANGER)
				.header("Idempotency-Key", "headers-origin-signup")
				.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
				.content("{}"))
			.andExpect(status().isForbidden())
			.andExpect(header().string("Content-Security-Policy", STRICT_CSP))
			.andExpect(header().string("X-Content-Type-Options", "nosniff"))
			.andExpect(header().string("X-Frame-Options", "DENY"))
			.andExpect(header().string("Referrer-Policy", "no-referrer"));
	}

	@Test
	void preflightTambemLevaOsHeadersDeSeguranca() throws Exception {
		mockMvc.perform(options("/posts")
				.header("Origin", APP_ORIGIN)
				.header("Access-Control-Request-Method", "GET"))
			.andExpect(status().is2xxSuccessful())
			.andExpect(header().string("Content-Security-Policy", STRICT_CSP))
			.andExpect(header().string("X-Content-Type-Options", "nosniff"));
	}

	@Test
	void respostaPadronizadaForaDaSuperficieLevaOsHeadersDeSeguranca() throws Exception {
		mockMvc.perform(get("/caminho_sem_atribuicao_9f2c"))
			.andExpect(status().isOk())
			.andExpect(header().string("Content-Security-Policy", STRICT_CSP))
			.andExpect(header().string("X-Content-Type-Options", "nosniff"))
			.andExpect(header().string("X-Frame-Options", "DENY"));
	}
}

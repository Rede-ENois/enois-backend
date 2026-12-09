package com.socialcoisa.rede.apiv1.origins;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Os arquivos publicos do KofScript passam pelo gate de origem TAMBEM com `Origin` presente.
 *
 * <p>O pai busca o interpretador e o `pacote.json` por `fetch` com `credentials: omit`, e o
 * navegador manda `Origin` sempre que a origem difere — o gate recusava com 403 e o quadro ficava
 * sem interpretador. Sao dados publicos (a resposta ja sai com CORS `*`); o resto de `/kof/` e a
 * navegacao do quadro, que chega sem `Origin` e continua pelo caminho de sempre.</p>
 */
@Tag("critico")
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
	"rede.origins.enforce=true",
	"rede.cors.allowed-origins=https://enois.ia.br"
})
class KofAssetsOriginTests {

	private static final String FORA_DO_SITE = "https://qualquer-app.test";

	@Autowired
	private MockMvc mockMvc;

	@Test
	void runtimeEComOriginDeForaAindaSaiComCorsAberto() throws Exception {
		mockMvc.perform(get("/kof/kof-runtime.mjs").header("Origin", FORA_DO_SITE))
			.andExpect(status().isOk())
			.andExpect(header().string("Access-Control-Allow-Origin", "*"));
	}

	@Test
	void pacoteEComOriginDeForaAindaSaiComCorsAberto() throws Exception {
		mockMvc.perform(get("/kof/pacote.json").header("Origin", FORA_DO_SITE))
			.andExpect(status().isOk())
			.andExpect(header().string("Access-Control-Allow-Origin", "*"));
	}

	@Test
	void arquivosPublicosSemOriginContinuamSaindo() throws Exception {
		mockMvc.perform(get("/kof/pacote.json"))
			.andExpect(status().isOk());
		mockMvc.perform(get("/kof/kof-sandbox.html"))
			.andExpect(status().isOk())
			.andExpect(header().string("Content-Security-Policy",
				org.hamcrest.Matchers.containsString("frame-ancestors https://enois.ia.br")));
	}

	@Test
	void oGateContinuaBarrandoOQueNaoEAArquivoPublicoDeLeitura() throws Exception {
		// Escrita nunca passa. Um caminho `/kof/` desconhecido, com origem de fora, tambem nao chega
		// ao conteudo: cai na superficie de caminhos legados (resposta neutra), sem JSON nem arquivo.
		mockMvc.perform(post("/kof/pacote.json").header("Origin", FORA_DO_SITE))
			.andExpect(status().is4xxClientError());
		mockMvc.perform(get("/kof/outra-coisa").header("Origin", FORA_DO_SITE))
			.andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
	}
}
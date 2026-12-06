package com.socialcoisa.rede.deception;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * A camada desligada — o padrão de todo ambiente que não configurou nada. Nada muda no tráfego:
 * decoy moderno e caminho legado caem no que o aplicativo/fallback já faziam, e nenhum evento é
 * gravado.
 */
@SpringBootTest(properties = {
	"spring.datasource.url=jdbc:h2:mem:deception_off;MODE=MariaDB;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
	"rede.deception.enabled=false",
	"rede.deception.pasta-eventos=${java.io.tmpdir}/enois-deception-desligada"
})
@AutoConfigureMockMvc(print = org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint.NONE)
class DeceptionDesligadaTests {

	@Autowired DeceptionFilter filtro;
	@Autowired MockMvc mvc;

	@Test
	void filtroNaoTrataNemDecoyModernoNemLegado() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/deception/admin");
		MockHttpServletResponse response = new MockHttpServletResponse();
		MockFilterChain chain = new MockFilterChain();
		filtro.doFilter(request, response, chain);
		assertThat(chain.getRequest()).as("a requisição seguiu para a cadeia").isNotNull();
		assertThat(response.getContentAsString()).as("o filtro não escreveu a resposta").isEmpty();
	}

	@Test
	void caminhoLegadoContinuaSendoODoFallback() throws Exception {
		MvcResult resultado = mvc.perform(
				org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/wp-admin")).andReturn();
		// O fallback responde o documento legado: não é o decoy da camada (que não gravou evento).
		assertThat(resultado.getResponse().getStatus()).isEqualTo(200);
		assertThat(resultado.getResponse().getContentAsString()).isNotEmpty();
	}

	@Test
	void nadaEDegravadoNoArquivo() throws Exception {
		mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/deception/config"));
		assertThat(Files.exists(Path.of(System.getProperty("java.io.tmpdir"), "enois-deception-desligada",
			"eventos.jsonl"))).isFalse();
	}
}

package com.socialcoisa.rede.shared.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.moderation.application.HoneypotGuard;
import com.socialcoisa.rede.moderation.application.PostSpamAutomodService;
import com.socialcoisa.rede.moderation.application.SanctionService;
import com.socialcoisa.rede.shared.security.Hashes;

import tools.jackson.databind.ObjectMapper;

/**
 * A ordem do honeypot de escrita: o {@code DecoyBodyFilter} vê o corpo antes do controller e o
 * {@code WriteRouteInterceptor} decide pela rota. Rota que declara o campo segue inteira (cadastro,
 * post, comentário, empresas); qualquer outra é descartada com sucesso falso e ban.
 */
@SpringBootTest(properties = {
	"spring.datasource.url=jdbc:h2:mem:decoy-interceptor;MODE=MariaDB;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc(print = org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint.NONE)
class WriteRouteInterceptorTrapTests {

	private static final String ORIGIN = "https://enois.ia.br";

	@Autowired MockMvc mvc;
	@Autowired ObjectMapper json;
	@Autowired JdbcTemplate banco;
	@MockitoBean HoneypotGuard honeypots;
	@MockitoBean SanctionService sanctions;
	@MockitoBean PostSpamAutomodService automod;

	@Test
	void postDeclaraOcampoEBaneESegue() throws Exception {
		var autor = autenticar("trap_rotas");
		mvc.perform(post("/feed/posts").header("X-Session-Token", autor.token()).header("X-Client-Origin", ORIGIN)
			.header("Idempotency-Key", "trap-post-1").contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("topic", "TECNOLOGIA", "type", "INSIGHT", "content", "texto",
				"website", "https://bot.example"))))
			.andExpect(status().isCreated()).andReturn();
		verify(honeypots).triggered(org.mockito.ArgumentMatchers.eq(autor.userId()),
			org.mockito.ArgumentMatchers.eq("https://bot.example"), org.mockito.ArgumentMatchers.eq("/feed/posts"));
		assertThat(banco.queryForObject("select count(*) from posts where content = 'texto'", Integer.class)).isZero();
	}

	@Test
	void rotaSemOcampoBaneEDevolveSucessoFalso() throws Exception {
		var autor = autenticar("trap_patch");
		MvcResult resposta = mvc.perform(patch("/me/profile").header("X-Session-Token", autor.token())
			.header("X-Client-Origin", ORIGIN).header("Idempotency-Key", "trap-patch-1")
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("bio", "bio de bot", "website", "https://bot.example"))))
			.andReturn();
		assertThat(resposta.getResponse().getStatus()).isEqualTo(200);
		assertThat(resposta.getResponse().getContentAsString()).doesNotContain("bio de bot");
		verify(honeypots).triggered(org.mockito.ArgumentMatchers.eq(autor.userId()),
			org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq("/me/profile"));
	}

	@Test
	void empresaUsaOwebsiteComoCampoRealESemArmadilha() throws Exception {
		var dono = autenticar("trap_empresa");
		mvc.perform(post("/empresas").header("X-Session-Token", dono.token()).header("X-Client-Origin", ORIGIN)
			.header("Idempotency-Key", "trap-empresa-1").contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("name", "Site Ltda", "description", "Empresa de teste.",
				"sector", "Tecnologia", "size", "1-10", "location", "Remoto",
				"website", "https://bot.example"))))
			.andExpect(status().isOk()).andReturn();
		verify(honeypots, never()).triggered(anyString(), any(), any());
	}

	private TestAuthHelper.AuthSession autenticar(String nome) throws Exception {
		String email = nome + "@example.invalid";
		mvc.perform(post("/auth/signup").header("Idempotency-Key", "signup-" + nome).header("X-Client-Origin", ORIGIN)
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("name", nome, "role", "USER", "email", email,
				"password", "Test1234!", "acceptedTerms", true, "birthDate", "1990-05-10"))))
			.andExpect(status().isCreated());
		String confirmacao = "confirmacao-sintetica-trap-" + nome;
		banco.update("update pending_signups set token_hash = ? where email = ?", Hashes.sha256Hex(confirmacao), email);
		MvcResult sessao = mvc.perform(post("/auth/email/verify").contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("token", confirmacao)))).andExpect(status().isOk()).andReturn();
		String id = json.readTree(sessao.getResponse().getContentAsString()).path("user").path("id").asText();
		return new TestAuthHelper.AuthSession(TestAuthHelper.sessionToken(sessao), TestAuthHelper.refreshToken(sessao),
			id);
	}
}
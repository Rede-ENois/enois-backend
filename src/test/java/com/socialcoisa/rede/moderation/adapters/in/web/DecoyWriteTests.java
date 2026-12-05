package com.socialcoisa.rede.moderation.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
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

import com.socialcoisa.rede.moderation.application.PostSpamAutomodService;
import com.socialcoisa.rede.moderation.application.SanctionService;
import com.socialcoisa.rede.shared.security.Hashes;
import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.ObjectMapper;

/**
 * O campo-armadilha ({@code website}) preenchido numa escrita aciona o honeypot em TODA rota: o
 * {@code DecoyBodyFilter} vê o corpo antes do controller, o {@code WriteRouteInterceptor} resolve
 * a sessão, bane e devolve sucesso falso — e nada chega ao banco.
 */
@SpringBootTest(properties = {
	"spring.datasource.url=jdbc:h2:mem:decoy-honeypot;MODE=MariaDB;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
	"rede.security.honeypot-auto-ban=true"
})
@AutoConfigureMockMvc(print = org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint.NONE)
class DecoyWriteTests {

	private static final String ORIGIN = "https://enois.ia.br";

	@Autowired MockMvc mvc;
	@Autowired ObjectMapper json;
	@Autowired JdbcTemplate banco;
	@MockitoBean SanctionService sanctions;
	// A automação de spam chama o modelo a cada post sintético; o teste mede a armadilha, não o LLM.
	@MockitoBean PostSpamAutomodService automod;

	@Test
	void escritaComOcampoRecebeSucessoFalsoEBaneSemGravar() throws Exception {
		var autor = autenticar("decoy_escrita");
		String publicacao = criarPost(autor, "Texto sintetico antes da armadilha.");
		int antes = banco.queryForObject("select count(*) from comments where post_id = ?", Integer.class, publicacao);
		String perfilAntes = bio(autor);

		// Rota sem nenhuma checagem própria hoje (perfil): vale para ela também.
		MvcResult tentativa = mvc.perform(patch("/me/profile").header("X-Session-Token", autor.token())
			.header("X-Client-Origin", ORIGIN).header("Idempotency-Key", "decoy-pat-1")
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("bio", "bio de bot", "website", "https://bot.example"))))
			.andReturn();

		assertThat(tentativa.getResponse().getStatus()).isEqualTo(200);
		assertThat(tentativa.getResponse().getContentAsString()).as("sem eco do corpo").doesNotContain("bot.example");
		assertThat(bio(autor)).as("nada gravado").isEqualTo(perfilAntes);
		assertThat(banco.queryForObject("select count(*) from comments where post_id = ?", Integer.class,
			publicacao)).isEqualTo(antes);
		org.mockito.Mockito.verify(sanctions).banAuthor(org.mockito.ArgumentMatchers.any(),
			org.mockito.ArgumentMatchers.eq(autor.userId()),
			org.mockito.ArgumentMatchers.eq("honeypot"), org.mockito.ArgumentMatchers.any());
	}

	@Test
	void postEComentarioContinuamComASuaRespostaFalsa() throws Exception {
		var autor = autenticar("decoy_conteudo");
		MvcResult post = mvc.perform(post("/feed/posts").header("X-Session-Token", autor.token())
			.header("X-Client-Origin", ORIGIN).header("Idempotency-Key", "decoy-post-armadilha")
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("topic", "TECNOLOGIA", "type", "INSIGHT",
				"content", "post de bot", "website", "https://bot.example"))))
			.andExpect(status().isCreated()).andReturn();
		String idFalso = json.readTree(post.getResponse().getContentAsString()).path("id").asText();
		assertThat(banco.queryForObject("select count(*) from posts where id = ?", Integer.class, idFalso))
			.as("id falso nao existe").isZero();
		assertThat(banco.queryForObject("select count(*) from posts where content = ?", Integer.class, "post de bot"))
			.as("post de bot nao gravado").isZero();
	}

	@Test
	void semOcampoEEscritaNormal() throws Exception {
		var autor = autenticar("decoy_normal");
		String publicacao = criarPost(autor, "Texto sintetico sem armadilha.");
		mvc.perform(post("/feed/posts/{id}/comments", publicacao).header("X-Session-Token", autor.token())
			.header("X-Client-Origin", ORIGIN).header("Idempotency-Key", "decoy-normal-1")
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("content", "comentario de gente"))))
			.andExpect(status().isCreated());
		assertThat(banco.queryForObject("select count(*) from comments where post_id = ?", Integer.class, publicacao))
			.isEqualTo(1);
		org.mockito.Mockito.verifyNoInteractions(sanctions);
	}

	@Test
	void rotaDeComentarioQueNaoLeOcampoEDescartadaSemGravar() throws Exception {
		var autor = autenticar("decoy_comentario_editar");
		String publicacao = criarPost(autor, "Texto sintetico para o comentario.");
		MvcResult comentario = mvc.perform(post("/feed/posts/{id}/comments", publicacao)
			.header("X-Session-Token", autor.token()).header("X-Client-Origin", ORIGIN)
			.header("Idempotency-Key", "decoy-comentario-1").contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("content", "comentario de gente"))))
			.andExpect(status().isCreated()).andReturn();
		String comentarioId = json.readTree(comentario.getResponse().getContentAsString()).path("id").asString();

		// Editar comentário termina em /comments mas não lê o campo: tem de ser descartado.
		MvcResult edicao = mvc.perform(patch("/feed/posts/{id}/comments/{commentId}", publicacao, comentarioId)
			.header("X-Session-Token", autor.token()).header("X-Client-Origin", ORIGIN)
			.header("Idempotency-Key", "decoy-comentario-2").contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("content", "editado por bot", "website", "x"))))
			.andReturn();
		assertThat(edicao.getResponse().getStatus()).isEqualTo(200);
		assertThat(edicao.getResponse().getContentAsString()).doesNotContain("editado por bot");
		assertThat(banco.queryForObject("select content from comments where id = ?", String.class, comentarioId))
			.as("comentario de bot nao gravado").isEqualTo("comentario de gente");
		org.mockito.Mockito.verify(sanctions).banAuthor(org.mockito.ArgumentMatchers.any(),
			org.mockito.ArgumentMatchers.eq(autor.userId()),
			org.mockito.ArgumentMatchers.eq("honeypot"), org.mockito.ArgumentMatchers.any());
	}

	@Test
	void reacaoComOcampoNaoResponde201NemGrava() throws Exception {
		var autor = autenticar("decoy_reacao");
		String publicacao = criarPost(autor, "Texto sintetico para reagir.");

		MvcResult reacao = mvc.perform(post("/feed/posts/{id}/reactions", publicacao)
			.header("X-Session-Token", autor.token()).header("X-Client-Origin", ORIGIN)
			.header("Idempotency-Key", "decoy-reacao-1").contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("type", "LIKE", "website", "x"))))
			.andReturn();

		// Reação não cria recurso com id: 201 aqui denunciaria o descarte.
		assertThat(reacao.getResponse().getStatus()).isEqualTo(200);
		assertThat(reacao.getResponse().getContentAsString()).doesNotContain("honeypot_");
		assertThat(banco.queryForObject(
			"select count(*) from reactions where post_id = ?", Integer.class, publicacao))
			.as("reacao de bot nao gravada").isZero();
	}

	@Test
	void empresasTemWebsiteDeVerdadeENaoDisparaAArmadilha() throws Exception {
		var dono = autenticar("decoy_empresa");
		MvcResult empresa = mvc.perform(post("/empresas").header("X-Session-Token", dono.token())
			.header("X-Client-Origin", ORIGIN).header("Idempotency-Key", "decoy-empresa-1")
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("name", "Bot Ltda", "description", "Empresa de teste.",
				"sector", "Tecnologia", "size", "1-10", "location", "Remoto",
				"website", "https://bot.example"))))
			.andExpect(status().isOk()).andReturn();
		String id = json.readTree(empresa.getResponse().getContentAsString()).path("id").asString();
		assertThat(banco.queryForObject("select website from companies where id = ?", String.class, id))
			.as("site da empresa gravado como sempre").isEqualTo("https://bot.example");
		org.mockito.Mockito.verifyNoInteractions(sanctions);
	}

	@Test
	void semSessaoACampoPreenchidoContinua401() throws Exception {
		mvc.perform(patch("/me/profile").header("X-Client-Origin", ORIGIN)
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("bio", "x", "website", "https://bot.example"))))
			.andExpect(status().isUnauthorized());
		org.mockito.Mockito.verifyNoInteractions(sanctions);
	}

	private String bio(TestAuthHelper.AuthSession autor) {
		return banco.queryForObject("select bio from users where id = ?", String.class, autor.userId());
	}

	private String criarPost(TestAuthHelper.AuthSession autor, String texto) throws Exception {
		MvcResult criado = mvc.perform(post("/feed/posts").header("X-Session-Token", autor.token())
			.header("X-Client-Origin", ORIGIN).header("Idempotency-Key", "decoy-" + texto.hashCode())
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("topic", "TECNOLOGIA", "type", "INSIGHT", "content", texto,
				"tags", java.util.List.of(), "mediaIds", java.util.List.of()))))
			.andExpect(status().isCreated()).andReturn();
		return json.readTree(criado.getResponse().getContentAsString()).path("id").asText();
	}

	private TestAuthHelper.AuthSession autenticar(String nome) throws Exception {
		String email = nome + "@example.invalid";
		mvc.perform(post("/auth/signup").header("Idempotency-Key", "signup-" + nome)
			.header("X-Client-Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("name", nome, "role", "USER", "email", email,
				"password", "Test1234!", "acceptedTerms", true, "birthDate", "1990-05-10"))))
			.andExpect(status().isCreated());
		String confirmacao = "confirmacao-sintetica-decoy-" + nome;
		banco.update("update pending_signups set token_hash = ? where email = ?", Hashes.sha256Hex(confirmacao), email);
		MvcResult sessao = mvc.perform(post("/auth/email/verify").contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("token", confirmacao)))).andExpect(status().isOk()).andReturn();
		String id = json.readTree(sessao.getResponse().getContentAsString()).path("user").path("id").asText();
		return new TestAuthHelper.AuthSession(TestAuthHelper.sessionToken(sessao), TestAuthHelper.refreshToken(sessao),
			id);
	}
}
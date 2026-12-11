package com.socialcoisa.rede.blog.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import tools.jackson.databind.ObjectMapper;

import com.socialcoisa.rede.feed.application.ScheduledPostService;
import com.socialcoisa.rede.feed.application.port.out.ScheduledPostRepository;
import com.socialcoisa.rede.feed.domain.ScheduledPost;
import com.socialcoisa.rede.shared.web.TestAuthHelper;

/**
 * Blog agendado (#1195): o post fica na fila até a hora marcada — nada de ponteiro, aviso ou
 * e-mail — e entra no blog pelo mesmo caminho do "Publicar", com a data marcada e o aviso a quem
 * segue (que pode ser desligado na marcação).
 */
@SpringBootTest
@AutoConfigureMockMvc
class BlogSchedulingTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private ScheduledPostRepository scheduledPosts;

	@Autowired
	private ScheduledPostService service;

	@Autowired
	private org.springframework.jdbc.core.JdbcTemplate jdbc;

	private TestAuthHelper auth;

	@BeforeEach
	void setUp() {
		auth = new TestAuthHelper(mockMvc, objectMapper);
	}

	@Test
	void postAgendadoSoEntraNoBlogNaHoraMarcadaEAvisaQuemSegue() throws Exception {
		var autor = auth.authenticate("blog_sched_autor");
		var leitor = auth.authenticate("blog_sched_leitor");
		// O banco guarda microssegundos: o mesmo recorte para conferir o eco da API.
		Instant marcado = Instant.now().plusSeconds(3600).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
		String quando = marcado.toString();
			publicar(autor, "Primeiro", "Abre o blog"); // o blog precisa existir para alguém seguir
		seguir(leitor, autor);

		String id = agendar(autor, "Agendado", "# Amanhã", true, quando);
		mockMvc.perform(get("/blogs/me/posts/scheduled").header("X-Session-Token", autor.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].id").value(id))
			.andExpect(jsonPath("$[0].title").value("Agendado"))
			.andExpect(jsonPath("$[0].scheduledAt").value(quando));

		// O banco dos testes é compartilhado: só o post desta rodada entra na conferência.
		java.util.function.Supplier<Instant> publicadoAgora = () -> jdbc.queryForObject(
			"select cast(published_at as timestamp with time zone) from blog_posts where user_id = ? and title = ?",
			Instant.class, autor.userId(), "Agendado");
		jdbc.update("delete from blog_posts where user_id = ? and title = ?", autor.userId(), "Agendado");
		Instant antesDoVencimento = Instant.now();
		vencer(id);
		service.publishDue();
		Instant publicado = publicadoAgora.get();
		assertThat(publicado).isBetween(antesDoVencimento.minusSeconds(1), Instant.now().plusSeconds(1));

		mockMvc.perform(get("/blogs/me/posts/scheduled").header("X-Session-Token", autor.token()))
			.andExpect(jsonPath("$.length()").value(0));
		// O ponteiro no feed tem o mesmo id do post do blog.
		String idDoBlog = jdbc.queryForObject("select id from blog_posts where user_id = ? and title = ?",
			String.class, autor.userId(), "Agendado");
		mockMvc.perform(get("/feed/posts/" + idDoBlog))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.type").value("BLOG"));
		mockMvc.perform(get("/blogs/" + username(autor)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items[?(@.title == 'Agendado')].bodyFormat").value(
				org.hamcrest.Matchers.hasItem("MARKDOWN")))
			.andExpect(jsonPath("$.items[?(@.title == 'Agendado')].publishedAt").value(
				org.hamcrest.Matchers.hasItem(publicado.toString())));
		// O aviso a quem segue é o mesmo da publicação direta.
		mockMvc.perform(get("/notifications").header("X-Session-Token", leitor.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items[?(@.kind == 'NEW_BLOG_POST')].body").value(
				org.hamcrest.Matchers.hasItem("Agendado")));
	}

	@Test
	void desligarOAvisoNaMarcacaoPublicaSemNotificar() throws Exception {
		var autor = auth.authenticate("blog_sched_quieto");
		var leitor = auth.authenticate("blog_sched_quieto_leitor");
		publicar(autor, "Abre", "Blog existe");
		seguir(leitor, autor);
		String id = agendar(autor, "Sem aviso", "Texto", false, Instant.now().plusSeconds(1800).toString());

		vencer(id);
		service.publishDue();

		mockMvc.perform(get("/blogs/" + username(autor)))
			.andExpect(jsonPath("$.items[?(@.title == 'Sem aviso')]").isNotEmpty());
		mockMvc.perform(get("/notifications").header("X-Session-Token", leitor.token()))
			.andExpect(jsonPath("$.items[?(@.kind == 'NEW_BLOG_POST')]").isEmpty());
	}

	@Test
	void recusasDaPublicacaoDiretaAparecemNoAgendamento() throws Exception {
		var autor = auth.authenticate("blog_sched_recusa");
		mockMvc.perform(post("/blogs/me/posts/scheduled")
				.header("X-Session-Token", autor.token())
				.header("Idempotency-Key", "blog-sched-sem-titulo")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("title", " ", "body", "Texto", "format", "MARKDOWN",
					"scheduledAt", Instant.now().plusSeconds(600).toString()))))
			.andExpect(status().isBadRequest());

		mockMvc.perform(post("/blogs/me/posts/scheduled")
				.header("X-Session-Token", autor.token())
				.header("Idempotency-Key", "blog-sched-passado")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("title", "Ok", "body", "Texto", "format",
					"MARKDOWN", "scheduledAt", Instant.now().minusSeconds(600).toString()))))
			.andExpect(status().isBadRequest());

		mockMvc.perform(get("/blogs/me/posts/scheduled").header("X-Session-Token", autor.token()))
			.andExpect(jsonPath("$.length()").value(0));
	}

	@Test
	void oAutorCancelaOAgendamentoPeloMesmoCaminhoDoFeed() throws Exception {
		var autor = auth.authenticate("blog_sched_cancela");
		String id = agendar(autor, "Vai cair", "Texto", true, Instant.now().plusSeconds(1800).toString());

		mockMvc.perform(delete("/feed/scheduled/" + id).header("X-Session-Token", autor.token()))
			.andExpect(status().isOk());
		mockMvc.perform(get("/blogs/me/posts/scheduled").header("X-Session-Token", autor.token()))
			.andExpect(jsonPath("$.length()").value(0));
	}

	private String agendar(TestAuthHelper.AuthSession autor, String titulo, String corpo, boolean avisar,
			String quando) throws Exception {
		MvcResult result = mockMvc.perform(post("/blogs/me/posts/scheduled")
				.header("X-Session-Token", autor.token())
				.header("Idempotency-Key", "blog-sched-" + titulo + "-" + autor.userId())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("title", titulo, "body", corpo, "format", "MARKDOWN",
					"notifySubscribers", avisar, "scheduledAt", quando))))
			.andExpect(status().isCreated())
			.andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
	}

	/** Post direto do blog; a data recua para não empatar com o agendado no mesmo segundo. */
	private void publicar(TestAuthHelper.AuthSession autor, String titulo, String corpo) throws Exception {
		mockMvc.perform(post("/blogs/me/posts")
				.header("X-Session-Token", autor.token())
				.header("Idempotency-Key", "blog-direto-" + titulo + "-" + autor.userId())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("title", titulo, "body", corpo, "format",
					"MARKDOWN", "notifySubscribers", false))))
			.andExpect(status().isCreated());
		jdbc.update("update blog_posts set published_at = ?, created_at = ? where user_id = ? and title = ?",
			java.sql.Timestamp.from(Instant.now().minus(90, java.time.temporal.ChronoUnit.DAYS)),
			java.sql.Timestamp.from(Instant.now().minus(90, java.time.temporal.ChronoUnit.DAYS)),
			autor.userId(), titulo);
	}

	/** Simula o relógio passando: a API exige futuro, então o vencimento é forçado no banco. */
	private void vencer(String id) {
		ScheduledPost agendado = scheduledPosts.findById(id).orElseThrow();
		assertThat(agendado.type().name()).isEqualTo("BLOG");
		scheduledPosts.save(new ScheduledPost(agendado.id(), agendado.userId(), agendado.type(), agendado.content(),
			agendado.pageHtml(), agendado.articleBody(), agendado.tags(), agendado.mediaIds(),
			agendado.mentionedUserIds(), agendado.communityId(), agendado.topic(), agendado.pollOptions(),
			Instant.now().minusSeconds(5), agendado.createdAt(), null, 0));
	}

	private void seguir(TestAuthHelper.AuthSession leitor, TestAuthHelper.AuthSession autor) throws Exception {
		mockMvc.perform(post("/blogs/" + username(autor) + "/subscription").header("X-Session-Token", leitor.token()))
			.andExpect(status().isOk());
	}

	/** O slug do blog segue o username do perfil (criado junto com o primeiro agendamento). */
	private String username(TestAuthHelper.AuthSession session) {
		return jdbc.queryForObject("select username from users where id = ?", String.class, session.userId());
	}
}

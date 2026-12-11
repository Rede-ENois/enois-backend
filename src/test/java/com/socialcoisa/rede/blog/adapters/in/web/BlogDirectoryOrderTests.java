package com.socialcoisa.rede.blog.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * A vitrine de blogs ordena pela ultima publicacao (#1283): quem publicou ha menos tempo vem
 * primeiro, blog sem post fica no fim e a pagina e estavel entre leituras. A prova e pela API, com
 * uma tag unica na descricao para nao depender dos outros blogs do banco compartilhado.
 */
@SpringBootTest
@AutoConfigureMockMvc
class BlogDirectoryOrderTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper mapper;

	@Autowired
	private JdbcTemplate jdbc;

	@Test
	void theDirectoryListsBlogsByTheirLastPublicationAndBlogsWithoutPostsLast() throws Exception {
		var auth = new TestAuthHelper(mockMvc, mapper);
		String tag = "ordem" + UUID.randomUUID().toString().substring(0, 8);
		var oldWriter = auth.authenticate(tag + "velho");
		var newWriter = auth.authenticate(tag + "novo");
		var idle = auth.authenticate(tag + "ocioso");
		Instant now = Instant.now();

		String oldSlug = saveBlog(oldWriter, tag);
		String newSlug = saveBlog(newWriter, tag);
		String idleSlug = saveBlog(idle, tag);
		publish(oldWriter, tag + "-velho", now.minusSeconds(3_600));
		publish(newWriter, tag + "-novo", now.minusSeconds(1_800));

		assertThat(listed(tag)).containsExactly(newSlug, oldSlug, idleSlug);

		// O novo publica de novo: continua na frente; blog sem post fica no fim e a pagina nao muda.
		publish(newWriter, tag + "-novo-2", now.minusSeconds(30));

		assertThat(listed(tag)).containsExactly(newSlug, oldSlug, idleSlug);
		assertThat(listed(tag)).containsExactly(newSlug, oldSlug, idleSlug);

		// O velho publica agora: passa na frente de quem publicou ha meia hora.
		publish(oldWriter, tag + "-velho-2", now.minusSeconds(1));

		assertThat(listed(tag)).containsExactly(oldSlug, newSlug, idleSlug);

		// O blog sem post publica o primeiro: sai do fim para o topo.
		publish(idle, tag + "-ocioso", now);

		assertThat(listed(tag)).containsExactly(idleSlug, oldSlug, newSlug);
	}

	private List<String> listed(String search) throws Exception {
		String body = mockMvc.perform(get("/blogs").param("query", search))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		return mapper.readTree(body).valueStream().map(item -> item.get("slug").asText()).toList();
	}

	private String saveBlog(TestAuthHelper.AuthSession author, String tag) throws Exception {
		String saved = mockMvc.perform(put("/blogs/me")
				.header("X-Session-Token", author.token())
				.header("Idempotency-Key", "ordem-blog-" + author.userId())
				.contentType(MediaType.APPLICATION_JSON)
				.content(mapper.writeValueAsString(Map.of("title", "Blog " + tag, "description", tag))))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		return mapper.readTree(saved).get("slug").asText();
	}

	/** O publish usa o relogio do servidor; o teste fixa a hora para a ordem ser previsivel. */
	private void publish(TestAuthHelper.AuthSession author, String title, Instant publishedAt) throws Exception {
		JsonNode post = mapper.readTree(mockMvc.perform(post("/blogs/me/posts")
				.header("X-Session-Token", author.token())
				.header("Idempotency-Key", "ordem-post-" + title)
				.contentType(MediaType.APPLICATION_JSON)
				.content(mapper.writeValueAsString(
					Map.of("title", title, "body", "Texto do post " + title, "format", "MARKDOWN"))))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString());
		jdbc.update("update blog_posts set published_at = ? where id = ?",
			java.sql.Timestamp.from(publishedAt), post.get("id").asText());
	}
}
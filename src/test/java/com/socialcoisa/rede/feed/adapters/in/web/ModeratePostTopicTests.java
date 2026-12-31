package com.socialcoisa.rede.feed.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.shared.web.TestAuthHelper;
import com.socialcoisa.rede.shared.web.TestDatabase;

import tools.jackson.databind.ObjectMapper;

/**
 * Correção do assunto de uma publicação pela moderação: o post continua do autor, só o assunto
 * muda, com auditoria; quem não modera não passa.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ModeratePostTopicTests {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JdbcTemplate jdbc;

	private TestAuthHelper auth;

	@BeforeEach
	void setUp() {
		auth = new TestAuthHelper(mockMvc, objectMapper);
	}

	@Test
	void moderatorChangesTopicAndAuditRecordsIt() throws Exception {
		var author = auth.authenticate("user_topic_author1");
		var moderator = auth.authenticate("user_topic_mod1");
		TestDatabase.setAdmin(moderator.userId());
		String postId = publish(author, "TECNOLOGIA");

		mockMvc.perform(patch("/moderation/posts/" + postId + "/topic")
				.header("X-Session-Token", moderator.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("topic", "games"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.postId").value(postId))
			.andExpect(jsonPath("$.topic").value("GAMES"));

		mockMvc.perform(get("/feed/posts/" + postId).header("X-Session-Token", author.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.topic").value("GAMES"))
			.andExpect(jsonPath("$.content").value("Post publicado na categoria errada."));

		assertThat(jdbc.queryForObject(
			"select count(*) from audit_logs where action = 'POST_TOPIC_MODERATED' and target_id = ? "
				+ "and actor_id = ? and metadata like '%GAMES%'",
			Integer.class, postId, moderator.userId())).isEqualTo(1);
	}

	@Test
	void nonModeratorIsRejected() throws Exception {
		var author = auth.authenticate("user_topic_author2");
		var member = auth.authenticate("user_topic_member2");
		String postId = publish(author, "TECNOLOGIA");

		mockMvc.perform(patch("/moderation/posts/" + postId + "/topic")
				.header("X-Session-Token", member.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("topic", "GAMES"))))
			.andExpect(status().isForbidden());
	}

	@Test
	void invalidTopicIsRejectedAndPostIsUntouched() throws Exception {
		var author = auth.authenticate("user_topic_author3");
		var moderator = auth.authenticate("user_topic_mod3");
		TestDatabase.setAdmin(moderator.userId());
		String postId = publish(author, "TECNOLOGIA");

		mockMvc.perform(patch("/moderation/posts/" + postId + "/topic")
				.header("X-Session-Token", moderator.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("topic", "NAO_EXISTE"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_TOPIC"));

		mockMvc.perform(get("/feed/posts/" + postId).header("X-Session-Token", author.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.topic").value("TECNOLOGIA"));
	}

	private String publish(TestAuthHelper.AuthSession session, String topic) throws Exception {
		MvcResult result = mockMvc.perform(post("/feed/posts")
				.header("X-Session-Token", session.token())
				.header("Idempotency-Key", "pub-topic-" + session.userId())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("topic", topic, "type", "INSIGHT",
					"content", "Post publicado na categoria errada.", "tags", List.of(), "mediaIds", List.of()))))
			.andExpect(status().isCreated())
			.andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
	}
}

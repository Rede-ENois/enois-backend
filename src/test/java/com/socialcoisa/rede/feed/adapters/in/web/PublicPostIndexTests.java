package com.socialcoisa.rede.feed.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;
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

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * A listagem pública de posts (sitemap do site): quem não tem sessão precisa de URLs de posts
 * públicos para o Google descobrir o conteúdo fora da plataforma — é o que faz o Énóis aparecer
 * na busca por um termo, como o Reddit.
 *
 * O contrato que a busca depende e este teste trava: tudo que a listagem devolve tem de abrir
 * sem sessão ({@code GET /feed/posts/{id}} → 200), e nada que não abre pode aparecer — post de
 * CONNECTIONS, de canal privado, apagado, em quarentena, efêmero vencido, BUSINESS, de autor
 * banido e a página de blog. As fixtures usam instantes no futuro (2099) e ids próprios: o banco
 * de teste é compartilhado, e a listagem é global — sem isso um post de outro teste entraria no
 * meio da ordenação.
 */
@SpringBootTest
@AutoConfigureMockMvc
class PublicPostIndexTests {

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
	void anonymousListingReturnsOnlyPostsThatOpenWithoutSession() throws Exception {
		var author = auth.authenticate("pubindex_author_" + System.nanoTime());
		String suffix = Long.toString(System.nanoTime());
		// Instantes distintos e no futuro: o post público entra no topo da lista global.
		Instant created = Instant.parse("2099-01-01T00:00:00Z").plusSeconds(Long.parseLong(suffix.substring(suffix.length() - 6)));
		String visible = post("pubindex_visible_" + suffix, author.userId(), "INSIGHT", "PUBLIC", "ACTIVE",
			created.plusSeconds(5), null, null, null);
		String honestDeleted = post("pubindex_deleted_" + suffix, author.userId(), "INSIGHT", "PUBLIC",
			"DELETED", created.plusSeconds(4), null, null, null);
		String connections = post("pubindex_connections_" + suffix, author.userId(), "INSIGHT", "CONNECTIONS",
			"ACTIVE", created.plusSeconds(3), null, null, null);
		String channel = post("pubindex_channel_" + suffix, author.userId(), "INSIGHT", "PUBLIC", "ACTIVE",
			created.plusSeconds(2), null, "chan_" + suffix, null);
		String quarantined = post("pubindex_quarantined_" + suffix, author.userId(), "INSIGHT", "PUBLIC",
			"QUARANTINED", created.plusSeconds(1), null, null, null);
		String expiredMoment = post("pubindex_moment_" + suffix, author.userId(), "MOMENT", "PUBLIC", "ACTIVE",
			created, null, null, created.minusSeconds(60));
		String business = post("pubindex_business_" + suffix, author.userId(), "BUSINESS", "PUBLIC", "ACTIVE",
			created.plusSeconds(6), null, null, null);
		String blog = post("pubindex_blog_" + suffix, author.userId(), "BLOG", "PUBLIC", "ACTIVE",
			created.plusSeconds(7), null, null, null);
		var bannedAuthorSession = auth.authenticate("pubindex_banned_" + System.nanoTime());
		String bannedPost = post("pubindex_bannedpost_" + suffix, bannedAuthorSession.userId(), "INSIGHT", "PUBLIC",
			"ACTIVE", created.plusSeconds(8), null, null, null);
		jdbc.update("""
			insert into user_sanctions (id, user_id, type, reason, status, created_at)
			values (?, ?, 'BAN', 'Conta de teste banida.', 'ACTIVE', now())
			""", "san_pubindex_" + suffix, bannedAuthorSession.userId());

		// Primeira página sem sessão: o post público VISÍVEL está entre os primeiros e abre.
		JsonNode first = page(null, 50);
		List<String> ids = ids(first);
		assertThat(ids).contains(visible);
		assertThat(ids).doesNotContain(honestDeleted, connections, channel, quarantined, expiredMoment, business,
			blog, bannedPost);
		// A promessa da listagem: o que ela entrega, o visitante consegue abrir.
		mockMvc.perform(get("/feed/posts/" + visible)).andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(visible));
	}

	@Test
	void paginatesWithoutSkippingOrRepeatingAndStopsAtTheEnd() throws Exception {
		var author = auth.authenticate("pubindex_pages_" + System.nanoTime());
		String suffix = Long.toString(System.nanoTime());
		Instant base = Instant.parse("2099-02-01T00:00:00Z").plusSeconds(Long.parseLong(suffix.substring(suffix.length() - 6)));
		List<String> created = List.of(post("pubindex_p1_" + suffix, author.userId(), "INSIGHT", "PUBLIC", "ACTIVE",
				base.plusSeconds(3), null, null, null),
			post("pubindex_p2_" + suffix, author.userId(), "QUESTION", "PUBLIC", "ACTIVE", base.plusSeconds(2), null,
				null, null),
			post("pubindex_p3_" + suffix, author.userId(), "PROJECT", "PUBLIC", "ACTIVE", base.plusSeconds(1), null,
				null, null),
			post("pubindex_p4_" + suffix, author.userId(), "NEWS", "PUBLIC", "ACTIVE", base, null, null, null));

		// Página de 1 nasce na lista global; como há muitos posts entre os nossos, pede página a
		// página até passarem todos os ids que criamos e verifica que cada um aparece UMA vez.
		java.util.Map<String, Integer> seen = new java.util.HashMap<>();
		String cursor = null;
		for (int i = 0; i < 200; i++) {
			JsonNode page = page(cursor, 2);
			for (String id : ids(page)) {
				seen.merge(id, 1, Integer::sum);
				assertThat(seen.get(id)).as("id repetido: " + id).isEqualTo(1);
			}
			cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asText();
			if (cursor == null || created.stream().allMatch(seen::containsKey)) {
				break;
			}
		}
		assertThat(seen.keySet()).containsAll(created);
		assertThat(seen.values()).allMatch(count -> count == 1);
	}

	@Test
	void limitIsCappedAndMalformedCursorIsRejectedLikeTheOtherFeeds() throws Exception {
		JsonNode capped = page(null, 100000);
		assertThat(ids(capped).size()).isLessThanOrEqualTo(500);
		mockMvc.perform(get("/feed/public").param("cursor", "não-é-cursor")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
	}

	@Test
	void updatedAtReflectsAnEdit() throws Exception {
		var author = auth.authenticate("pubindex_edit_" + System.nanoTime());
		String suffix = Long.toString(System.nanoTime());
		Instant created = Instant.parse("2099-03-01T00:00:00Z").plusSeconds(Long.parseLong(suffix.substring(suffix.length() - 6)));
		String id = post("pubindex_edited_" + suffix, author.userId(), "INSIGHT", "PUBLIC", "ACTIVE", created, null,
			null, null);
		Instant edited = created.plusSeconds(3600);
		jdbc.update("update posts set edited_at = ? where id = ?", Timestamp.from(edited), id);

		JsonNode item = itemById(page(null, 50), id);
		assertThat(item).isNotNull();
		assertThat(Instant.parse(item.get("updatedAt").asText())).isEqualTo(edited);
	}

	private JsonNode page(String cursor, int limit) throws Exception {
		var request = get("/feed/public").param("limit", String.valueOf(limit));
		if (cursor != null) {
			request = request.param("cursor", cursor);
		}
		MvcResult result = mockMvc.perform(request).andExpect(status().isOk()).andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString());
	}

	private List<String> ids(JsonNode page) {
		return java.util.stream.StreamSupport.stream(page.get("items").spliterator(), false)
			.map(node -> node.get("id").asText())
			.toList();
	}

	private JsonNode itemById(JsonNode page, String id) {
		for (JsonNode item : page.get("items")) {
			if (id.equals(item.get("id").asText())) {
				return item;
			}
		}
		return null;
	}

	private String post(String id, String authorId, String type, String visibility, String status, Instant createdAt,
			String communityId, String channelId, Instant expiresAt) {
		jdbc.update("""
			insert into posts (id, author_id, type, content, created_at, visibility, reactions, comments, saves,
			  shares, status, community_id, channel_id, expires_at)
			values (?, ?, ?, ?, ?, ?, 0, 0, 0, 0, ?, ?, ?, ?)
			""", id, authorId, type, "Post de teste da listagem pública " + id, Timestamp.from(createdAt), visibility,
			status, communityId, channelId, expiresAt == null ? null : Timestamp.from(expiresAt));
		return id;
	}
}

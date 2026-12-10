package com.socialcoisa.rede.notifications.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import com.socialcoisa.rede.shared.web.TestAuthHelper;

/**
 * Issue #1230: o painel escondia mensagens e pedidos de conexão DEPOIS de paginar, então
 * "Novas" pediu 12 páginas para mostrar 11 avisos. Os filtros {@code read} e {@code excludeKind}
 * entram na consulta, antes do {@code limit}: a página volta cheia do que o painel lista, e o
 * cursor continua na última linha lida do banco.
 *
 * <p>A base H2 é compartilhada com as outras classes, então cada cenário só afirma sobre as
 * próprias linhas: os ids levam um sufixo aleatório e a leitura filtra por ele.</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class NotificationListFilterTests {

	private static final String PANEL_HIDDEN = "CONNECTION_REQUEST,NEW_MESSAGE,NEW_WORK_MESSAGE";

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

	/** O cenário da issue: os tipos escondidos são os mais novos, e o aviso visível estava na 2ª página. */
	@Test
	void theVisibleUnreadComesOnTheFirstPageEvenBehindHiddenKinds() throws Exception {
		var session = auth.authenticate("notif_filter_behind");
		Instant base = Instant.now().truncatedTo(ChronoUnit.SECONDS);
		for (int i = 0; i < 12; i++) {
			insert(session.userId(), "nfh_hidden_" + i, i % 2 == 0 ? "CONNECTION_REQUEST" : "NEW_MESSAGE", false,
				base.minusSeconds(100L + i));
		}
		insert(session.userId(), "nfh_visible", "NEW_REACTION", false, base.minusSeconds(500));

		JsonNode first = page(request(session.token(), 10).param("read", "false").param("excludeKind", PANEL_HIDDEN));
		assertThat(mine(first, "nfh_")).containsExactly("nfh_visible");
		assertThat(first.get("nextCursor").isNull()).as("a primeira página traz o aviso e é a última").isTrue();

		// Sem o filtro, o mesmo aviso fica atrás dos 12 escondidos: é o defeito da issue.
		JsonNode without = page(request(session.token(), 10).param("read", "false"));
		assertThat(mine(without, "nfh_")).doesNotContain("nfh_visible").hasSize(10);
		assertThat(without.get("nextCursor").isNull()).isFalse();
	}

	/** Os tipos com canal próprio não entram no sino; a chamada (mesmo módulo) entra — issue #1230. */
	@Test
	void theBellCountsCallsButNotMessagesNorRequests() throws Exception {
		var session = auth.authenticate("notif_filter_bell");
		insert(session.userId(), "nfb_call", "CALL_MISSED", false, Instant.now().truncatedTo(ChronoUnit.SECONDS));
		insert(session.userId(), "nfb_message", "NEW_MESSAGE", false,
			Instant.now().truncatedTo(ChronoUnit.SECONDS));
		insert(session.userId(), "nfb_request", "CONNECTION_REQUEST", false,
			Instant.now().truncatedTo(ChronoUnit.SECONDS));

		mockMvc.perform(get("/notifications/unread-summary").header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(1))
			.andExpect(jsonPath("$.byModule.MESSAGES").value(1));
	}

	@Test
	void readTrueBringsOnlyReadOnesAndNothingBringsBoth() throws Exception {
		var session = auth.authenticate("notif_filter_read");
		Instant base = Instant.now().truncatedTo(ChronoUnit.SECONDS);
		insert(session.userId(), "nfr_unread", "NEW_COMMENT", false, base.minusSeconds(10));
		insert(session.userId(), "nfr_read", "NEW_COMMENT", true, base.minusSeconds(20));

		assertThat(mine(page(request(session.token(), 20).param("read", "true")), "nfr_")).containsExactly("nfr_read");
		assertThat(mine(page(request(session.token(), 20).param("read", "false")), "nfr_"))
			.containsExactly("nfr_unread");
		assertThat(mine(page(request(session.token(), 20)), "nfr_")).containsExactly("nfr_unread", "nfr_read");
	}

	/**
	 * O cursor anda página a página com o filtro: nenhuma linha do cenário se repete nem se perde,
	 * e cada página volta cheia do que o painel lista.
	 */
	@Test
	void theCursorWalksTheFilteredPagesWithoutRepeatingOrSkipping() throws Exception {
		var session = auth.authenticate("notif_filter_cursor");
		Instant base = Instant.now().truncatedTo(ChronoUnit.SECONDS);
		List<String> expected = new ArrayList<>();
		int second = 0;
		for (int i = 0; i < 9; i++) {
			// Intercala um escondido entre visíveis, como no banco de produção.
			insert(session.userId(), "nfc_hidden_" + i, "NEW_WORK_MESSAGE", false, base.minusSeconds(second++));
			String id = "nfc_visible_" + i;
			insert(session.userId(), id, "NEW_REACTION", false, base.minusSeconds(second++));
			expected.add(id);
		}

		List<String> seen = new ArrayList<>();
		String cursor = null;
		for (int pages = 0; pages < 10; pages++) {
			var request = request(session.token(), 3).param("read", "false").param("excludeKind", PANEL_HIDDEN);
			if (cursor != null) {
				request.param("cursor", cursor);
			}
			JsonNode page = page(request);
			seen.addAll(mine(page, "nfc_"));
			cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asString();
			if (cursor == null) {
				break;
			}
		}

		assertThat(seen).doesNotHaveDuplicates().containsExactlyElementsOf(expected);
	}

	/** `A,,B`, espaços e um valor desconhecido: os vazios saem, o desconhecido não tira nada de real. */
	@Test
	void blankAndUnknownKindsAreHarmless() throws Exception {
		var session = auth.authenticate("notif_filter_parse");
		Instant base = Instant.now().truncatedTo(ChronoUnit.SECONDS);
		insert(session.userId(), "nfp_kept", "NEW_COMMENT", false, base.minusSeconds(10));
		insert(session.userId(), "nfp_dropped", "NEW_MESSAGE", false, base.minusSeconds(20));

		assertThat(mine(page(request(session.token(), 20).param("excludeKind", " NEW_MESSAGE ,, NAO_EXISTE ")),
			"nfp_kept_", "nfp_dropped_")).containsExactly("nfp_kept");

		JsonNode blank = page(request(session.token(), 20).param("excludeKind", " ").param("read", ""));
		assertThat(mine(blank, "nfp_")).containsExactly("nfp_kept", "nfp_dropped");
	}

	/** Valor que não vira booleano é 400, como os demais booleanos da API. */
	@Test
	void readMustBeABoolean() throws Exception {
		var session = auth.authenticate("notif_filter_read_param");
		mockMvc.perform(request(session.token(), 20).param("read", "talvez"))
			.andExpect(status().isBadRequest());
	}

	private MockHttpServletRequestBuilder request(String token, int limit) {
		return get("/notifications").param("limit", String.valueOf(limit)).header("X-Session-Token", token);
	}

	private JsonNode page(MockHttpServletRequestBuilder request) throws Exception {
		String body = mockMvc.perform(request).andExpect(status().isOk()).andReturn().getResponse()
			.getContentAsString();
		return objectMapper.readTree(body);
	}

	/** Ids do cenário, sem o sufixo aleatório, na ordem da página. */
	private static List<String> mine(JsonNode page, String... prefixes) {
		List<String> ids = new ArrayList<>();
		page.get("items").forEach(item -> {
			String id = item.get("id").asString();
			for (String prefix : prefixes) {
				if (id.startsWith(prefix)) {
					ids.add(id.substring(0, id.lastIndexOf('_')));
				}
			}
		});
		return ids;
	}

	/** {@code id} é só a etiqueta do cenário; o id gravado é ele mais um sufixo aleatório. */
	private void insert(String userId, String id, String kind, boolean read, Instant createdAt) {
		jdbc.update("""
				insert into notifications (id, user_id, kind, actor_id, title, body, is_read, created_at)
				values (?, ?, ?, 'sistema', 'Aviso', 'corpo', ?, ?)
				""", id + "_" + UUID.randomUUID().toString().substring(0, 8), userId, kind, read,
			Timestamp.from(createdAt));
	}
}
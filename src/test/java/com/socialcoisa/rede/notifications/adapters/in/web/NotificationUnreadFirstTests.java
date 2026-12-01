package com.socialcoisa.rede.notifications.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import com.socialcoisa.rede.shared.web.TestAuthHelper;

/**
 * Issue #1147 (front): dez avisos LIDOS mais recentes escondiam o aviso nao lido mais antigo atras
 * da primeira pagina, e o sino ficava parado em 1 para sempre.
 *
 * <p>Com {@code unreadFirst=true} a lista entrega primeiro os nao lidos, na ordem de chegada, e
 * depois os lidos; o cursor desse modo guarda a secao, o instante e o id do ultimo aviso lido do
 * banco, entao a pagina seguinte nao repete nem pula linha na troca de grupo, nem quando um aviso e
 * lido ou chega entre uma pagina e outra. Sem o parametro, a ordem e a de sempre.</p>
 *
 * <p>A base H2 e compartilhada com as outras classes, entao cada cenario so afirma sobre as proprias
 * linhas: os ids levam um sufixo aleatorio e a leitura filtra por ele.</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class NotificationUnreadFirstTests {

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

	/** O cenario da issue: 10 lidos recentes na frente e o nao lido antigo na pagina 2. */
	@Test
	void theOldestUnreadComesFirstEvenBehindTenReadOnes() throws Exception {
		var session = auth.authenticate("notif_unread_first");
		Instant base = Instant.now().truncatedTo(ChronoUnit.SECONDS);
		insert(session.userId(), "uf_unread_old", "NEW_REACTION", false, base.minusSeconds(3600));
		for (int i = 0; i < 10; i++) {
			insert(session.userId(), "uf_read_" + i, "NEW_COMMENT", true, base.minusSeconds(600 - i));
		}

		JsonNode first = page(session.token(), 10, "SOCIAL", null, true);
		assertThat(mine(first, "uf_")).containsExactly("uf_unread_old", "uf_read_9", "uf_read_8", "uf_read_7",
			"uf_read_6", "uf_read_5", "uf_read_4", "uf_read_3", "uf_read_2", "uf_read_1");
		assertThat(first.get("nextCursor").asString()).isNotBlank();

		JsonNode second = page(session.token(), 10, "SOCIAL", first.get("nextCursor").asString(), true);
		assertThat(mine(second, "uf_")).containsExactly("uf_read_0");

		// Sem o parametro nada muda: o lido mais recente continua na frente e o nao lido fica fora
		// da primeira pagina — o bug da issue, preservado como default.
		JsonNode legacy = page(session.token(), 10, "SOCIAL", null, null);
		assertThat(mine(legacy, "uf_")).doesNotContain("uf_unread_old").hasSize(10);
	}

	@Test
	void severalUnreadKeepTheArrivalOrderAheadOfTheReadOnes() throws Exception {
		var session = auth.authenticate("notif_unread_several");
		Instant base = Instant.now().truncatedTo(ChronoUnit.SECONDS);
		insert(session.userId(), "ufs_read_a", "NEW_COMMENT", true, base.minusSeconds(10));
		insert(session.userId(), "ufs_read_b", "NEW_COMMENT", true, base.minusSeconds(20));
		insert(session.userId(), "ufs_read_c", "NEW_COMMENT", true, base.minusSeconds(30));
		insert(session.userId(), "ufs_unread_newest", "NEW_REACTION", false, base.minusSeconds(40));
		insert(session.userId(), "ufs_unread_middle", "MENTION", false, base.minusSeconds(50));
		insert(session.userId(), "ufs_unread_oldest", "NEW_REACTION", false, base.minusSeconds(60));

		assertThat(mine(page(session.token(), 20, null, null, true), "ufs_")).containsExactly(
			"ufs_unread_newest", "ufs_unread_middle", "ufs_unread_oldest", "ufs_read_a", "ufs_read_b", "ufs_read_c");
	}

	/** Tudo lido: a ordem continua a de chegada, como antes da mudanca, e o resumo concorda. */
	@Test
	void everythingReadKeepsThePlainOrderAndTheSummaryAgrees() throws Exception {
		var session = auth.authenticate("notif_unread_none");
		Instant base = Instant.now().truncatedTo(ChronoUnit.SECONDS);
		for (int i = 0; i < 4; i++) {
			insert(session.userId(), "ufn_read_" + i, "NEW_COMMENT", true, base.minusSeconds(100 - i));
		}

		assertThat(mine(page(session.token(), 20, null, null, true), "ufn_")).containsExactly("ufn_read_3",
			"ufn_read_2", "ufn_read_1", "ufn_read_0");
		mockMvc.perform(get("/notifications/unread-summary").header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(0));
	}

	/**
	 * O cursor do modo novo guarda o ultimo aviso lido do banco: pagina a pagina, como o front faz,
	 * nenhuma linha do cenario se repete, a troca de grupo nao pula os lidos e o ultimo lido e entregue.
	 */
	@Test
	void theCursorWalksThroughBothGroupsWithoutRepeatingOrSkipping() throws Exception {
		var session = auth.authenticate("notif_unread_cursor");
		Instant base = Instant.now().truncatedTo(ChronoUnit.SECONDS);
		List<String> expected = new ArrayList<>();
		for (int i = 4; i > 0; i--) {
			String id = "ufc_unread_" + (i - 1);
			insert(session.userId(), id, "NEW_REACTION", false, base.minusSeconds(1000 - (i - 1)));
			expected.add(id);
		}
		for (int i = 6; i > 0; i--) {
			String id = "ufc_read_" + (i - 1);
			insert(session.userId(), id, "NEW_COMMENT", true, base.minusSeconds(500 - (i - 1)));
			expected.add(id);
		}

		List<String> seen = new ArrayList<>();
		String cursor = null;
		for (int pages = 0; pages < 6; pages++) {
			JsonNode page = page(session.token(), 4, "SOCIAL", cursor, true);
			seen.addAll(mine(page, "ufc_"));
			cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asString();
			if (cursor == null) {
				break;
			}
		}

		assertThat(seen).doesNotHaveDuplicates().containsExactlyElementsOf(expected);
	}

	/** Contextos diferentes nao emprestam o nao lido um do outro. */
	@Test
	void eachContextBringsItsOwnUnreadFirst() throws Exception {
		var session = auth.authenticate("notif_unread_context");
		Instant base = Instant.now().truncatedTo(ChronoUnit.SECONDS);
		insert(session.userId(), "ufx_social_read", "NEW_REACTION", true, base.minusSeconds(10));
		insert(session.userId(), "ufx_social_unread", "NEW_COMMENT", false, base.minusSeconds(20));
		insert(session.userId(), "ufx_work_read", "JOB_INTERVIEW", true, base.minusSeconds(30));
		insert(session.userId(), "ufx_work_unread", "JOB_APPLICATION_STATUS", false, base.minusSeconds(40));

		assertThat(mine(page(session.token(), 20, "SOCIAL", null, true), "ufx_social_"))
			.containsExactly("ufx_social_unread", "ufx_social_read");
		assertThat(mine(page(session.token(), 20, "PROFESSIONAL", null, true), "ufx_work_"))
			.containsExactly("ufx_work_unread", "ufx_work_read");
	}

	/**
	 * O ator bloqueado sai da pagina; o cursor sai da ultima linha lida do banco, antes do filtro,
	 * entao a linha seguinte nao e repetida nem pulada.
	 */
	@Test
	void blockedActorStaysOutOfBothModes() throws Exception {
		var session = auth.authenticate("notif_unread_blocker");
		var blocked = auth.authenticate("notif_unread_blocked");
		Instant base = Instant.now().truncatedTo(ChronoUnit.SECONDS);
		mockMvc.perform(post("/network/blocks/" + blocked.userId())
				.header("X-Session-Token", session.token())
				.header("Idempotency-Key", "uf-block-" + System.nanoTime()))
			.andExpect(status().isCreated());
		// Os tres avisos do bloqueado sao os mais recentes: com pagina de 1, as tres primeiras linhas
		// sao descartadas pelo filtro, entao duas paginas saem vazias — e cada uma traz o cursor do
		// aviso descartado, para a pagina seguinte continuar dali.
		for (int i = 0; i < 3; i++) {
			insertFrom(session.userId(), "ufb_blocked_" + i, "NEW_REACTION", blocked.userId(), false,
				base.plusSeconds(10 - i));
		}
		List<String> expected = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			String id = "ufb_unread_" + i;
			insert(session.userId(), id, "NEW_COMMENT", false, base.minusSeconds(60 + i));
			expected.add(id);
		}
		for (int i = 0; i < 3; i++) {
			String id = "ufb_read_" + i;
			insert(session.userId(), id, "NEW_COMMENT", true, base.minusSeconds(200 + i));
			expected.add(id);
		}

		List<String> seen = new ArrayList<>();
		String cursor = null;
		int empty = 0;
		for (int pages = 0; pages < 10; pages++) {
			JsonNode page = page(session.token(), 1, "SOCIAL", cursor, true);
			assertThat(page.get("items").toString()).doesNotContain("ufb_blocked_");
			if (page.get("items").isEmpty()) {
				empty++;
				assertThat(page.get("nextCursor").isNull())
					.as("pagina vazia do filtro traz o cursor do aviso descartado")
					.isFalse();
			}
			seen.addAll(mine(page, "ufb_"));
			cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asString();
			if (cursor == null) {
				break;
			}
		}

		assertThat(empty).isGreaterThan(0);
		assertThat(seen).doesNotHaveDuplicates().containsExactlyElementsOf(expected);
	}

	@Test
	void rejectsAnyValueOtherThanTrueOrFalse() throws Exception {
		var session = auth.authenticate("notif_unread_param");
		mockMvc.perform(get("/notifications").param("unreadFirst", "talvez")
				.header("X-Session-Token", session.token()))
			.andExpect(status().isBadRequest());
	}

	/**
	 * O cursor de posição antigo ({@code o:4}), que um cliente ainda pode ter guardado, e um cursor por
	 * seção com uma seção que a lista não tem (2) viram 400, nunca a primeira página nem a dos lidos. O
	 * codec aceita qualquer número de seção; quem recusa a 2 é o modo dos não lidos.
	 */
	@Test
	void rejectsAnOldOrUnknownCursor() throws Exception {
		var session = auth.authenticate("notif_unread_cursor_param");
		String unknownSection = "s:" + Base64.getUrlEncoder().withoutPadding()
			.encodeToString("2|2030-01-01T12:00:00Z|ufk8_x".getBytes(StandardCharsets.UTF_8));
		for (String cursor : new String[] { "o:4", unknownSection }) {
			mockMvc.perform(get("/notifications").param("unreadFirst", "true").param("cursor", cursor)
					.header("X-Session-Token", session.token()))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
		}
	}

	/**
	 * Ler um não lido já entregue tira ele do grupo dos não lidos; a página seguinte continua de onde
	 * parou e não pula o próximo não lido. A é o primeiro aviso entregue; D é o último, a própria
	 * linha que o cursor da página 2 aponta.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "ufk1_A", "ufk1_D" })
	void readingAnUnreadFromAnEarlierPageDoesNotSkipTheNextOne(String readLabel) throws Exception {
		var session = auth.authenticate("notif_unread_key_" + readLabel.substring(5).toLowerCase());
		Instant base = Instant.now().truncatedTo(ChronoUnit.SECONDS);
		String[] labels = { "ufk1_A", "ufk1_B", "ufk1_C", "ufk1_D", "ufk1_E" };
		for (int i = 0; i < labels.length; i++) {
			insert(session.userId(), labels[i], "NEW_REACTION", false, base.minusSeconds(100 + i));
		}
		JsonNode first = page(session.token(), 2, "SOCIAL", null, true);
		JsonNode second = page(session.token(), 2, "SOCIAL", next(first), true);

		markRead(session.token(), idOf(readLabel, first, second));
		List<Notice> rest = walk(session.token(), 2, "SOCIAL", next(second), "ufk1_");

		assertThat(rest).containsExactly(Notice.unread("ufk1_E"), Notice.read(readLabel));
	}

	/**
	 * Um aviso novo que chega entre uma página e outra não repete o que já foi entregue. N é mais
	 * recente que tudo, então entra antes de A na ordem; ele não aparece nesta paginação porque já
	 * ficou para trás do cursor, e o cliente o vê ao recarregar a primeira página.
	 */
	@Test
	void aNoticeArrivingBetweenPagesDoesNotRepeatTheDeliveredOnes() throws Exception {
		var session = auth.authenticate("notif_unread_key_new");
		Instant base = Instant.now().truncatedTo(ChronoUnit.SECONDS);
		String[] labels = { "ufk3_A", "ufk3_B", "ufk3_C", "ufk3_D", "ufk3_E" };
		for (int i = 0; i < labels.length; i++) {
			insert(session.userId(), labels[i], "NEW_REACTION", false, base.minusSeconds(100 + i));
		}
		JsonNode first = page(session.token(), 2, "SOCIAL", null, true);

		insert(session.userId(), "ufk3_N", "NEW_REACTION", false, base.minusSeconds(50));
		List<Notice> rest = walk(session.token(), 2, "SOCIAL", next(first), "ufk3_");

		assertThat(rest).containsExactly(Notice.unread("ufk3_C"), Notice.unread("ufk3_D"), Notice.unread("ufk3_E"));
	}

	/**
	 * A coluna guarda segundos, então avisos do mesmo segundo são comuns. Com três empatados e páginas
	 * de dois, a primeira página termina no meio do empate e a segunda precisa trazer o terceiro. A
	 * ordem dentro do empate segue o id, que tem sufixo aleatório, por isso não importa.
	 */
	@Test
	void noticesFromTheSameSecondAreNotSkippedAtThePageEdge() throws Exception {
		var session = auth.authenticate("notif_unread_key_tie");
		Instant sameSecond = Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(100);
		for (String label : new String[] { "ufk5_A", "ufk5_B", "ufk5_C" }) {
			insert(session.userId(), label, "NEW_REACTION", false, sameSecond);
		}

		List<Notice> all = walk(session.token(), 2, "SOCIAL", null, "ufk5_");

		assertThat(all).containsExactlyInAnyOrder(Notice.unread("ufk5_A"), Notice.unread("ufk5_B"),
			Notice.unread("ufk5_C"));
	}

	private JsonNode page(String token, int limit, String context, String cursor, Boolean unreadFirst)
			throws Exception {
		var request = get("/notifications").param("limit", String.valueOf(limit))
			.header("X-Session-Token", token);
		if (unreadFirst != null) {
			request.param("unreadFirst", String.valueOf(unreadFirst));
		}
		if (context != null) {
			request.param("context", context);
		}
		if (cursor != null) {
			request.param("cursor", cursor);
		}
		String body = mockMvc.perform(request).andExpect(status().isOk()).andReturn().getResponse()
			.getContentAsString();
		return objectMapper.readTree(body);
	}

	/** Ids do cenario, sem o sufixo aleatorio, na ordem da pagina. */
	private static List<String> mine(JsonNode page, String prefix) {
		List<String> ids = new ArrayList<>();
		page.get("items").forEach(item -> {
			String id = item.get("id").asString();
			if (id.startsWith(prefix)) {
				ids.add(id.substring(0, id.lastIndexOf('_')));
			}
		});
		return ids;
	}

	/** Um aviso da resposta reduzido ao que o teste confere: o id do cenário sem o sufixo e se veio lido. */
	private record Notice(String label, boolean read) {

		static Notice unread(String label) {
			return new Notice(label, false);
		}

		static Notice read(String label) {
			return new Notice(label, true);
		}
	}

	/** Os avisos do cenário na ordem da página. */
	private static List<Notice> noticesOf(JsonNode page, String prefix) {
		List<Notice> notices = new ArrayList<>();
		page.get("items").forEach(item -> {
			String id = item.get("id").asString();
			if (id.startsWith(prefix)) {
				notices.add(new Notice(id.substring(0, id.lastIndexOf('_')), item.get("read").asBoolean()));
			}
		});
		return notices;
	}

	/** O id gravado (com o sufixo) do aviso do cenário que alguma das páginas entregou. */
	private static String idOf(String label, JsonNode... pages) {
		for (JsonNode page : pages) {
			for (JsonNode item : page.get("items")) {
				String id = item.get("id").asString();
				if (id.startsWith(label + "_")) {
					return id;
				}
			}
		}
		throw new AssertionError("nenhuma página trouxe " + label);
	}

	/** Pagina no modo dos não lidos a partir de {@code cursor} (nulo = do começo) até o fim; teto de 10 páginas. */
	private List<Notice> walk(String token, int limit, String context, String cursor, String prefix)
			throws Exception {
		List<Notice> seen = new ArrayList<>();
		int pages = 0;
		do {
			JsonNode page = page(token, limit, context, cursor, true);
			seen.addAll(noticesOf(page, prefix));
			cursor = next(page);
		}
		while (cursor != null && ++pages < 10);
		return seen;
	}

	private static String next(JsonNode page) {
		return page.get("nextCursor").isNull() ? null : page.get("nextCursor").asString();
	}

	private void markRead(String token, String id) throws Exception {
		mockMvc.perform(post("/notifications/" + id + "/read").header("X-Session-Token", token)
				.header("Idempotency-Key", "ufk-read-" + UUID.randomUUID()))
			.andExpect(status().isOk());
	}

	private void insert(String userId, String id, String kind, boolean read, Instant createdAt) {
		insertFrom(userId, id, kind, "sistema", read, createdAt);
	}

	/** {@code id} e so a etiqueta do cenario; o id gravado e ele mais um sufixo aleatorio. */
	private void insertFrom(String userId, String id, String kind, String actorId, boolean read, Instant createdAt) {
		jdbc.update("""
				insert into notifications (id, user_id, kind, actor_id, title, body, is_read, created_at)
				values (?, ?, ?, ?, 'Aviso', 'corpo', ?, ?)
				""", id + "_" + UUID.randomUUID().toString().substring(0, 8), userId, kind, actorId, read,
			Timestamp.from(createdAt));
	}
}

package com.socialcoisa.rede.shared.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

import com.socialcoisa.rede.feed.application.port.out.OutboxEventRepository;
import com.socialcoisa.rede.identity.application.EmailService;
import com.socialcoisa.rede.shared.web.TestAuthHelper;
import com.socialcoisa.rede.shared.web.TestAuthHelper.AuthSession;

import tools.jackson.databind.ObjectMapper;

/**
 * Publicação em comunidade favorita (#1282): o aviso nasce desligado, só chega em quem ligou o
 * opt-in E favoritou a comunidade, e o indicador da comunidade favorita acende.
 */
@Tag("critico")
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
	"rede.admin.emails=notif1282_mod@test.com",
	"rede.outbox.worker-initial-delay-ms=3600000",
	"rede.outbox.worker-delay-ms=3600000" })
class FavoriteCommunityPostNotificationTests {

	private static final String KINDO = "FAVORITE_COMMUNITY_POST";

	@Autowired private MockMvc mvc;
	@Autowired private ObjectMapper json;
	@Autowired private JdbcTemplate jdbc;
	@Autowired private SpringDataOutboxEventJpaRepository eventosOutbox;
	@Autowired private SpringDataOutboxHandlerReceiptJpaRepository recibosOutbox;
	@Autowired private List<OutboxEventHandler> consumidores;
	@Autowired private OutboxMetrics metricas;
	@Autowired private org.springframework.transaction.PlatformTransactionManager transacoes;
	@MockitoBean private EmailService email;
	@MockitoSpyBean private OutboxEventRepository outbox;

	private OutboxWorker worker;
	private final Clock relogioEntrega = Clock.fixed(Instant.parse("2090-01-01T00:00:00Z"), ZoneOffset.UTC);
	private final String marcador = "notif1282_" + UUID.randomUUID().toString().substring(0, 8);
	private final List<String> contas = new ArrayList<>();
	private final List<String> comunidades = new ArrayList<>();
	private TestAuthHelper auth;
	private AuthSession autor;

	@BeforeEach
	void preparar() throws Exception {
		worker = new OutboxWorker(eventosOutbox, recibosOutbox, consumidores, relogioEntrega, transacoes, metricas, 60,
			20);
		doAnswer(invocacao -> {
			invocacao.callRealMethod();
			adiarEventos(invocacao.getArgument(1, String.class));
			return null;
		}).when(outbox).append(eq("FavoriteCommunityPostPublished"), anyString(), anyString());
		auth = new TestAuthHelper(mvc, json);
		autor = conta("autor");
	}

	@AfterEach
	void limpar() {
		for (String comunidade : comunidades) {
			jdbc.update("delete from processed_event_handlers where event_id in (select id from outbox_events where aggregate_id in (select id from posts where community_id = ?))", comunidade);
			jdbc.update("delete from outbox_events where aggregate_id in (select id from posts where community_id = ?)", comunidade);
			jdbc.update("delete from notifications where href = ?", "/comunidades/" + comunidade);
			jdbc.update("delete from favorite_communities where community_id = ?", comunidade);
			jdbc.update("delete from community_members where community_id = ?", comunidade);
			jdbc.update("delete from posts where community_id = ?", comunidade);
			jdbc.update("delete from communities where id = ?", comunidade);
		}
		for (String conta : contas) {
			jdbc.update("delete from notification_preferences where user_id = ?", conta);
			jdbc.update("delete from notifications where user_id = ? or actor_id = ?", conta, conta);
			jdbc.update("delete from user_blocks where blocker_id = ? or blocked_id = ?", conta, conta);
		}
	}

	@Test
	void avisaSomenteQuemFavoritouELigouOOptIn() throws Exception {
		var favorita = conta("favorita");
		var semOptIn = conta("sem_optin");
		var naoFavoritou = conta("nao_favoritou");
		String comunidade = comunidadeDe();
		favoritar(favorita, comunidade);
		favoritar(semOptIn, comunidade);
		optIn(favorita, true);
		optIn(naoFavoritou, true);

		String post = pubicar(autor, comunidade, "Primeira publicação");
		processarUltimoEvento(post);
		assertThat(avisos(favorita)).isEqualTo(1);
		assertThat(avisos(semOptIn)).isZero();
		assertThat(avisos(naoFavoritou)).isZero();
		assertThat(avisos(autor)).isZero();

		mvc.perform(get("/notifications").header("X-Session-Token", favorita.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items[0].kind").value(KINDO))
			.andExpect(jsonPath("$.items[0].module").value("GROUPS"))
			.andExpect(jsonPath("$.items[0].actorId").value(autor.userId()))
			.andExpect(jsonPath("$.items[0].href").value("/comunidades/" + comunidade))
			.andExpect(jsonPath("$.items[0].read").value(false));
	}

	@Test
	void publicacoesSeguidasViramUmAvisoComContagemEAcendemAComunidadeFavorita() throws Exception {
		var favorita = conta("contagem");
		String comunidade = comunidadeDe();
		favoritar(favorita, comunidade);
		optIn(favorita, true);

		String post = pubicar(autor, comunidade, "Uma");
		processarUltimoEvento(post);
		post = pubicar(autor, comunidade, "Duas");
		processarUltimoEvento(post);

		assertThat(avisos(favorita)).isEqualTo(1);
		assertThat(jdbc.queryForObject("select body from notifications where user_id = ? and kind = ?", String.class,
			favorita.userId(), KINDO)).isEqualTo("2 novas publicações em " + nomeDa(comunidade) + ".");

		// O aviso aponta para a lista de comunidades: o indicador da favorita precisa acender.
		mvc.perform(get("/notifications/unread-summary").header("X-Session-Token", favorita.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.byCommunity." + comunidade).value(1));
	}

	@Test
	void desligarOOptInOuBloquearOAutorApagaOEnvio() throws Exception {
		var desligou = conta("desligou");
		var bloqueou = conta("bloqueou");
		String comunidade = comunidadeDe();
		optIn(desligou, true);
		optIn(bloqueou, true);
		favoritar(desligou, comunidade);
		favoritar(bloqueou, comunidade);
		optIn(desligou, false);
		bloquear(bloqueou, autor);

		String post = pubicar(autor, comunidade, "Sem ninguém para avisar");
		processarUltimoEvento(post);
		assertThat(avisos(desligou)).isZero();
		assertThat(avisos(bloqueou)).isZero();
	}

	@Test
	void silencioDeComentariosEmPublicacoesDesligaOTambem() throws Exception {
		var silenciou = conta("silenciou");
		String comunidade = comunidadeDe();
		favoritar(silenciou, comunidade);
		optIn(silenciou, true);
		mvc.perform(put("/me/notification-preferences").header("X-Session-Token", silenciou.token())
				.contentType(MediaType.APPLICATION_JSON).content("{\"mutePostComments\":true}"))
			.andExpect(status().isOk());

		String post = pubicar(autor, comunidade, "Silenciada");
		processarUltimoEvento(post);
		assertThat(avisos(silenciou)).isZero();
		// Prova que o motivo foi o silêncio, e não um evento errado: o aviso só nasce com ele desligado.
		mvc.perform(put("/me/notification-preferences").header("X-Session-Token", silenciou.token())
				.contentType(MediaType.APPLICATION_JSON).content("{\"mutePostComments\":false}"))
			.andExpect(status().isOk());
		post = pubicar(autor, comunidade, "Lida depois");
		processarUltimoEvento(post);
		assertThat(avisos(silenciou)).isEqualTo(1);
	}

	/** Publica pelos endpoints do app, como a tela faz (assunto herdado da comunidade). */
	private String pubicar(AuthSession autorDaPublicacao, String comunidade, String texto) throws Exception {
		mvc.perform(post("/feed/posts").header("X-Session-Token", autorDaPublicacao.token())
				.header("X-Client-Origin", "https://enois.ia.br").header("Idempotency-Key", UUID.randomUUID().toString())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("type", "INSIGHT", "content", texto, "communityId", comunidade))))
			.andExpect(status().isCreated());
		return jdbc.queryForObject("select id from posts where author_id = ? and community_id = ? and content = ?",
			String.class, autorDaPublicacao.userId(), comunidade, texto);
	}

	private String processarUltimoEvento(String postId) {
		// Do mais recente para o mais antigo: o worker real pode ter concluído o último no append, e
		// aí a vez é da pendência anterior (que pode já ter sido reentregue por ele também).
		for (String evento : jdbc.queryForList("""
				select id from outbox_events where event_type = 'FavoriteCommunityPostPublished'
				and aggregate_id = ? order by id desc""", String.class, postId)) {
			jdbc.update("update outbox_events set next_attempt_at = ? where id = ?",
				java.sql.Timestamp.from(relogioEntrega.instant().minusSeconds(1)), evento);
			// A reserva do worker real deixa a linha presa até o prazo de reserva vencer: o cenário libera.
			jdbc.update("update outbox_events set claimed_at = null where id = ?", evento);
			if (worker.processOne(evento)) return evento;
		}
		throw new AssertionError("nenhum evento do autor estava pendente para processar");
	}



	/**
	 * Deixa o evento elegível para o relógio do cenário. O worker real pode tê-lo processado no
	 * append (com o relógio comum) e ter devolvido o evento para PENDING com next_attempt_at — é
	 * essa pendência que aqui passa a estar no prazo; concluído de verdade, nada muda.
	 */
	private void adiarEventos(String postId) {
		jdbc.update("update outbox_events set next_attempt_at = ? where aggregate_id = ?"
				+ " and event_type = 'FavoriteCommunityPostPublished' and status = 'PENDING'",
			java.sql.Timestamp.from(relogioEntrega.instant().minusSeconds(1)), postId);
	}

	private AuthSession conta(String sufixo) throws Exception {
		var conta = auth.authenticate(marcador + "_" + sufixo);
		contas.add(conta.userId());
		return conta;
	}

	/** Comunidade criada pelo autor pelo endpoint de sempre (ele vira ADMIN e pode publicar). */
	private String comunidadeDe() throws Exception {
		mvc.perform(post("/communities").header("X-Session-Token", autor.token())
				.header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("name", marcador + " Roda"))))
			.andExpect(status().is2xxSuccessful());
		// A resposta do POST pode trazer o payload; o id é lido como o cliente lê (aqui, o corpo cru
		// já é o JSON da visão, mas o teste não depende do formato aninhado).
		String id = jdbc.queryForObject("select id from communities where created_by = ? and name = ?",
			String.class, autor.userId(), marcador + " Roda");
		comunidades.add(id);
		return id;
	}

	private void favoritar(AuthSession conta, String comunidade) {
		jdbc.update("insert into favorite_communities (id, community_id, user_id, created_at)"
			+ " values (?, ?, ?, current_timestamp)", "fav_" + UUID.randomUUID().toString().replace("-", ""),
			comunidade, conta.userId());
	}

	private void optIn(AuthSession conta, boolean ligado) throws Exception {
		mvc.perform(put("/me/notification-preferences").header("X-Session-Token", conta.token())
				.contentType(MediaType.APPLICATION_JSON).content("{\"favoriteCommunityPosts\":" + ligado + "}"))
			.andExpect(status().isOk());
	}

	private void bloquear(AuthSession quem, AuthSession alvo) throws Exception {
		mvc.perform(post("/network/blocks/" + alvo.userId()).header("X-Session-Token", quem.token())
				.header("Idempotency-Key", UUID.randomUUID().toString()))
			.andExpect(status().is2xxSuccessful());
	}

	private String nomeDa(String comunidade) {
		return jdbc.queryForObject("select name from communities where id = ?", String.class, comunidade);
	}

	private int avisos(AuthSession conta) {
		return jdbc.queryForObject("select count(*) from notifications where user_id = ? and kind = ?", Integer.class,
			conta.userId(), KINDO);
	}
}
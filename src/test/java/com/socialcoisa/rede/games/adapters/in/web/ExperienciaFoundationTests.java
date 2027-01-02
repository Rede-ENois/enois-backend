package com.socialcoisa.rede.games.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.hamcrest.Matchers.hasItems;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.games.application.ExperienciaEmissionService;
import com.socialcoisa.rede.games.application.ExperienciaEmissionService.EmissionLimits;
import com.socialcoisa.rede.games.domain.ExperienciaPersistente;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class ExperienciaFoundationTests {

	@Autowired
	private MockMvc mockMvc;
	@Autowired
	private ObjectMapper objectMapper;
	@Autowired
	private JdbcTemplate jdbc;
	@Autowired
	private CoinService coins;

	private TestAuthHelper auth;

	@BeforeEach
	void setUp() {
		auth = new TestAuthHelper(mockMvc, objectMapper);
		jdbc.update("delete from experiencia_persistent_states");
		jdbc.update("delete from experiencia_emissions");
		jdbc.update("delete from experiencia_emission_locks");
	}

	private String estado(String expectedVersionJson, String stateJson) {
		return "{\"expectedVersion\":" + expectedVersionJson + ",\"state\":" + stateJson + "}";
	}

	@Test
	void estadoPersistenteUsaConcorrenciaOtimistaEIsolamento() throws Exception {
		var session = auth.authenticate("r5_estado_a");
		mockMvc.perform(get("/experiencias/taverna/estado")).andExpect(status().isUnauthorized());
		mockMvc.perform(get("/experiencias/taverna/estado").header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("taverna"))
			.andExpect(jsonPath("$.version").value(0))
			.andExpect(jsonPath("$.state").isMap());
		mockMvc.perform(get("/experiencias/eco/estado").header("X-Session-Token", session.token()))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PERSISTENTE_DESCONHECIDA"));
		mockMvc.perform(get("/experiencias/nao_existe/estado").header("X-Session-Token", session.token()))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_PERSISTENTE_DESCONHECIDA"));

		mockMvc.perform(put("/experiencias/taverna/estado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(estado("0", "{\"mesas\":2}")))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(1))
			.andExpect(jsonPath("$.state.mesas").value(2))
			.andExpect(jsonPath("$.updatedAt").isNumber());
		mockMvc.perform(put("/experiencias/taverna/estado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(estado("0", "{\"mesas\":9}")))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ESTADO_CONFLITO"));
		mockMvc.perform(put("/experiencias/taverna/estado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(estado("1", "{\"mesas\":3}"))
			)
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(2))
			.andExpect(jsonPath("$.state.mesas").value(3));
		mockMvc.perform(put("/experiencias/taverna/estado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(estado("1", "{\"mesas\":4}")))
			.andExpect(status().isConflict());
		mockMvc.perform(put("/experiencias/taverna/estado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(estado("2", "[1,2]")))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ESTADO_INVALIDO"));
		mockMvc.perform(put("/experiencias/taverna/estado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content("{\"state\":{}}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ESTADO_INVALIDO"));
		mockMvc.perform(put("/experiencias/taverna/estado").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(estado("2", "{\"blob\":\"" + "x".repeat(40_000) + "\"}")))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ESTADO_INVALIDO"));
		mockMvc.perform(post("/experiencias/taverna/estado").header("X-Session-Token", session.token()))
			.andExpect(status().isMethodNotAllowed());
		mockMvc.perform(put("/experiencias/taverna/estado").contentType(MediaType.APPLICATION_JSON)
				.content(estado("0", "{\"mesas\":2}")))
			.andExpect(status().isUnauthorized());

		var other = auth.authenticate("r5_estado_b");
		mockMvc.perform(get("/experiencias/taverna/estado").header("X-Session-Token", other.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(0));
		mockMvc.perform(put("/experiencias/taverna/estado").header("X-Session-Token", other.token())
				.contentType(MediaType.APPLICATION_JSON).content(estado("0", "{\"mesas\":7}")))
			.andExpect(status().isOk());
		mockMvc.perform(get("/experiencias/taverna/estado").header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(2))
			.andExpect(jsonPath("$.state.mesas").value(3));
	}

	@Test
	void lojaCosmeticaCompraNaCarteiraOficialComIdempotenciaEPosse() throws Exception {
		var session = auth.authenticate("r5_loja_a");
		mockMvc.perform(get("/experiencias/loja/cosmeticos"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items.length()").value(5))
			.andExpect(jsonPath("$.items[0].id").value("taverna_balcao_carvalho"))
			.andExpect(jsonPath("$.items[0].game").value("taverna"))
			.andExpect(jsonPath("$.items[0].priceMf").value(15_000));
		mockMvc.perform(get("/experiencias/loja/cosmeticos/minhas"))
			.andExpect(status().isUnauthorized());
		mockMvc.perform(get("/experiencias/loja/cosmeticos/minhas").header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.owned.length()").value(0));
		mockMvc.perform(post("/experiencias/loja/cosmeticos/nao_existe/comprar")
				.header("X-Session-Token", session.token()))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_COSMETICO_DESCONHECIDO"));
		mockMvc.perform(post("/experiencias/loja/cosmeticos/taverna_balcao_carvalho/comprar")
				.header("X-Session-Token", session.token()))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INSUFFICIENT_SPARKS"));

		long before = coins.balance(session.userId());
		coins.reward(session.userId(), CoinService.FAIS(50), "teste-r5-loja:" + session.userId(),
			"Credito de teste");
		long funded = coins.balance(session.userId());
		assertThat(funded).isEqualTo(before + CoinService.FAIS(50));
		mockMvc.perform(post("/experiencias/loja/cosmeticos/taverna_balcao_carvalho/comprar")
				.header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.item.id").value("taverna_balcao_carvalho"))
			.andExpect(jsonPath("$.alreadyOwned").value(false))
			.andExpect(jsonPath("$.balanceMf").value(funded - 15_000));
		long afterFirst = coins.balance(session.userId());
		assertThat(afterFirst).isEqualTo(funded - 15_000);
		mockMvc.perform(post("/experiencias/loja/cosmeticos/taverna_balcao_carvalho/comprar")
				.header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.alreadyOwned").value(true))
			.andExpect(jsonPath("$.balanceMf").value(afterFirst));
		assertThat(coins.balance(session.userId())).isEqualTo(afterFirst);
		mockMvc.perform(post("/experiencias/loja/cosmeticos/mina_picareta_dourada/comprar")
				.header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.alreadyOwned").value(false));
		assertThat(coins.balance(session.userId())).isEqualTo(afterFirst - 20_000);
		mockMvc.perform(post("/experiencias/loja/cosmeticos/fortaleza_muralha_rubi/comprar")
				.header("X-Session-Token", session.token()))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INSUFFICIENT_SPARKS"));
		mockMvc.perform(get("/experiencias/loja/cosmeticos/minhas").header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.owned.length()").value(2))
			.andExpect(jsonPath("$.owned", hasItems("taverna_balcao_carvalho", "mina_picareta_dourada")));
	}

	@Test
	void emissaoRespeitaOrcamentoDiarioSemanalGlobalEIdempotencia() throws Exception {
		var userA = auth.authenticate("r5_emissao_a");
		var userB = auth.authenticate("r5_emissao_b");
		var userC = auth.authenticate("r5_emissao_c");
		var userD = auth.authenticate("r5_emissao_d");
		TestClock clock = new TestClock(Instant.parse("2027-01-05T12:00:00Z"));
		var service = new ExperienciaEmissionService(jdbc, coins, clock,
			new EmissionLimits(10_000L, 15_000L, 12_000L, 10_000L));

		long beforeA = coins.balance(userA.userId());
		var first = service.grant(userA.userId(), ExperienciaPersistente.TAVERNA, 8_000L, "ra1", "Teste");
		assertThat(first.alreadyGranted()).isFalse();
		assertThat(first.playerDailyUsedMf()).isEqualTo(8_000L);
		assertThat(coins.balance(userA.userId())).isEqualTo(beforeA + 8_000L);
		var retry = service.grant(userA.userId(), ExperienciaPersistente.TAVERNA, 8_000L, "ra1", "Teste");
		assertThat(retry.alreadyGranted()).isTrue();
		assertThat(retry.amountMf()).isEqualTo(8_000L);
		assertThat(coins.balance(userA.userId())).isEqualTo(beforeA + 8_000L);

		service.grant(userA.userId(), ExperienciaPersistente.TAVERNA, 2_000L, "ra2", null);
		ApiException daily = catchThrowableOfType(
			() -> service.grant(userA.userId(), ExperienciaPersistente.TAVERNA, 1_000L, "ra3", null),
			ApiException.class);
		assertThat(daily).isNotNull();
		assertThat(daily.status()).isEqualTo(429);
		assertThat(daily.code()).isEqualTo("EXPERIENCIA_ORCAMENTO_ESGOTADO");

		ApiException tooBig = catchThrowableOfType(
			() -> service.grant(userA.userId(), ExperienciaPersistente.TAVERNA, 11_000L, "ra4", null),
			ApiException.class);
		assertThat(tooBig).isNotNull();
		assertThat(tooBig.status()).isEqualTo(400);
		assertThat(tooBig.code()).isEqualTo("EXPERIENCIA_EMISSAO_INVALIDA");
		ApiException badRef = catchThrowableOfType(
			() -> service.grant(userA.userId(), ExperienciaPersistente.TAVERNA, 1_000L, "x", null),
			ApiException.class);
		assertThat(badRef).isNotNull();
		assertThat(badRef.code()).isEqualTo("EXPERIENCIA_EMISSAO_INVALIDA");

		clock.advance(Duration.ofDays(1));
		var secondDay = service.grant(userA.userId(), ExperienciaPersistente.TAVERNA, 5_000L, "ra5", null);
		assertThat(secondDay.alreadyGranted()).isFalse();
		assertThat(secondDay.playerWeeklyUsedMf()).isEqualTo(15_000L);
		clock.advance(Duration.ofDays(1));
		ApiException weekly = catchThrowableOfType(
			() -> service.grant(userA.userId(), ExperienciaPersistente.TAVERNA, 1_000L, "ra6", null),
			ApiException.class);
		assertThat(weekly).isNotNull();
		assertThat(weekly.status()).isEqualTo(429);

		service.grant(userB.userId(), ExperienciaPersistente.TAVERNA, 2_000L, "rb1", null);
		service.grant(userC.userId(), ExperienciaPersistente.TAVERNA, 10_000L, "rc1", null);
		ApiException global = catchThrowableOfType(
			() -> service.grant(userD.userId(), ExperienciaPersistente.TAVERNA, 1_000L, "rd1", null),
			ApiException.class);
		assertThat(global).isNotNull();
		assertThat(global.status()).isEqualTo(429);
		assertThat(coins.balance(userD.userId())).isZero();

		// Outro jogo tem orçamento próprio (o global é por jogo).
		var otherGame = service.grant(userD.userId(), ExperienciaPersistente.MINA, 1_000L, "rd2", null);
		assertThat(otherGame.alreadyGranted()).isFalse();

		// Depois de 7 dias a janela semanal expira e o orçamento do jogador reabre.
		clock.advance(Duration.ofDays(7));
		var reopened = service.grant(userA.userId(), ExperienciaPersistente.TAVERNA, 5_000L, "ra7", null);
		assertThat(reopened.alreadyGranted()).isFalse();
		assertThat(reopened.playerWeeklyUsedMf()).isEqualTo(5_000L);
		assertThat(reopened.globalDailyUsedMf()).isEqualTo(5_000L);
		var budget = service.budget(userA.userId(), ExperienciaPersistente.TAVERNA);
		assertThat(budget.playerDailyUsedMf()).isEqualTo(5_000L);
		assertThat(budget.playerDailyLimitMf()).isEqualTo(10_000L);
		assertThat(budget.playerWeeklyUsedMf()).isEqualTo(5_000L);
		assertThat(budget.playerWeeklyLimitMf()).isEqualTo(15_000L);
		assertThat(budget.globalDailyUsedMf()).isEqualTo(5_000L);
		assertThat(budget.globalDailyLimitMf()).isEqualTo(12_000L);
		assertThat(coins.balance(userA.userId())).isEqualTo(beforeA + 20_000L);
	}

	private static final class TestClock extends Clock {
		private final AtomicReference<Instant> instant;
		private final ZoneId zone;

		TestClock(Instant start) {
			this(new AtomicReference<>(start), ZoneOffset.UTC);
		}

		private TestClock(AtomicReference<Instant> instant, ZoneId zone) {
			this.instant = instant;
			this.zone = zone;
		}

		void advance(Duration duration) {
			instant.updateAndGet(current -> current.plus(duration));
		}

		@Override
		public ZoneId getZone() {
			return zone;
		}

		@Override
		public Clock withZone(ZoneId newZone) {
			return new TestClock(instant, newZone);
		}

		@Override
		public Instant instant() {
			return instant.get();
		}
	}
}

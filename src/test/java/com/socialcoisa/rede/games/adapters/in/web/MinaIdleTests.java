package com.socialcoisa.rede.games.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.hamcrest.Matchers.hasItems;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.games.application.ExperienciaEmissionService;
import com.socialcoisa.rede.games.application.ExperienciaEmissionService.EmissionLimits;
import com.socialcoisa.rede.games.application.ExperienciaPersistentStateService;
import com.socialcoisa.rede.games.application.MinaIdleService;
import com.socialcoisa.rede.games.application.MinaIdleService.MinaView;
import com.socialcoisa.rede.games.domain.ExperienciaPersistente;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@SpringBootTest
@AutoConfigureMockMvc
@Import(MinaIdleTests.ClockConfig.class)
class MinaIdleTests {

	private static final Instant INICIO = Instant.parse("2027-01-10T15:00:00Z");

	@TestConfiguration
	static class ClockConfig {
		@Bean
		@Primary
		MutableClock minaTestClock() {
			return new MutableClock(INICIO);
		}
	}

	@Autowired
	private MockMvc mockMvc;
	@Autowired
	private ObjectMapper objectMapper;
	@Autowired
	private JdbcTemplate jdbc;
	@Autowired
	private CoinService coins;
	@Autowired
	private ExperienciaPersistentStateService states;
	@Autowired
	private MinaIdleService mina;
	@Autowired
	private MutableClock clock;

	private TestAuthHelper auth;

	@BeforeEach
	void setUp() {
		auth = new TestAuthHelper(mockMvc, objectMapper);
		clock.set(INICIO);
		jdbc.update("delete from experiencia_persistent_states where game = 'mina'");
		jdbc.update("delete from experiencia_emissions where game = 'mina'");
		jdbc.update("delete from experiencia_emission_locks where game = 'mina'");
	}

	private String usuario(String prefixo) {
		return prefixo + "_" + UUID.randomUUID().toString().substring(0, 8);
	}

	private String json(Object value) throws Exception {
		return objectMapper.writeValueAsString(value);
	}

	private int seed(String userId, long minerio, long cristais, int profundidade, int picareta,
			int aprendiz, int duende, int forja) {
		ObjectNode node = objectMapper.createObjectNode();
		node.put("schema", 1);
		node.put("minerio", minerio);
		node.put("cristais", cristais);
		node.put("profundidade", profundidade);
		node.put("chefeHp", 0);
		ObjectNode niveis = node.putObject("niveis");
		niveis.put("picareta", picareta);
		niveis.put("aprendiz", aprendiz);
		niveis.put("duende", duende);
		niveis.put("forja", forja);
		node.put("lastTickAt", clock.millis());
		node.put("restoProducao", 0);
		node.putArray("marcosResgatados");
		return states.save(userId, ExperienciaPersistente.MINA, 0, node).version();
	}

	@Test
	void estadoInicialMineraMelhoraERespeitaTetoOffline() throws Exception {
		String nome = usuario("r8_mina");
		var session = auth.authenticate(nome);
		String user = session.userId();

		mockMvc.perform(get("/experiencias/mina")).andExpect(status().isUnauthorized());
		mockMvc.perform(get("/experiencias/mina").header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("mina"))
			.andExpect(jsonPath("$.version").value(1))
			.andExpect(jsonPath("$.minerio").value(0))
			.andExpect(jsonPath("$.cristais").value(0))
			.andExpect(jsonPath("$.profundidade").value(0))
			.andExpect(jsonPath("$.profundidadeMax").value(50))
			.andExpect(jsonPath("$.poderPorClique").value(1))
			.andExpect(jsonPath("$.bonusPercentual").value(100))
			.andExpect(jsonPath("$.minerioPorHora").value(0))
			.andExpect(jsonPath("$.chefeHp").value(0))
			.andExpect(jsonPath("$.chefeMaxHp").value(0))
			.andExpect(jsonPath("$.reliquias.length()").value(0))
			.andExpect(jsonPath("$.melhorias.length()").value(4))
			.andExpect(jsonPath("$.melhorias[0].id").value("picareta"))
			.andExpect(jsonPath("$.melhorias[0].nivel").value(1))
			.andExpect(jsonPath("$.melhorias[0].proximoCusto").value(15))
			.andExpect(jsonPath("$.melhorias[0].usaCristais").value(false))
			.andExpect(jsonPath("$.melhorias[1].id").value("aprendiz"))
			.andExpect(jsonPath("$.melhorias[1].proximoCusto").value(30))
			.andExpect(jsonPath("$.melhorias[2].id").value("duende"))
			.andExpect(jsonPath("$.melhorias[2].desbloqueada").value(false))
			.andExpect(jsonPath("$.melhorias[2].requisitoProfundidade").value(5))
			.andExpect(jsonPath("$.melhorias[3].id").value("forja"))
			.andExpect(jsonPath("$.melhorias[3].proximoCusto").value(1))
			.andExpect(jsonPath("$.melhorias[3].usaCristais").value(true))
			.andExpect(jsonPath("$.marcos.length()").value(3))
			.andExpect(jsonPath("$.marcos[0].id").value("profundidade_5"))
			.andExpect(jsonPath("$.marcos[0].recompensaMf").value(2000))
			.andExpect(jsonPath("$.marcos[0].alcancado").value(false))
			.andExpect(jsonPath("$.marcos[2].profundidade").value(20));

		String minerar = json(java.util.Map.of("expectedVersion", 1, "cliques", 5));
		mockMvc.perform(post("/experiencias/mina/minerar").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(minerar))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(2))
			.andExpect(jsonPath("$.minerio").value(5));
		mockMvc.perform(post("/experiencias/mina/minerar").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(minerar))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ESTADO_CONFLITO"));

		mockMvc.perform(post("/experiencias/mina/melhorar").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 2, "melhoriaId", "picareta"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MINA_MINERIO_INSUFICIENTE"));

		mockMvc.perform(post("/experiencias/mina/minerar").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 2, "cliques", 25))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(3))
			.andExpect(jsonPath("$.minerio").value(30));
		mockMvc.perform(post("/experiencias/mina/melhorar").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 3, "melhoriaId", "picareta"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(4))
			.andExpect(jsonPath("$.minerio").value(15))
			.andExpect(jsonPath("$.melhorias[0].nivel").value(2))
			.andExpect(jsonPath("$.melhorias[0].proximoCusto").value(23))
			.andExpect(jsonPath("$.poderPorClique").value(2));
		mockMvc.perform(post("/experiencias/mina/minerar").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 4, "cliques", 25))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(5))
			.andExpect(jsonPath("$.minerio").value(65));
		mockMvc.perform(post("/experiencias/mina/melhorar").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 5, "melhoriaId", "aprendiz"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(6))
			.andExpect(jsonPath("$.minerio").value(35))
			.andExpect(jsonPath("$.minerioPorHora").value(180))
			.andExpect(jsonPath("$.melhorias[1].nivel").value(1));

		// Leitura projeta o tick sem gravar nem mudar a versão (10 min a 180/h = 30).
		clock.advance(Duration.ofMinutes(10));
		mockMvc.perform(get("/experiencias/mina").header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(6))
			.andExpect(jsonPath("$.minerio").value(65))
			.andExpect(jsonPath("$.producaoLimitadaOffline").value(false));

		// 20 h depois acumulam só o teto de 8 h (180 * 8 = 1440) sobre o salvo (35).
		clock.set(INICIO.plus(Duration.ofHours(20)));
		session = auth.authenticate(nome);
		mockMvc.perform(get("/experiencias/mina").header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(6))
			.andExpect(jsonPath("$.minerio").value(1475))
			.andExpect(jsonPath("$.producaoLimitadaOffline").value(true));
		mockMvc.perform(post("/experiencias/mina/minerar").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 6, "cliques", 1))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(7))
			.andExpect(jsonPath("$.minerio").value(1477))
			.andExpect(jsonPath("$.producaoLimitadaOffline").value(false));
	}

	@Test
	void escavarEnfrentaChefeDesbloqueiaReliquiaECristais() throws Exception {
		String user = auth.authenticate(usuario("r8_chefe")).userId();
		seed(user, 1_000, 0, 0, 5, 0, 0, 0);

		var v = mina.escavar(user, 1);
		assertThat(v.profundidade()).isEqualTo(1);
		assertThat(v.minerio()).isEqualTo(980L);
		assertThat(v.version()).isEqualTo(2);

		v = mina.escavar(user, 2);
		v = mina.escavar(user, 3);
		v = mina.escavar(user, 4);
		assertThat(v.profundidade()).isEqualTo(4);
		v = mina.escavar(user, v.version());
		assertThat(v.version()).isEqualTo(6);
		assertThat(v.profundidade()).isEqualTo(4);
		assertThat(v.chefeHp()).isEqualTo(125L);
		assertThat(v.chefeMaxHp()).isEqualTo(125L);
		assertThat(v.minerio()).isEqualTo(812L);

		ApiException cavando = catchThrowableOfType(() -> mina.escavar(user, 6), ApiException.class);
		assertThat(cavando.status()).isEqualTo(409);
		assertThat(cavando.code()).isEqualTo("MINA_CHEFE_ATIVO");

		v = mina.golpear(user, 6, 10);
		assertThat(v.version()).isEqualTo(7);
		assertThat(v.chefeHp()).isEqualTo(75L);
		assertThat(v.profundidade()).isEqualTo(4);

		v = mina.golpear(user, 7, 25);
		assertThat(v.version()).isEqualTo(8);
		assertThat(v.chefeHp()).isZero();
		assertThat(v.chefeMaxHp()).isZero();
		assertThat(v.profundidade()).isEqualTo(5);
		assertThat(v.cristais()).isEqualTo(1L);
		assertThat(v.reliquias()).containsExactly("reliquia_5");
		assertThat(v.bonusPercentual()).isEqualTo(105);
		assertThat(v.poderPorClique()).isEqualTo(5L);

		ApiException semChefe = catchThrowableOfType(() -> mina.golpear(user, 8, 1), ApiException.class);
		assertThat(semChefe.status()).isEqualTo(409);
		assertThat(semChefe.code()).isEqualTo("MINA_SEM_CHEFE");

		v = mina.melhorar(user, 8, "forja");
		assertThat(v.version()).isEqualTo(9);
		assertThat(v.cristais()).isZero();
		assertThat(v.bonusPercentual()).isEqualTo(130);
		assertThat(v.poderPorClique()).isEqualTo(6L);
		assertThat(v.melhorias().get(3).proximoCusto()).isEqualTo(2L);

		ApiException semCristais = catchThrowableOfType(() -> mina.melhorar(user, 9, "forja"),
			ApiException.class);
		assertThat(semCristais.status()).isEqualTo(400);
		assertThat(semCristais.code()).isEqualTo("MINA_CRISTAIS_INSUFICIENTES");

		// Duende exige profundidade 5; na outra conta bloqueada.
		String outra = auth.authenticate(usuario("r8_bloq")).userId();
		seed(outra, 500, 0, 0, 1, 0, 0, 0);
		ApiException bloqueada = catchThrowableOfType(() -> mina.melhorar(outra, 1, "duende"),
			ApiException.class);
		assertThat(bloqueada.status()).isEqualTo(409);
		assertThat(bloqueada.code()).isEqualTo("MINA_MELHORIA_BLOQUEADA");
	}

	@Test
	void marcosPagamFaiscasComIdempotenciaEOrcamento() throws Exception {
		String user = auth.authenticate(usuario("r8_marco")).userId();
		var apertada = new ExperienciaEmissionService(jdbc, coins, clock,
			new EmissionLimits(5_000L, 40_000L, 2_000_000L, 10_000L));
		var minaLocal = new MinaIdleService(states, apertada, objectMapper, clock);

		ApiException cedo = catchThrowableOfType(() -> minaLocal.resgatar(user, 1, "profundidade_5"),
			ApiException.class);
		assertThat(cedo.status()).isEqualTo(409);
		assertThat(cedo.code()).isEqualTo("MINA_MARCO_NAO_ALCANCADO");

		int v = seed(user, 100, 0, 20, 5, 1, 0, 0);
		var primeiro = minaLocal.resgatar(user, v, "profundidade_5");
		assertThat(primeiro.amountMf()).isEqualTo(2_000L);
		assertThat(primeiro.alreadyGranted()).isFalse();
		assertThat(primeiro.mina().version()).isEqualTo(v + 1);
		assertThat(coins.balance(user)).isEqualTo(2_000L);
		assertThat(primeiro.mina().marcos().get(0).alcancado()).isTrue();
		assertThat(primeiro.mina().marcos().get(0).resgatado()).isTrue();

		var retry = minaLocal.resgatar(user, v, "profundidade_5");
		assertThat(retry.alreadyGranted()).isTrue();
		assertThat(retry.amountMf()).isEqualTo(2_000L);
		assertThat(retry.mina().version()).isEqualTo(v + 1);
		assertThat(coins.balance(user)).isEqualTo(2_000L);

		var segundo = minaLocal.resgatar(user, v + 1, "profundidade_10");
		assertThat(segundo.alreadyGranted()).isFalse();
		assertThat(coins.balance(user)).isEqualTo(5_000L);
		assertThat(segundo.mina().version()).isEqualTo(v + 2);

		ApiException esgotado = catchThrowableOfType(
			() -> minaLocal.resgatar(user, v + 2, "profundidade_20"), ApiException.class);
		assertThat(esgotado.status()).isEqualTo(429);
		assertThat(esgotado.code()).isEqualTo("EXPERIENCIA_ORCAMENTO_ESGOTADO");
		assertThat(coins.balance(user)).isEqualTo(5_000L);
		var depois = minaLocal.estado(user);
		assertThat(depois.version()).isEqualTo(v + 2);
		assertThat(depois.marcos().get(2).alcancado()).isTrue();
		assertThat(depois.marcos().get(2).resgatado()).isFalse();

		ApiException desconhecido = catchThrowableOfType(
			() -> minaLocal.resgatar(user, v + 2, "profundidade_999"), ApiException.class);
		assertThat(desconhecido.status()).isEqualTo(400);
		assertThat(desconhecido.code()).isEqualTo("MINA_MARCO_DESCONHECIDO");
	}

	@Test
	void concorrenciaOtimistaCobraUmaUnicaVez() throws Exception {
		String user = auth.authenticate(usuario("r8_conc")).userId();
		seed(user, 0, 0, 0, 1, 0, 0, 0);
		ExecutorService executor = Executors.newFixedThreadPool(2);
		CountDownLatch largada = new CountDownLatch(1);
		try {
			java.util.concurrent.Callable<Object> tarefa = () -> {
				largada.await(5, TimeUnit.SECONDS);
				try {
					return mina.minerar(user, 1, 5);
				}
				catch (ApiException erro) {
					return erro;
				}
			};
			Future<Object> a = executor.submit(tarefa);
			Future<Object> b = executor.submit(tarefa);
			largada.countDown();
			Object ra = a.get(10, TimeUnit.SECONDS);
			Object rb = b.get(10, TimeUnit.SECONDS);
			long sucessos = java.util.stream.Stream.of(ra, rb).filter(r -> r instanceof MinaView).count();
			long conflitos = java.util.stream.Stream.of(ra, rb)
				.filter(r -> r instanceof ApiException erro && erro.status() == 409
					&& "EXPERIENCIA_ESTADO_CONFLITO".equals(erro.code()))
				.count();
			assertThat(sucessos).isEqualTo(1);
			assertThat(conflitos).isEqualTo(1);
		}
		finally {
			executor.shutdownNow();
		}
		var finalView = mina.estado(user);
		assertThat(finalView.version()).isEqualTo(2);
		assertThat(finalView.minerio()).isEqualTo(5L);
	}

	@Test
	void requisicoesInvalidasEAuthNosEndpoints() throws Exception {
		mockMvc.perform(get("/experiencias/mina")).andExpect(status().isUnauthorized());
		for (String path : new String[] { "/minerar", "/golpear", "/melhorar", "/escavar", "/resgatar" }) {
			mockMvc.perform(post("/experiencias/mina" + path)).andExpect(status().isUnauthorized());
		}
		var session = auth.authenticate(usuario("r8_http"));
		String token = session.token();
		mockMvc.perform(post("/experiencias/mina/minerar").header("X-Session-Token", token))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MINA_REQUISICAO_INVALIDA"));
		mockMvc.perform(post("/experiencias/mina/minerar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 0, "cliques", 1))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(1))
			.andExpect(jsonPath("$.minerio").value(1));
		mockMvc.perform(post("/experiencias/mina/minerar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 1, "cliques", 0))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MINA_CLIQUES_INVALIDOS"));
		mockMvc.perform(post("/experiencias/mina/minerar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 1, "cliques", 26))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MINA_CLIQUES_INVALIDOS"));
		mockMvc.perform(post("/experiencias/mina/melhorar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 1, "melhoriaId", "lanterna"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MINA_MELHORIA_DESCONHECIDA"));
		mockMvc.perform(post("/experiencias/mina/melhorar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 1, "melhoriaId", "picareta"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MINA_MINERIO_INSUFICIENTE"));
		mockMvc.perform(post("/experiencias/mina/escavar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 1))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MINA_MINERIO_INSUFICIENTE"));
		mockMvc.perform(post("/experiencias/mina/golpear").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 1, "cliques", 1))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("MINA_SEM_CHEFE"));
		mockMvc.perform(post("/experiencias/mina/resgatar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 1, "marcoId", "profundidade_5"))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("MINA_MARCO_NAO_ALCANCADO"));
		mockMvc.perform(post("/experiencias/mina/resgatar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 1, "marcoId", "x"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MINA_MARCO_DESCONHECIDO"));
	}

	static final class MutableClock extends Clock {
		private final AtomicReference<Instant> instant;
		private final ZoneId zone;

		MutableClock(Instant inicio) {
			this(new AtomicReference<>(inicio), ZoneOffset.UTC);
		}

		private MutableClock(AtomicReference<Instant> instant, ZoneId zone) {
			this.instant = instant;
			this.zone = zone;
		}

		void set(Instant novo) {
			instant.set(novo);
		}

		void advance(Duration duracao) {
			instant.updateAndGet(valor -> valor.plus(duracao));
		}

		@Override
		public ZoneId getZone() {
			return zone;
		}

		@Override
		public Clock withZone(ZoneId novaZona) {
			return new MutableClock(instant, novaZona);
		}

		@Override
		public Instant instant() {
			return instant.get();
		}
	}
}

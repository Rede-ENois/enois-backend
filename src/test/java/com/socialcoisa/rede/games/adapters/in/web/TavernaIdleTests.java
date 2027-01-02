package com.socialcoisa.rede.games.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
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
import com.socialcoisa.rede.games.application.TavernaIdleService;
import com.socialcoisa.rede.games.domain.ExperienciaPersistente;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TavernaIdleTests.ClockConfig.class)
class TavernaIdleTests {

	private static final Instant INICIO = Instant.parse("2027-01-10T15:00:00Z");

	@TestConfiguration
	static class ClockConfig {
		@Bean
		@Primary
		MutableClock tavernaTestClock() {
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
	private TavernaIdleService taverna;
	@Autowired
	private MutableClock clock;

	private TestAuthHelper auth;

	@BeforeEach
	void setUp() {
		auth = new TestAuthHelper(mockMvc, objectMapper);
		clock.set(INICIO);
		jdbc.update("delete from experiencia_persistent_states where game = 'taverna'");
		jdbc.update("delete from experiencia_emissions where game = 'taverna'");
	}

	private String usuario(String prefixo) {
		return prefixo + "_" + UUID.randomUUID().toString().substring(0, 8);
	}

	private String json(Object value) throws Exception {
		return objectMapper.writeValueAsString(value);
	}

	@Test
	void estadoInicialProgressoOfflineComTetoEPrimeirosPassos() throws Exception {
		String nome = usuario("r6_estado");
		var session = auth.authenticate(nome);
		String user = session.userId();

		mockMvc.perform(get("/experiencias/taverna")).andExpect(status().isUnauthorized());
		mockMvc.perform(get("/experiencias/taverna").header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("taverna"))
			.andExpect(jsonPath("$.version").value(1))
			.andExpect(jsonPath("$.moedas").value(0))
			.andExpect(jsonPath("$.moedasPorHora").value(60))
			.andExpect(jsonPath("$.reputacaoPorHora").value(12))
			.andExpect(jsonPath("$.dia").value("2027-01-10"))
			.andExpect(jsonPath("$.producaoLimitadaOffline").value(false))
			.andExpect(jsonPath("$.ultimaSincronizacao").value(INICIO.toEpochMilli()))
			.andExpect(jsonPath("$.melhorias.length()").value(3))
			.andExpect(jsonPath("$.melhorias[0].id").value("mesas"))
			.andExpect(jsonPath("$.melhorias[0].nivel").value(1))
			.andExpect(jsonPath("$.melhorias[0].proximoCusto").value(15))
			.andExpect(jsonPath("$.melhorias[1].id").value("cozinha"))
			.andExpect(jsonPath("$.melhorias[1].nivel").value(0))
			.andExpect(jsonPath("$.melhorias[2].id").value("adega"))
			.andExpect(jsonPath("$.funcionarios.length()").value(3))
			.andExpect(jsonPath("$.funcionarios[0].contratado").value(false))
			.andExpect(jsonPath("$.funcionarios[1].requisitoMelhoria").value("cozinha"))
			.andExpect(jsonPath("$.funcionarios[1].requisitoNivel").value(2))
			.andExpect(jsonPath("$.funcionarios[2].requisitoNivel").value(3))
			.andExpect(jsonPath("$.receitas.length()").value(3))
			.andExpect(jsonPath("$.receitas[0].desbloqueada").value(false))
			.andExpect(jsonPath("$.objetivos.length()").value(3))
			.andExpect(jsonPath("$.objetivos[0].id").value("melhorias"))
			.andExpect(jsonPath("$.objetivos[0].alvo").value(2))
			.andExpect(jsonPath("$.objetivos[0].recompensaMf").value(2000))
			.andExpect(jsonPath("$.objetivos[1].alvo").value(300))
			.andExpect(jsonPath("$.objetivos[2].recompensaMf").value(1000));

		// A primeira leitura cria o estado no servidor; depois projeta o tick sem gravar.
		Integer linhas = jdbc.queryForObject(
			"select count(*) from experiencia_persistent_states where user_id = ? and game = 'taverna'",
			Integer.class, user);
		assertThat(linhas).isEqualTo(1);
		clock.advance(Duration.ofMinutes(10));
		session = auth.authenticate(nome);
		mockMvc.perform(get("/experiencias/taverna").header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(1))
			.andExpect(jsonPath("$.moedas").value(10));

		// 20 h offline acumulam so 8 h (teto de producao offline).
		clock.advance(Duration.ofHours(20));
		session = auth.authenticate(nome);
		mockMvc.perform(get("/experiencias/taverna").header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(1))
			.andExpect(jsonPath("$.moedas").value(480))
			.andExpect(jsonPath("$.producaoLimitadaOffline").value(true));

		// Acao materializa o tick e grava com concorrencia otimista.
		clock.set(INICIO.plus(Duration.ofHours(20)));
		String melhorarMesas = json(java.util.Map.of("expectedVersion", 1, "melhoriaId", "mesas"));
		mockMvc.perform(post("/experiencias/taverna/melhorar").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(melhorarMesas))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(2))
			.andExpect(jsonPath("$.moedas").value(465))
			.andExpect(jsonPath("$.moedasPorHora").value(120))
			.andExpect(jsonPath("$.melhorias[0].nivel").value(2))
			.andExpect(jsonPath("$.melhorias[0].proximoCusto").value(24))
			.andExpect(jsonPath("$.objetivos[0].progresso").value(1))
			.andExpect(jsonPath("$.ultimaSincronizacao").value(clock.millis()));

		// Versao velha conflita.
		mockMvc.perform(post("/experiencias/taverna/melhorar").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(melhorarMesas))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ESTADO_CONFLITO"));

		mockMvc.perform(post("/experiencias/taverna/melhorar").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 2, "melhoriaId", "mesas"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(3))
			.andExpect(jsonPath("$.moedas").value(441))
			.andExpect(jsonPath("$.melhorias[0].nivel").value(3))
			.andExpect(jsonPath("$.moedasPorHora").value(180))
			.andExpect(jsonPath("$.objetivos[0].concluido").value(true));

		mockMvc.perform(post("/experiencias/taverna/melhorar").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 3, "melhoriaId", "cozinha"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(4))
			.andExpect(jsonPath("$.moedas").value(401))
			.andExpect(jsonPath("$.melhorias[1].nivel").value(1))
			.andExpect(jsonPath("$.moedasPorHora").value(236))
			.andExpect(jsonPath("$.receitas[0].desbloqueada").value(true))
			.andExpect(jsonPath("$.receitas[1].desbloqueada").value(false));

		// Objetivo concluido paga 2 faiscas pelo ledger oficial; retry e idempotente.
		String resgatar = json(java.util.Map.of("expectedVersion", 4, "objetivoId", "melhorias"));
		mockMvc.perform(post("/experiencias/taverna/resgatar").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(resgatar))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.amountMf").value(2000))
			.andExpect(jsonPath("$.alreadyGranted").value(false))
			.andExpect(jsonPath("$.taverna.version").value(5))
			.andExpect(jsonPath("$.taverna.objetivos[0].resgatado").value(true));
		assertThat(coins.balance(user)).isEqualTo(2_000L);

		mockMvc.perform(post("/experiencias/taverna/resgatar").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON).content(resgatar))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.amountMf").value(2000))
			.andExpect(jsonPath("$.alreadyGranted").value(true))
			.andExpect(jsonPath("$.taverna.version").value(5));
		assertThat(coins.balance(user)).isEqualTo(2_000L);

		// Virada do dia reseta objetivos e contadores sem perder o estado salvo.
		clock.advance(Duration.ofHours(24));
		session = auth.authenticate(nome);
		mockMvc.perform(get("/experiencias/taverna").header("X-Session-Token", session.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(5))
			.andExpect(jsonPath("$.dia").value("2027-01-12"))
			.andExpect(jsonPath("$.moedas").value(2289))
			.andExpect(jsonPath("$.producaoLimitadaOffline").value(true))
			.andExpect(jsonPath("$.objetivos[0].progresso").value(0))
			.andExpect(jsonPath("$.objetivos[0].concluido").value(false))
			.andExpect(jsonPath("$.objetivos[0].resgatado").value(false));
	}

	@Test
	void funcionariosEReceitasMudamProducaoEReputacao() throws Exception {
		var session = auth.authenticate(usuario("r6_func"));
		String user = session.userId();
		assertThat(taverna.estado(user).version()).isEqualTo(1);
		clock.advance(Duration.ofHours(8));
		var v = taverna.melhorar(user, 1, "mesas");
		assertThat(v.version()).isEqualTo(2);
		assertThat(v.moedas()).isEqualTo(465L);
		assertThat(v.moedasPorHora()).isEqualTo(120L);

		ApiException bardoBloqueado = catchThrowableOfType(
			() -> taverna.contratar(user, 2, "bardo"), ApiException.class);
		assertThat(bardoBloqueado.status()).isEqualTo(409);
		assertThat(bardoBloqueado.code()).isEqualTo("TAVERNA_FUNCIONARIO_BLOQUEADO");
		ApiException cozinheiraBloqueada = catchThrowableOfType(
			() -> taverna.contratar(user, 2, "cozinheira"), ApiException.class);
		assertThat(cozinheiraBloqueada.code()).isEqualTo("TAVERNA_FUNCIONARIO_BLOQUEADO");

		v = taverna.contratar(user, 2, "criado");
		assertThat(v.version()).isEqualTo(3);
		assertThat(v.moedas()).isEqualTo(345L);
		assertThat(v.moedasPorHora()).isEqualTo(138L);
		assertThat(v.funcionarios().get(0).contratado()).isTrue();

		ApiException repetido = catchThrowableOfType(
			() -> taverna.contratar(user, 3, "criado"), ApiException.class);
		assertThat(repetido.status()).isEqualTo(409);
		assertThat(repetido.code()).isEqualTo("TAVERNA_FUNCIONARIO_CONTRATADO");
		ApiException desconhecido = catchThrowableOfType(
			() -> taverna.contratar(user, 3, "dragao"), ApiException.class);
		assertThat(desconhecido.status()).isEqualTo(400);
		assertThat(desconhecido.code()).isEqualTo("TAVERNA_FUNCIONARIO_DESCONHECIDO");

		clock.advance(Duration.ofHours(2));
		v = taverna.melhorar(user, 3, "cozinha");
		assertThat(v.version()).isEqualTo(4);
		assertThat(v.moedas()).isEqualTo(581L);
		assertThat(v.moedasPorHora()).isEqualTo(198L);
		assertThat(v.receitas().get(0).desbloqueada()).isTrue();

		v = taverna.melhorar(user, 4, "cozinha");
		assertThat(v.version()).isEqualTo(5);
		assertThat(v.moedas()).isEqualTo(513L);
		assertThat(v.moedasPorHora()).isEqualTo(252L);

		v = taverna.contratar(user, 5, "cozinheira");
		assertThat(v.version()).isEqualTo(6);
		assertThat(v.moedas()).isEqualTo(253L);
		assertThat(v.moedasPorHora()).isEqualTo(304L);

		v = taverna.melhorar(user, 6, "mesas");
		assertThat(v.version()).isEqualTo(7);
		assertThat(v.moedas()).isEqualTo(229L);
		assertThat(v.moedasPorHora()).isEqualTo(391L);

		ApiException semMoedas = catchThrowableOfType(
			() -> taverna.contratar(user, 7, "bardo"), ApiException.class);
		assertThat(semMoedas.status()).isEqualTo(400);
		assertThat(semMoedas.code()).isEqualTo("TAVERNA_MOEDAS_INSUFICIENTES");

		clock.advance(Duration.ofHours(2));
		v = taverna.contratar(user, 7, "bardo");
		assertThat(v.version()).isEqualTo(8);
		assertThat(v.moedas()).isEqualTo(411L);
		assertThat(v.moedasPorHora()).isEqualTo(418L);
		assertThat(v.reputacaoPorHora()).isEqualTo(18L);

		v = taverna.melhorar(user, 8, "cozinha");
		assertThat(v.version()).isEqualTo(9);
		assertThat(v.moedas()).isEqualTo(295L);
		assertThat(v.moedasPorHora()).isEqualTo(504L);
		assertThat(v.receitas().get(0).desbloqueada()).isTrue();
		assertThat(v.receitas().get(1).desbloqueada()).isTrue();
		assertThat(v.receitas().get(2).desbloqueada()).isFalse();

		// Nivel maximo nao aceita mais melhoria.
		String outro = auth.authenticate(usuario("r6_max")).userId();
		ObjectNode seed = objectMapper.createObjectNode();
		seed.put("schema", 1);
		seed.put("moedas", 1_000);
		seed.put("reputacao", 0);
		ObjectNode melhorias = seed.putObject("melhorias");
		melhorias.put("mesas", 25);
		melhorias.put("cozinha", 0);
		melhorias.put("adega", 0);
		seed.putArray("funcionarios");
		seed.put("lastTickAt", clock.millis());
		seed.put("restoProducao", 0);
		seed.put("restoReputacao", 0);
		seed.put("dia", LocalDate.now(clock.withZone(TavernaIdleService.ZONE)).toString());
		seed.put("melhoriasDia", 0);
		seed.put("moedasDia", 0);
		seed.put("reputacaoDia", 0);
		seed.putArray("resgates");
		states.save(outro, ExperienciaPersistente.TAVERNA, 0, seed);
		ApiException maxima = catchThrowableOfType(
			() -> taverna.melhorar(outro, 1, "mesas"), ApiException.class);
		assertThat(maxima.status()).isEqualTo(409);
		assertThat(maxima.code()).isEqualTo("TAVERNA_MELHORIA_MAXIMA");
		assertThat(taverna.estado(outro).melhorias().get(0).proximoCusto()).isNull();
	}

	@Test
	void orcamentoDeEmissaoBloqueiaResgateSemPerderObjetivo() throws Exception {
		var session = auth.authenticate(usuario("r6_orc"));
		String user = session.userId();
		var emissionApertada = new ExperienciaEmissionService(jdbc, coins, clock,
			new EmissionLimits(3_000L, 40_000L, 2_000_000L, 10_000L));
		var tavernaLocal = new TavernaIdleService(states, emissionApertada, objectMapper, clock);

		assertThat(tavernaLocal.estado(user).version()).isEqualTo(1);
		clock.advance(Duration.ofHours(8));
		tavernaLocal.melhorar(user, 1, "mesas");
		tavernaLocal.melhorar(user, 2, "mesas");
		tavernaLocal.melhorar(user, 3, "cozinha");
		var estado = tavernaLocal.estado(user);
		assertThat(estado.version()).isEqualTo(4);
		assertThat(estado.objetivos()).allMatch(o -> o.concluido() && !o.resgatado());

		var primeiro = tavernaLocal.resgatar(user, 4, "melhorias");
		assertThat(primeiro.amountMf()).isEqualTo(2_000L);
		assertThat(primeiro.alreadyGranted()).isFalse();
		assertThat(coins.balance(user)).isEqualTo(2_000L);

		// 2 + 2 faiscas passariam do teto diario de 3 faiscas: nada e gravado nem creditado.
		ApiException esgotado = catchThrowableOfType(
			() -> tavernaLocal.resgatar(user, 5, "moedas"), ApiException.class);
		assertThat(esgotado.status()).isEqualTo(429);
		assertThat(esgotado.code()).isEqualTo("EXPERIENCIA_ORCAMENTO_ESGOTADO");
		assertThat(coins.balance(user)).isEqualTo(2_000L);
		var aposBloqueio = tavernaLocal.estado(user);
		assertThat(aposBloqueio.version()).isEqualTo(5);
		assertThat(aposBloqueio.objetivos().get(1).resgatado()).isFalse();

		// 1 faisca ainda cabe exatamente no teto.
		var ultimo = tavernaLocal.resgatar(user, 5, "reputacao");
		assertThat(ultimo.amountMf()).isEqualTo(1_000L);
		assertThat(coins.balance(user)).isEqualTo(3_000L);
		assertThat(tavernaLocal.estado(user).version()).isEqualTo(6);
	}

	@Test
	void requisicoesInvalidasEAuthNosEndpoints() throws Exception {
		mockMvc.perform(post("/experiencias/taverna/melhorar")).andExpect(status().isUnauthorized());
		mockMvc.perform(post("/experiencias/taverna/contratar")).andExpect(status().isUnauthorized());
		mockMvc.perform(post("/experiencias/taverna/resgatar")).andExpect(status().isUnauthorized());

		var session = auth.authenticate(usuario("r6_http"));
		String token = session.token();
		mockMvc.perform(post("/experiencias/taverna/melhorar").header("X-Session-Token", token))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("TAVERNA_REQUISICAO_INVALIDA"));
		mockMvc.perform(post("/experiencias/taverna/melhorar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", -1, "melhoriaId", "mesas"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("TAVERNA_REQUISICAO_INVALIDA"));
		mockMvc.perform(post("/experiencias/taverna/melhorar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 0, "melhoriaId", "torre"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("TAVERNA_MELHORIA_DESCONHECIDA"));
		mockMvc.perform(post("/experiencias/taverna/melhorar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 1, "melhoriaId", "mesas"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("TAVERNA_MOEDAS_INSUFICIENTES"));
		mockMvc.perform(post("/experiencias/taverna/contratar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 0, "funcionarioId", "dragao"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("TAVERNA_FUNCIONARIO_DESCONHECIDO"));
		mockMvc.perform(post("/experiencias/taverna/resgatar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 0, "objetivoId", "sonhar"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("TAVERNA_OBJETIVO_DESCONHECIDO"));
		mockMvc.perform(post("/experiencias/taverna/resgatar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 0, "objetivoId", "melhorias"))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("TAVERNA_OBJETIVO_INCOMPLETO"));
		mockMvc.perform(post("/experiencias/taverna/melhorar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":0}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("TAVERNA_MELHORIA_DESCONHECIDA"));
	}

	@Test
	void concorrenciaOtimistaCobraUmaUnicaVez() throws Exception {
		String user = auth.authenticate(usuario("r6_conc")).userId();
		ObjectNode seed = objectMapper.createObjectNode();
		seed.put("schema", 1);
		seed.put("moedas", 1_000);
		seed.put("reputacao", 0);
		ObjectNode melhorias = seed.putObject("melhorias");
		melhorias.put("mesas", 1);
		melhorias.put("cozinha", 0);
		melhorias.put("adega", 0);
		seed.putArray("funcionarios");
		seed.put("lastTickAt", clock.millis());
		seed.put("restoProducao", 0);
		seed.put("restoReputacao", 0);
		seed.put("dia", LocalDate.now(clock.withZone(TavernaIdleService.ZONE)).toString());
		seed.put("melhoriasDia", 0);
		seed.put("moedasDia", 0);
		seed.put("reputacaoDia", 0);
		seed.putArray("resgates");
		states.save(user, ExperienciaPersistente.TAVERNA, 0, seed);

		ExecutorService executor = Executors.newFixedThreadPool(2);
		CountDownLatch largada = new CountDownLatch(1);
		try {
			java.util.concurrent.Callable<Object> tarefa = () -> {
				largada.await(5, TimeUnit.SECONDS);
				try {
					return taverna.melhorar(user, 1, "mesas");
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
			long sucessos = java.util.stream.Stream.of(ra, rb)
				.filter(r -> r instanceof TavernaIdleService.TavernaView)
				.count();
			long conflitos = java.util.stream.Stream.of(ra, rb)
				.filter(r -> r instanceof ApiException erro
					&& erro.status() == 409 && "EXPERIENCIA_ESTADO_CONFLITO".equals(erro.code()))
				.count();
			assertThat(sucessos).isEqualTo(1);
			assertThat(conflitos).isEqualTo(1);
		}
		finally {
			executor.shutdownNow();
		}
		var finalView = taverna.estado(user);
		assertThat(finalView.version()).isEqualTo(2);
		assertThat(finalView.moedas()).isEqualTo(985L);
		assertThat(finalView.melhorias().get(0).nivel()).isEqualTo(2);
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

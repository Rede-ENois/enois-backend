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
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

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
import com.socialcoisa.rede.games.application.FortalezaCatalogo;
import com.socialcoisa.rede.games.application.FortalezaCatalogo.Celula;
import com.socialcoisa.rede.games.application.FortalezaService;
import com.socialcoisa.rede.games.application.FortalezaService.FortalezaView;
import com.socialcoisa.rede.games.application.FortalezaService.OndaResultado;
import com.socialcoisa.rede.games.application.FortalezaService.ResgateResult;
import com.socialcoisa.rede.games.application.FortalezaService.TorreView;
import com.socialcoisa.rede.games.domain.ExperienciaPersistente;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@SpringBootTest
@AutoConfigureMockMvc
@Import(FortalezaTests.ClockConfig.class)
class FortalezaTests {

	private static final Instant INICIO = Instant.parse("2027-01-10T15:00:00Z");

	@TestConfiguration
	static class ClockConfig {
		@Bean
		@Primary
		MutableClock fortalezaTestClock() {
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
	private FortalezaService fortaleza;
	@Autowired
	private MutableClock clock;

	private TestAuthHelper auth;

	@BeforeEach
	void setUp() {
		auth = new TestAuthHelper(mockMvc, objectMapper);
		clock.set(INICIO);
		jdbc.update("delete from experiencia_persistent_states where game = 'fortaleza'");
		jdbc.update("delete from experiencia_emissions where game = 'fortaleza'");
		jdbc.update("delete from experiencia_emission_locks where game = 'fortaleza'");
		jdbc.update("delete from experiencia_fortaleza_scores");
	}

	private String usuario(String prefixo) {
		return prefixo + "_" + UUID.randomUUID().toString().substring(0, 8);
	}

	private String json(Object value) throws Exception {
		return objectMapper.writeValueAsString(value);
	}

	private int seed(String userId, Consumer<ObjectNode> custom) {
		int atual = states.get(userId, ExperienciaPersistente.FORTALEZA).version();
		ObjectNode node = objectMapper.createObjectNode();
		node.put("schema", 1);
		node.put("rngEstado", 2472L);
		node.put("melhorOnda", 0);
		node.putArray("vitorias");
		node.putArray("conquistasResgatadas");
		node.put("desafioDia", "2027-01-10");
		node.put("desafioEntradaPaga", false);
		node.put("desafioVenceu", false);
		node.put("desafioResgatado", false);
		node.putNull("ultimoResultado");
		node.putNull("partida");
		custom.accept(node);
		return states.save(userId, ExperienciaPersistente.FORTALEZA, atual, node).version();
	}

	private static ObjectNode partida(ObjectNode root, String mapa, String dificuldade, String modo,
			long seed, int vida, int vidaMax, long ouro, int onda, int ondasTotais, boolean entradaPaga) {
		ObjectNode p = root.putObject("partida");
		p.put("mapa", mapa);
		p.put("dificuldade", dificuldade);
		p.put("modo", modo);
		p.put("seed", seed);
		p.put("vida", vida);
		p.put("vidaMax", vidaMax);
		p.put("ouro", ouro);
		p.put("onda", onda);
		p.put("ondasTotais", ondasTotais);
		p.put("pontuacao", 0L);
		p.put("proximoIdTorre", 100);
		p.put("entradaPaga", entradaPaga);
		p.putArray("torres");
		return p;
	}

	private static void torre(ObjectNode partidaNode, int id, String tipo, int x, int y, int nivel,
			String espec) {
		ArrayNode torres = (ArrayNode) partidaNode.path("torres");
		ObjectNode t = torres.addObject();
		t.put("id", id);
		t.put("tipo", tipo);
		t.put("x", x);
		t.put("y", y);
		t.put("nivel", nivel);
		if (espec == null) {
			t.putNull("especializacao");
		}
		else {
			t.put("especializacao", espec);
		}
	}

	private static ObjectNode partidaComTorresFortes(ObjectNode root, String mapa, String dificuldade,
			int onda, int ondasTotais, int vida, long seed) {
		ObjectNode p = partida(root, mapa, dificuldade, "campanha", seed, vida, vida, 300L, onda,
			ondasTotais, false);
		if ("vau_do_rio".equals(mapa)) {
			torre(p, 1, "arqueira", 2, 2, 3, "arqueira_precisa");
			torre(p, 2, "morteiro", 2, 4, 3, "morteiro_metralha");
			torre(p, 3, "gelo", 4, 4, 3, "gelo_permafrost");
			torre(p, 4, "estandarte", 4, 3, 3, "estandarte_guerra");
		}
		else {
			torre(p, 1, "arqueira", 1, 1, 3, "arqueira_precisa");
			torre(p, 2, "morteiro", 3, 1, 3, "morteiro_metralha");
			torre(p, 3, "estandarte", 2, 1, 3, "estandarte_guerra");
			torre(p, 4, "gelo", 4, 3, 3, "gelo_permafrost");
			torre(p, 5, "arqueira", 5, 5, 3, "arqueira_precisa");
		}
		return p;
	}

	@Test
	void estadoPartidaTorresMelhoriaEspecializacaoEVenda() throws Exception {
		mockMvc.perform(get("/experiencias/fortaleza")).andExpect(status().isUnauthorized());
		for (String path : new String[] { "/partida", "/desafio/iniciar", "/onda/iniciar", "/torre",
				"/torre/melhorar", "/torre/especializar", "/torre/vender", "/abandonar", "/conquista/resgatar",
				"/desafio/resgatar" }) {
			mockMvc.perform(post("/experiencias/fortaleza" + path)).andExpect(status().isUnauthorized());
		}
		for (var mapa : FortalezaCatalogo.mapas()) {
			assertThat(mapa.caminho()).isNotEmpty();
			Celula anterior = null;
			for (Celula celula : mapa.caminho()) {
				assertThat(celula.x()).isBetween(0, FortalezaCatalogo.COLUNAS - 1);
				assertThat(celula.y()).isBetween(0, FortalezaCatalogo.LINHAS - 1);
				if (anterior != null) {
					assertThat(Math.abs(celula.x() - anterior.x()) + Math.abs(celula.y() - anterior.y()))
						.isEqualTo(1);
				}
				anterior = celula;
			}
		}

		var session = auth.authenticate(usuario("r13_http"));
		String token = session.token();
		mockMvc.perform(get("/experiencias/fortaleza").header("X-Session-Token", token))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("fortaleza"))
			.andExpect(jsonPath("$.version").value(1))
			.andExpect(jsonPath("$.situacao").value("ocioso"))
			.andExpect(jsonPath("$.partida").isEmpty())
			.andExpect(jsonPath("$.mapas.length()").value(3))
			.andExpect(jsonPath("$.mapas[0].id").value("vau_do_rio"))
			.andExpect(jsonPath("$.mapas[0].ondas").value(12))
			.andExpect(jsonPath("$.mapas[0].colunas").value(9))
			.andExpect(jsonPath("$.mapas[0].linhas").value(9))
			.andExpect(jsonPath("$.mapas[0].caminho[0].x").value(0))
			.andExpect(jsonPath("$.mapas[0].caminho[0].y").value(1))
			.andExpect(jsonPath("$.mapas[2].id").value("ultima_muralha"))
			.andExpect(jsonPath("$.conquistas.length()").value(5))
			.andExpect(jsonPath("$.conquistas[0].id").value("conquista_onda_10"))
			.andExpect(jsonPath("$.desafio.entradaMf").value(1000))
			.andExpect(jsonPath("$.desafio.premioMf").value(2000))
			.andExpect(jsonPath("$.desafio.ondas").value(8))
			.andExpect(jsonPath("$.desafio.dia").value("2027-01-10"))
			.andExpect(jsonPath("$.desafio.entradaPaga").value(false))
			.andExpect(jsonPath("$.melhorOnda").value(0));

		mockMvc.perform(post("/experiencias/fortaleza/partida").header("X-Session-Token", token))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("FORTALEZA_REQUISICAO_INVALIDA"));
		mockMvc.perform(post("/experiencias/fortaleza/partida").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 1, "mapa", "marte", "dificuldade", "normal"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("FORTALEZA_MAPA_DESCONHECIDO"));
		mockMvc.perform(post("/experiencias/fortaleza/partida").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 1, "mapa", "vau_do_rio", "dificuldade", "lunatico"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("FORTALEZA_DIFICULDADE_DESCONHECIDA"));
		mockMvc.perform(post("/experiencias/fortaleza/partida").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 1, "mapa", "vau_do_rio", "dificuldade", "normal"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(2))
			.andExpect(jsonPath("$.situacao").value("ativa"))
			.andExpect(jsonPath("$.partida.mapa").value("vau_do_rio"))
			.andExpect(jsonPath("$.partida.dificuldade").value("normal"))
			.andExpect(jsonPath("$.partida.modo").value("campanha"))
			.andExpect(jsonPath("$.partida.vida").value(20))
			.andExpect(jsonPath("$.partida.vidaMax").value(20))
			.andExpect(jsonPath("$.partida.ouro").value(120))
			.andExpect(jsonPath("$.partida.onda").value(0))
			.andExpect(jsonPath("$.partida.ondasTotais").value(12))
			.andExpect(jsonPath("$.partida.proximaOnda").value(1))
			.andExpect(jsonPath("$.partida.torres.length()").value(0));
		mockMvc.perform(post("/experiencias/fortaleza/partida").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 2, "mapa", "serpentina", "dificuldade", "facil"))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("FORTALEZA_PARTIDA_ATIVA"));

		mockMvc.perform(post("/experiencias/fortaleza/torre").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 2, "tipo", "arqueira", "x", 0, "y", 1))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("FORTALEZA_POSICAO_INVALIDA"));
		mockMvc.perform(post("/experiencias/fortaleza/torre").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 2, "tipo", "laser", "x", 1, "y", 2))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("FORTALEZA_TORRE_DESCONHECIDA"));
		mockMvc.perform(post("/experiencias/fortaleza/torre").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 2, "tipo", "arqueira", "x", 1, "y", 2))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(3))
			.andExpect(jsonPath("$.partida.ouro").value(70))
			.andExpect(jsonPath("$.partida.torres[0].id").value(1))
			.andExpect(jsonPath("$.partida.torres[0].tipo").value("arqueira"))
			.andExpect(jsonPath("$.partida.torres[0].nivel").value(1))
			.andExpect(jsonPath("$.partida.torres[0].dano").value(14))
			.andExpect(jsonPath("$.partida.torres[0].tipoDano").value("fisico"))
			.andExpect(jsonPath("$.partida.torres[0].custoMelhoria").value(45))
			.andExpect(jsonPath("$.partida.torres[0].custoEspecializacao").isEmpty())
			.andExpect(jsonPath("$.partida.torres[0].vendaValor").value(30));
		mockMvc.perform(post("/experiencias/fortaleza/torre").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 3, "tipo", "arqueira", "x", 1, "y", 2))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("FORTALEZA_POSICAO_INVALIDA"));
		mockMvc.perform(post("/experiencias/fortaleza/torre").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 3, "tipo", "morteiro", "x", 1, "y", 3))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("FORTALEZA_OURO_INSUFICIENTE"));
		mockMvc.perform(post("/experiencias/fortaleza/torre/melhorar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 3, "torreId", 1))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(4))
			.andExpect(jsonPath("$.partida.ouro").value(25))
			.andExpect(jsonPath("$.partida.torres[0].nivel").value(2))
			.andExpect(jsonPath("$.partida.torres[0].dano").value(19))
			.andExpect(jsonPath("$.partida.torres[0].custoMelhoria").value(70));
		mockMvc.perform(post("/experiencias/fortaleza/torre/melhorar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 4, "torreId", 1))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("FORTALEZA_OURO_INSUFICIENTE"));
		mockMvc.perform(post("/experiencias/fortaleza/torre/especializar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 4, "torreId", 1, "especializacao",
					"arqueira_precisa"))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("FORTALEZA_TORRE_SEM_NIVEL"));
		mockMvc.perform(post("/experiencias/fortaleza/torre/melhorar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 4, "torreId", 999))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("FORTALEZA_TORRE_NAO_ENCONTRADA"));
		mockMvc.perform(post("/experiencias/fortaleza/torre/vender").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 4, "torreId", 1))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(5))
			.andExpect(jsonPath("$.partida.ouro").value(82))
			.andExpect(jsonPath("$.partida.torres.length()").value(0));
		mockMvc.perform(post("/experiencias/fortaleza/abandonar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 5))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(6))
			.andExpect(jsonPath("$.situacao").value("ocioso"))
			.andExpect(jsonPath("$.partida").isEmpty());
		mockMvc.perform(post("/experiencias/fortaleza/abandonar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 6))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("FORTALEZA_SEM_PARTIDA"));

		// Especialização no nível máximo e venda com reembolso de 60% do investido.
		String user = auth.authenticate(usuario("r13_spec")).userId();
		int v = seed(user, node -> {
			ObjectNode p = partida(node, "vau_do_rio", "normal", "campanha", 99L, 20, 20, 300L, 0, 12, false);
			torre(p, 1, "arqueira", 1, 2, 3, null);
		});
		ApiException especInvalida = catchThrowableOfType(
			() -> fortaleza.especializarTorre(user, v, 1, "inexistente"), ApiException.class);
		assertThat(especInvalida.status()).isEqualTo(400);
		assertThat(especInvalida.code()).isEqualTo("FORTALEZA_ESPECIALIZACAO_DESCONHECIDA");
		FortalezaView espec = fortaleza.especializarTorre(user, v, 1, "arqueira_rajada");
		assertThat(espec.version()).isEqualTo(v + 1);
		assertThat(espec.partida().ouro()).isEqualTo(215L);
		TorreView torreEspec = espec.partida().torres().get(0);
		assertThat(torreEspec.especializacao()).isEqualTo("arqueira_rajada");
		assertThat(torreEspec.dano()).isEqualTo(20L);
		assertThat(torreEspec.cadenciaTicks()).isEqualTo(3);
		assertThat(torreEspec.alcance()).isEqualTo(27);
		ApiException jaEspec = catchThrowableOfType(
			() -> fortaleza.especializarTorre(user, v + 1, 1, "arqueira_precisa"), ApiException.class);
		assertThat(jaEspec.status()).isEqualTo(409);
		assertThat(jaEspec.code()).isEqualTo("FORTALEZA_TORRE_JA_ESPECIALIZADA");
		FortalezaView vendida = fortaleza.venderTorre(user, v + 1, 1);
		assertThat(vendida.partida().torres()).isEmpty();
		assertThat(vendida.partida().ouro()).isEqualTo(365L);
	}

	@Test
	void ondasSimulacaoVitoriaDerrotaERanking() throws Exception {
		String vencedor = auth.authenticate(usuario("r13_win")).userId();
		int vWin = seed(vencedor, node -> {
			ObjectNode p = partidaComTorresFortes(node, "vau_do_rio", "normal", 11, 12, 20, 12345L);
			p.put("pontuacao", 100L);
		});
		OndaResultado win = fortaleza.iniciarOnda(vencedor, vWin);
		assertThat(win.relatorio().onda()).isEqualTo(12);
		assertThat(win.relatorio().vitoria()).isTrue();
		assertThat(win.relatorio().derrota()).isFalse();
		assertThat(win.relatorio().ondaConcluida()).isTrue();
		assertThat(win.relatorio().abates()).isGreaterThanOrEqualTo(2);
		assertThat(win.relatorio().pontuacaoGanha()).isGreaterThan(0L);
		assertThat(win.relatorio().eventos()).extracting("ref").contains("chefe_capitao");
		assertThat(win.relatorio().eventos()).anyMatch(evento -> "abate".equals(evento.tipo())
				&& "chefe_capitao".equals(evento.ref()));
		assertThat(win.relatorio().eventos()).anyMatch(evento -> "invocacao".equals(evento.tipo())
				&& "batedor".equals(evento.ref()));
		assertThat(win.relatorio().invocacoes()).isGreaterThanOrEqualTo(1);
		assertThat(win.fortaleza().situacao()).isEqualTo("vitoria");
		assertThat(win.fortaleza().partida()).isNull();
		assertThat(win.fortaleza().ultimoResultado().vitoria()).isTrue();
		assertThat(win.fortaleza().ultimoResultado().recorde()).isTrue();
		assertThat(win.fortaleza().ultimoResultado().ondas()).isEqualTo(12);
		assertThat(win.fortaleza().ultimoResultado().modo()).isEqualTo("campanha");
		assertThat(win.fortaleza().melhorOnda()).isEqualTo(12);
		assertThat(win.fortaleza().conquistas()).filteredOn(c -> c.alcancada()).extracting("id")
			.contains("conquista_onda_10", "conquista_vitoria_vau");
		assertThat(win.fortaleza().conquistas()).filteredOn(c -> c.id().equals("conquista_vitoria_muralha"))
			.allMatch(c -> !c.alcancada());
		long pontuacaoVencedor = win.fortaleza().ultimoResultado().pontuacao();
		assertThat(pontuacaoVencedor).isGreaterThan(100L);

		String ranking = mockMvc.perform(get("/experiencias/fortaleza/ranking")
				.param("mapa", "vau_do_rio").param("dificuldade", "normal"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.mapa").value("vau_do_rio"))
			.andExpect(jsonPath("$.dificuldade").value("normal"))
			.andExpect(jsonPath("$.entries.length()").value(1))
			.andExpect(jsonPath("$.entries[0].rank").value(1))
			.andExpect(jsonPath("$.entries[0].pontuacao").value((int) pontuacaoVencedor))
			.andExpect(jsonPath("$.entries[0].ondas").value(12))
			.andExpect(jsonPath("$.entries[0].vitoria").value(true))
			.andReturn().getResponse().getContentAsString();
		assertThat(ranking).contains("entries");
		mockMvc.perform(get("/experiencias/fortaleza/ranking").param("mapa", "marte").param("dificuldade",
				"normal")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("FORTALEZA_MAPA_DESCONHECIDO"));
		mockMvc.perform(get("/experiencias/fortaleza/ranking").param("mapa", "vau_do_rio").param(
				"dificuldade", "lunatico")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("FORTALEZA_DIFICULDADE_DESCONHECIDA"));

		// Derrota com abates antes do vazamento: pontua, registra no ranking sem vitória.
		String derrotado = auth.authenticate(usuario("r13_lose")).userId();
		int vLose = seed(derrotado, node -> {
			ObjectNode p = partida(node, "vau_do_rio", "normal", "campanha", 12345L, 1, 20, 0L, 11, 12,
				false);
			torre(p, 1, "arqueira", 2, 2, 3, "arqueira_precisa");
		});
		OndaResultado lose = fortaleza.iniciarOnda(derrotado, vLose);
		assertThat(lose.relatorio().derrota()).isTrue();
		assertThat(lose.relatorio().vitoria()).isFalse();
		assertThat(lose.relatorio().vidaRestante()).isZero();
		assertThat(lose.relatorio().vazamentos()).isGreaterThanOrEqualTo(1);
		assertThat(lose.relatorio().abates()).isGreaterThanOrEqualTo(1);
		assertThat(lose.fortaleza().situacao()).isEqualTo("derrota");
		assertThat(lose.fortaleza().ultimoResultado().vitoria()).isFalse();
		assertThat(lose.fortaleza().ultimoResultado().recorde()).isTrue();
		assertThat(lose.fortaleza().ultimoResultado().ondas()).isEqualTo(11);
		assertThat(lose.fortaleza().melhorOnda()).isEqualTo(11);
		mockMvc.perform(get("/experiencias/fortaleza/ranking").param("mapa", "vau_do_rio").param(
				"dificuldade", "normal"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.entries.length()").value(2))
			.andExpect(jsonPath("$.entries[0].vitoria").value(true))
			.andExpect(jsonPath("$.entries[1].vitoria").value(false));

		// Onda intermediária limpa: continua ativa, avança a onda e soma ouro/pontuação.
		String avancando = auth.authenticate(usuario("r13_wave")).userId();
		int vWave = seed(avancando, node -> partidaComTorresFortes(node, "vau_do_rio", "normal", 0, 12, 20,
			555L));
		OndaResultado wave = fortaleza.iniciarOnda(avancando, vWave);
		assertThat(wave.relatorio().onda()).isEqualTo(1);
		assertThat(wave.relatorio().ondaConcluida()).isTrue();
		assertThat(wave.relatorio().vitoria()).isFalse();
		assertThat(wave.relatorio().derrota()).isFalse();
		assertThat(wave.relatorio().abates()).isGreaterThanOrEqualTo(1);
		assertThat(wave.relatorio().ouroGanho()).isGreaterThan(0L);
		assertThat(wave.fortaleza().situacao()).isEqualTo("ativa");
		assertThat(wave.fortaleza().partida().onda()).isEqualTo(1);
		assertThat(wave.fortaleza().partida().proximaOnda()).isEqualTo(2);
		assertThat(wave.fortaleza().partida().ouro()).isEqualTo(300 + wave.relatorio().ouroGanho());
		assertThat(wave.fortaleza().partida().pontuacao()).isEqualTo(wave.relatorio().pontuacaoGanha());
		assertThat(wave.fortaleza().melhorOnda()).isEqualTo(1);
	}

	@Test
	void conquistasEmissaoEOrcamento() throws Exception {
		String user = auth.authenticate(usuario("r13_emissao")).userId();
		int v = seed(user, node -> {
			node.put("melhorOnda", 10);
			ArrayNode vitorias = (ArrayNode) node.path("vitorias");
			vitorias.add("vau_do_rio:normal");
			vitorias.add("serpentina:dificil");
		});
		var primeiro = fortaleza.resgatarConquista(user, v, "conquista_onda_10");
		assertThat(primeiro.amountMf()).isEqualTo(1_000L);
		assertThat(primeiro.alreadyGranted()).isFalse();
		assertThat(primeiro.fortaleza().version()).isEqualTo(v + 1);
		assertThat(primeiro.fortaleza().conquistas().get(0).resgatada()).isTrue();
		assertThat(coins.balance(user)).isEqualTo(1_000L);
		var retry = fortaleza.resgatarConquista(user, v, "conquista_onda_10");
		assertThat(retry.alreadyGranted()).isTrue();
		assertThat(retry.fortaleza().version()).isEqualTo(v + 1);
		assertThat(coins.balance(user)).isEqualTo(1_000L);

		int versao = v + 1;
		for (String id : List.of("conquista_vitoria_vau", "conquista_vitoria_serpentina",
				"conquista_lenda")) {
			var resgate = fortaleza.resgatarConquista(user, versao, id);
			assertThat(resgate.alreadyGranted()).isFalse();
			versao = resgate.fortaleza().version();
		}
		assertThat(coins.balance(user)).isEqualTo(6_000L);
		int versaoFinal = versao;
		ApiException naoAlcancada = catchThrowableOfType(
			() -> fortaleza.resgatarConquista(user, versaoFinal, "conquista_vitoria_muralha"),
			ApiException.class);
		assertThat(naoAlcancada.status()).isEqualTo(409);
		assertThat(naoAlcancada.code()).isEqualTo("FORTALEZA_CONQUISTA_NAO_ALCANCADA");
		ApiException desconhecida = catchThrowableOfType(
			() -> fortaleza.resgatarConquista(user, versaoFinal, "conquista_x"), ApiException.class);
		assertThat(desconhecida.status()).isEqualTo(400);
		assertThat(desconhecida.code()).isEqualTo("FORTALEZA_CONQUISTA_DESCONHECIDA");

		// Orçamento apertado: 429 não marca a conquista nem credita.
		var apertado = new ExperienciaEmissionService(jdbc, coins, clock,
			new EmissionLimits(1_500L, 40_000L, 2_000_000L, 10_000L));
		var fortalezaLocal = new FortalezaService(states, apertado, coins, jdbc, objectMapper, clock);
		String outro = auth.authenticate(usuario("r13_orcamento")).userId();
		int vOutro = seed(outro, node -> {
			node.put("melhorOnda", 10);
			((ArrayNode) node.path("vitorias")).add("vau_do_rio:normal");
		});
		var ok = fortalezaLocal.resgatarConquista(outro, vOutro, "conquista_onda_10");
		assertThat(ok.amountMf()).isEqualTo(1_000L);
		assertThat(coins.balance(outro)).isEqualTo(1_000L);
		ApiException esgotado = catchThrowableOfType(
			() -> fortalezaLocal.resgatarConquista(outro, vOutro + 1, "conquista_vitoria_vau"),
			ApiException.class);
		assertThat(esgotado.status()).isEqualTo(429);
		assertThat(esgotado.code()).isEqualTo("EXPERIENCIA_ORCAMENTO_ESGOTADO");
		assertThat(coins.balance(outro)).isEqualTo(1_000L);
		FortalezaView depois = fortalezaLocal.estado(outro);
		assertThat(depois.version()).isEqualTo(vOutro + 1);
		assertThat(depois.conquistas().stream().filter(c -> c.id().equals("conquista_vitoria_vau")).findFirst()
			.orElseThrow().resgatada()).isFalse();
	}

	@Test
	void desafioDiarioEntradaOpcionalRiscoEPremio() throws Exception {
		var session = auth.authenticate(usuario("r13_desafio"));
		String user = session.userId();
		coins.reward(user, 5_000L, "seed:fortaleza:desafio:" + user, "Saldo de teste");
		int v = fortaleza.estado(user).version();
		assertThat(fortaleza.estado(user).desafio().entradaMf()).isEqualTo(1_000L);
		assertThat(fortaleza.estado(user).desafio().premioMf()).isEqualTo(2_000L);

		ApiException entradaInvalida = catchThrowableOfType(
			() -> fortaleza.iniciarDesafio(user, v, 2, false), ApiException.class);
		assertThat(entradaInvalida.status()).isEqualTo(400);
		assertThat(entradaInvalida.code()).isEqualTo("FORTALEZA_ENTRADA_INVALIDA");
		ApiException semConfirmar = catchThrowableOfType(
			() -> fortaleza.iniciarDesafio(user, v, 1, false), ApiException.class);
		assertThat(semConfirmar.status()).isEqualTo(400);
		assertThat(semConfirmar.code()).isEqualTo("FORTALEZA_ENTRADA_NAO_CONFIRMADA");
		assertThat(coins.balance(user)).isEqualTo(5_000L);

		// Entrada 0: treino grátis, sem prêmio.
		FortalezaView treino = fortaleza.iniciarDesafio(user, v, 0, false);
		assertThat(treino.version()).isEqualTo(v + 1);
		assertThat(treino.partida().modo()).isEqualTo("desafio");
		assertThat(treino.partida().mapa()).isEqualTo("serpentina");
		assertThat(treino.partida().dificuldade()).isEqualTo("normal");
		assertThat(treino.partida().ondasTotais()).isEqualTo(8);
		assertThat(treino.partida().vida()).isEqualTo(20);
		assertThat(treino.partida().ouro()).isEqualTo(180L);
		assertThat(treino.partida().entradaPaga()).isFalse();
		assertThat(treino.desafio().entradaPaga()).isFalse();
		assertThat(coins.balance(user)).isEqualTo(5_000L);
		fortaleza.abandonar(user, treino.version());
		ApiException semEntrada = catchThrowableOfType(
			() -> fortaleza.resgatarDesafio(user, v + 2), ApiException.class);
		assertThat(semEntrada.status()).isEqualTo(409);
		assertThat(semEntrada.code()).isEqualTo("FORTALEZA_DESAFIO_SEM_ENTRADA");

		// Saldo insuficiente para a entrada.
		String pobre = auth.authenticate(usuario("r13_desafio_pobre")).userId();
		coins.reward(pobre, 500L, "seed:fortaleza:pobre:" + pobre, "Saldo curto");
		int vPobre = fortaleza.estado(pobre).version();
		ApiException semFaiscas = catchThrowableOfType(
			() -> fortaleza.iniciarDesafio(pobre, vPobre, 1, true), ApiException.class);
		assertThat(semFaiscas.status()).isEqualTo(400);
		assertThat(semFaiscas.code()).isEqualTo("FORTALEZA_FAISCAS_INSUFICIENTES");
		assertThat(coins.balance(pobre)).isEqualTo(500L);

		// Entrada paga confirmada: 1 faísca sai pelo ledger e fica registrada no estado/dia.
		FortalezaView pago = fortaleza.iniciarDesafio(user, v + 2, 1, true);
		assertThat(pago.partida().entradaPaga()).isTrue();
		assertThat(pago.desafio().entradaPaga()).isTrue();
		assertThat(coins.balance(user)).isEqualTo(4_000L);
		String refEntrada = "experiencias:fortaleza:desafio:2027-01-10:entrada:" + user;
		assertThat(coins.lossOf(user, refEntrada)).isEqualTo(1_000L);
		FortalezaView abandonado = fortaleza.abandonar(user, pago.version());
		assertThat(abandonado.partida()).isNull();
		assertThat(abandonado.desafio().entradaPaga()).isTrue();
		assertThat(abandonado.desafio().venceu()).isFalse();
		assertThat(coins.balance(user)).isEqualTo(4_000L);
		ApiException naoVencido = catchThrowableOfType(
			() -> fortaleza.resgatarDesafio(user, abandonado.version()), ApiException.class);
		assertThat(naoVencido.status()).isEqualTo(409);
		assertThat(naoVencido.code()).isEqualTo("FORTALEZA_DESAFIO_NAO_VENCIDO");

		// Retry no mesmo dia não cobra de novo (mesmo sem confirmar, pois não há nova cobrança).
		FortalezaView retryPago = fortaleza.iniciarDesafio(user, abandonado.version(), 1, false);
		assertThat(retryPago.partida().entradaPaga()).isTrue();
		assertThat(coins.balance(user)).isEqualTo(4_000L);
		fortaleza.abandonar(user, retryPago.version());

		// Vitória no desafio com o seed do dia: venceu fica no estado, sem conquistas de campanha.
		int vDesafio = seed(user, node -> {
			node.put("desafioDia", "2027-01-10");
			node.put("desafioEntradaPaga", true);
			ObjectNode p = partidaComTorresFortes(node, "serpentina", "normal", 7, 8, 20,
				FortalezaCatalogo.seedDesafio("2027-01-10"));
			p.put("modo", "desafio");
			p.put("entradaPaga", true);
		});
		OndaResultado vitoria = fortaleza.iniciarOnda(user, vDesafio);
		assertThat(vitoria.relatorio().vitoria()).isTrue();
		assertThat(vitoria.fortaleza().ultimoResultado().modo()).isEqualTo("desafio");
		assertThat(vitoria.fortaleza().desafio().venceu()).isTrue();
		assertThat(vitoria.fortaleza().conquistas().stream()
			.filter(c -> c.id().equals("conquista_vitoria_serpentina")).findFirst().orElseThrow()
			.alcancada()).isFalse();
		assertThat(vitoria.fortaleza().conquistas().stream().filter(c -> c.id().equals("conquista_lenda"))
			.findFirst().orElseThrow().alcancada()).isFalse();

		var premio = fortaleza.resgatarDesafio(user, vitoria.fortaleza().version());
		assertThat(premio.amountMf()).isEqualTo(2_000L);
		assertThat(premio.alreadyGranted()).isFalse();
		assertThat(premio.fortaleza().desafio().resgatado()).isTrue();
		assertThat(coins.balance(user)).isEqualTo(6_000L);
		var premioRetry = fortaleza.resgatarDesafio(user, premio.fortaleza().version());
		assertThat(premioRetry.alreadyGranted()).isTrue();
		assertThat(premioRetry.fortaleza().version()).isEqualTo(premio.fortaleza().version());
		assertThat(coins.balance(user)).isEqualTo(6_000L);

		// Vira o dia no fuso de São Paulo: desafio zera e não é possível resgatar sem nova entrada.
		clock.set(INICIO.plus(Duration.ofDays(1)));
		FortalezaView novoDia = fortaleza.estado(user);
		assertThat(novoDia.desafio().dia()).isEqualTo("2027-01-11");
		assertThat(novoDia.desafio().entradaPaga()).isFalse();
		assertThat(novoDia.desafio().venceu()).isFalse();
		assertThat(novoDia.desafio().resgatado()).isFalse();
		ApiException novoDiaSemEntrada = catchThrowableOfType(
			() -> fortaleza.resgatarDesafio(user, novoDia.version()), ApiException.class);
		assertThat(novoDiaSemEntrada.code()).isEqualTo("FORTALEZA_DESAFIO_SEM_ENTRADA");
		assertThat(coins.balance(user)).isEqualTo(6_000L);
	}

	@Test
	void concorrenciaOtimistaEValidacoesHttp() throws Exception {
		clock.set(INICIO);
		for (String path : new String[] { "/partida", "/desafio/iniciar", "/onda/iniciar", "/torre",
				"/torre/melhorar", "/torre/especializar", "/torre/vender", "/abandonar", "/conquista/resgatar",
				"/desafio/resgatar" }) {
			mockMvc.perform(post("/experiencias/fortaleza" + path)).andExpect(status().isUnauthorized());
		}
		var session = auth.authenticate(usuario("r13_valid"));
		String token = session.token();
		mockMvc.perform(get("/experiencias/fortaleza").header("X-Session-Token", token))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(1));
		mockMvc.perform(post("/experiencias/fortaleza/partida").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 1, "mapa", "vau_do_rio", "dificuldade",
					"normal"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(2));
		mockMvc.perform(post("/experiencias/fortaleza/torre").header("X-Session-Token", token))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("FORTALEZA_REQUISICAO_INVALIDA"));
		mockMvc.perform(post("/experiencias/fortaleza/torre").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", -1, "tipo", "arqueira", "x", 1, "y", 2))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("FORTALEZA_REQUISICAO_INVALIDA"));
		mockMvc.perform(post("/experiencias/fortaleza/torre").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 2, "tipo", "arqueira", "x", 1, "y", 2))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(3));
		mockMvc.perform(post("/experiencias/fortaleza/torre/melhorar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 3, "torreId", 1))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(4))
			.andExpect(jsonPath("$.partida.ouro").value(25));
		mockMvc.perform(post("/experiencias/fortaleza/torre/vender").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 4, "torreId", 1))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(5))
			.andExpect(jsonPath("$.partida.ouro").value(82));
		mockMvc.perform(post("/experiencias/fortaleza/abandonar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 5))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(6))
			.andExpect(jsonPath("$.situacao").value("ocioso"));
		mockMvc.perform(post("/experiencias/fortaleza/onda/iniciar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 6))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("FORTALEZA_SEM_PARTIDA"));

		// Concorrência otimista: duas construções simultâneas com a mesma versão → uma vence.
		String user = auth.authenticate(usuario("r13_conc")).userId();
		int v = seed(user, node -> partida(node, "vau_do_rio", "normal", "campanha", 777L, 20, 20, 120L, 0,
			12, false));
		ExecutorService executor = Executors.newFixedThreadPool(2);
		CountDownLatch largada = new CountDownLatch(1);
		try {
			java.util.concurrent.Callable<Object> tarefa = () -> {
				largada.await(5, TimeUnit.SECONDS);
				try {
					return fortaleza.construirTorre(user, v, "arqueira", 1, 2);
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
				.filter(resultado -> resultado instanceof FortalezaView)
				.count();
			long conflitos = java.util.stream.Stream.of(ra, rb)
				.filter(resultado -> resultado instanceof ApiException erro && erro.status() == 409
						&& "EXPERIENCIA_ESTADO_CONFLITO".equals(erro.code()))
				.count();
			assertThat(sucessos).isEqualTo(1);
			assertThat(conflitos).isEqualTo(1);
		}
		finally {
			executor.shutdownNow();
		}
		FortalezaView finalView = fortaleza.estado(user);
		assertThat(finalView.version()).isEqualTo(v + 1);
		assertThat(finalView.partida().ouro()).isEqualTo(70L);
		assertThat(finalView.partida().torres()).hasSize(1);
		TorreView torre = finalView.partida().torres().get(0);
		assertThat(torre.tipo()).isEqualTo("arqueira");
		assertThat(torre.dano()).isEqualTo(14L);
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

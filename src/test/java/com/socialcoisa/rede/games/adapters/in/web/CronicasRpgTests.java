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
import com.socialcoisa.rede.games.application.CronicasRpgService;
import com.socialcoisa.rede.games.application.CronicasRpgService.CronicasView;
import com.socialcoisa.rede.games.application.CronicasRpgService.EventoView;
import com.socialcoisa.rede.games.application.ExperienciaEmissionService;
import com.socialcoisa.rede.games.application.ExperienciaEmissionService.EmissionLimits;
import com.socialcoisa.rede.games.application.ExperienciaPersistentStateService;
import com.socialcoisa.rede.games.domain.ExperienciaPersistente;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.TestAuthHelper;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@SpringBootTest
@AutoConfigureMockMvc
@Import(CronicasRpgTests.ClockConfig.class)
class CronicasRpgTests {

	private static final Instant INICIO = Instant.parse("2027-01-10T15:00:00Z");

	@TestConfiguration
	static class ClockConfig {
		@Bean
		@Primary
		MutableClock cronicasTestClock() {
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
	private CronicasRpgService cronicas;
	@Autowired
	private MutableClock clock;

	private TestAuthHelper auth;

	@BeforeEach
	void setUp() {
		auth = new TestAuthHelper(mockMvc, objectMapper);
		clock.set(INICIO);
		jdbc.update("delete from experiencia_persistent_states where game = 'cronicas'");
		jdbc.update("delete from experiencia_emissions where game = 'cronicas'");
		jdbc.update("delete from experiencia_emission_locks where game = 'cronicas'");
	}

	private String usuario(String prefixo) {
		return prefixo + "_" + UUID.randomUUID().toString().substring(0, 8);
	}

	private String json(Object value) throws Exception {
		return objectMapper.writeValueAsString(value);
	}

	private ObjectNode baseNode(Consumer<ObjectNode> custom) {
		ObjectNode node = objectMapper.createObjectNode();
		node.put("schema", 1);
		node.put("classe", "guerreiro");
		node.put("nivel", 1);
		node.put("xp", 0);
		node.put("pontosAtributo", 0);
		ObjectNode attrs = node.putObject("atributos");
		attrs.put("forca", 6);
		attrs.put("agilidade", 3);
		attrs.put("intelecto", 2);
		attrs.put("vitalidade", 6);
		node.put("hp", 999);
		node.put("mp", 999);
		node.put("ouro", 0);
		ObjectNode equip = node.putObject("equipamento");
		equip.put("arma", "arma_graveto");
		equip.putNull("armadura");
		equip.putNull("acessorio");
		ObjectNode inv = node.putObject("inventario");
		inv.put("pocao_pequena", 2);
		node.putArray("chefesDerrotados");
		node.put("abates", 0);
		node.put("crafts", 0);
		node.put("abatesDia", 0);
		node.put("dia", "2027-01-10");
		node.put("diariaResgatada", false);
		node.putArray("missoesResgatadas");
		node.putArray("conquistasResgatadas");
		node.putNull("expedicao");
		node.put("venenoTurnos", 0);
		node.put("venenoDano", 0);
		node.put("rngEstado", 2472L);
		node.put("derrotas", 0);
		custom.accept(node);
		return node;
	}

	private int seed(String userId, Consumer<ObjectNode> custom) {
		return states.save(userId, ExperienciaPersistente.CRONICAS, 0, baseNode(custom)).version();
	}

	private int regravar(String userId, int expectedVersion, Consumer<ObjectNode> custom) {
		return states.save(userId, ExperienciaPersistente.CRONICAS, expectedVersion, baseNode(custom))
			.version();
	}

	private static void atributos(ObjectNode node, int forca, int agilidade, int intelecto, int vitalidade) {
		ObjectNode attrs = node.putObject("atributos");
		attrs.put("forca", forca);
		attrs.put("agilidade", agilidade);
		attrs.put("intelecto", intelecto);
		attrs.put("vitalidade", vitalidade);
	}

	private static void equipamento(ObjectNode node, String arma, String armadura, String acessorio) {
		ObjectNode equip = node.putObject("equipamento");
		if (arma == null) {
			equip.putNull("arma");
		}
		else {
			equip.put("arma", arma);
		}
		if (armadura == null) {
			equip.putNull("armadura");
		}
		else {
			equip.put("armadura", armadura);
		}
		if (acessorio == null) {
			equip.putNull("acessorio");
		}
		else {
			equip.put("acessorio", acessorio);
		}
	}

	private static void inventario(ObjectNode node, String... pares) {
		ObjectNode inv = node.putObject("inventario");
		for (int i = 0; i + 1 < pares.length; i += 2) {
			inv.put(pares[i], Integer.parseInt(pares[i + 1]));
		}
	}

	private static void expedicao(ObjectNode node, String zona, int passo, String inimigoId, long hp, int turno,
			long aposta) {
		ObjectNode exp = node.putObject("expedicao");
		exp.put("zona", zona);
		exp.put("passo", passo);
		exp.put("apostaOuro", aposta);
		exp.put("inimigoId", inimigoId);
		exp.put("inimigoHp", hp);
		exp.put("inimigoTurno", turno);
	}

	private static void chefes(ObjectNode node, String... ids) {
		var array = node.putArray("chefesDerrotados");
		for (String id : ids) {
			array.add(id);
		}
	}

	private static boolean temEvento(CronicasView view, String tipo, String alvo, String ref) {
		return view.log().stream().anyMatch(evento -> evento.tipo().equals(tipo)
				&& (alvo == null || evento.alvo().equals(alvo))
				&& (ref == null || ref.equals(evento.ref())));
	}

	private static EventoView evento(CronicasView view, String tipo, String alvo, String ref) {
		return view.log()
			.stream()
			.filter(evento -> evento.tipo().equals(tipo)
					&& (alvo == null || evento.alvo().equals(alvo))
					&& (ref == null || ref.equals(evento.ref())))
			.findFirst()
			.orElseThrow(() -> new AssertionError("evento ausente: " + tipo + "/" + alvo + "/" + ref));
	}

	@Test
	void estadoInicialEscolhaDeClasseEExpedicaoHttp() throws Exception {
		mockMvc.perform(get("/experiencias/cronicas")).andExpect(status().isUnauthorized());
		for (String path : new String[] { "/iniciar", "/atributo", "/expedicao/iniciar", "/acao", "/descansar",
				"/equipar", "/desequipar", "/loja/comprar", "/forjar", "/missao/resgatar", "/conquista/resgatar",
				"/diaria/resgatar" }) {
			mockMvc.perform(post("/experiencias/cronicas" + path)).andExpect(status().isUnauthorized());
		}
		var session = auth.authenticate(usuario("r10_http"));
		String token = session.token();

		mockMvc.perform(get("/experiencias/cronicas").header("X-Session-Token", token))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.game").value("cronicas"))
			.andExpect(jsonPath("$.version").value(1))
			.andExpect(jsonPath("$.iniciado").value(false))
			.andExpect(jsonPath("$.nivel").value(1))
			.andExpect(jsonPath("$.nivelMax").value(20))
			.andExpect(jsonPath("$.xpProximo").value(40))
			.andExpect(jsonPath("$.ouro").value(0))
			.andExpect(jsonPath("$.zonas.length()").value(4))
			.andExpect(jsonPath("$.zonas[0].id").value("clareira"))
			.andExpect(jsonPath("$.zonas[0].desbloqueada").value(true))
			.andExpect(jsonPath("$.zonas[1].desbloqueada").value(false))
			.andExpect(jsonPath("$.zonas[3].requisitoChefeId").value("golem_escoria"))
			.andExpect(jsonPath("$.conquistas.length()").value(4))
			.andExpect(jsonPath("$.missoes.length()").value(7))
			.andExpect(jsonPath("$.receitas.length()").value(7))
			.andExpect(jsonPath("$.loja.length()").value(13))
			.andExpect(jsonPath("$.diaria.dia").value("2027-01-10"))
			.andExpect(jsonPath("$.diaria.alvo").value(3))
			.andExpect(jsonPath("$.expedicao").isEmpty());

		mockMvc.perform(post("/experiencias/cronicas/iniciar").header("X-Session-Token", token))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("CRONICAS_REQUISICAO_INVALIDA"));
		mockMvc.perform(post("/experiencias/cronicas/iniciar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", -1, "classe", "arcanista"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("CRONICAS_REQUISICAO_INVALIDA"));
		mockMvc.perform(post("/experiencias/cronicas/iniciar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 1, "classe", "paladino"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("CRONICAS_CLASSE_DESCONHECIDA"));
		mockMvc.perform(post("/experiencias/cronicas/iniciar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 0, "classe", "arcanista"))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("EXPERIENCIA_ESTADO_CONFLITO"));

		mockMvc.perform(post("/experiencias/cronicas/iniciar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 1, "classe", "arcanista"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(2))
			.andExpect(jsonPath("$.iniciado").value(true))
			.andExpect(jsonPath("$.classe").value("arcanista"))
			.andExpect(jsonPath("$.nivel").value(1))
			.andExpect(jsonPath("$.xp").value(0))
			.andExpect(jsonPath("$.xpProximo").value(40))
			.andExpect(jsonPath("$.pontosAtributo").value(0))
			.andExpect(jsonPath("$.atributos.forca").value(2))
			.andExpect(jsonPath("$.atributos.intelecto").value(7))
			.andExpect(jsonPath("$.hp").value(32))
			.andExpect(jsonPath("$.hpMax").value(32))
			.andExpect(jsonPath("$.mp").value(19))
			.andExpect(jsonPath("$.mpMax").value(19))
			.andExpect(jsonPath("$.ataque").value(6))
			.andExpect(jsonPath("$.defesa").value(2))
			.andExpect(jsonPath("$.criticoPercent").value(11))
			.andExpect(jsonPath("$.esquivaPercent").value(3))
			.andExpect(jsonPath("$.ouro").value(15))
			.andExpect(jsonPath("$.equipamento.arma").value("arma_graveto"))
			.andExpect(jsonPath("$.inventario[0].id").value("pocao_pequena"))
			.andExpect(jsonPath("$.inventario[0].qtd").value(2))
			.andExpect(jsonPath("$.habilidades[0].id").value("faisca_arcana"))
			.andExpect(jsonPath("$.habilidades[0].custoMp").value(4))
			.andExpect(jsonPath("$.log[0].tipo").value("inicio"))
			.andExpect(jsonPath("$.log[0].ref").value("arcanista"));
		mockMvc.perform(post("/experiencias/cronicas/iniciar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 2, "classe", "arcanista"))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("CRONICAS_JA_INICIADO"));

		mockMvc.perform(post("/experiencias/cronicas/expedicao/iniciar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 2, "zona", "clareira"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(3))
			.andExpect(jsonPath("$.expedicao.zona").value("clareira"))
			.andExpect(jsonPath("$.expedicao.passo").value(1))
			.andExpect(jsonPath("$.expedicao.totalPassos").value(4))
			.andExpect(jsonPath("$.expedicao.chefe").value(false))
			.andExpect(jsonPath("$.expedicao.apostaOuro").value(0))
			.andExpect(jsonPath("$.expedicao.inimigo.id")
				.value(org.hamcrest.Matchers.oneOf("slime_verde", "javali_bravo")))
			.andExpect(jsonPath("$.expedicao.inimigo.intencao").value("ataque"))
			.andExpect(jsonPath("$.log[0].tipo").value("expedicao"))
			.andExpect(jsonPath("$.log[1].tipo").value("encontro"));

		mockMvc.perform(post("/experiencias/cronicas/acao").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 3, "acao", "habilidade"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(4))
			.andExpect(jsonPath("$.mp").value(15))
			.andExpect(jsonPath("$.expedicao").isNotEmpty())
			.andExpect(jsonPath("$.log[0].tipo").value("dano"))
			.andExpect(jsonPath("$.log[0].alvo").value("inimigo"))
			.andExpect(jsonPath("$.log[0].ref").value("habilidade"))
			.andExpect(jsonPath("$.log[0].valor").value(20));

		mockMvc.perform(post("/experiencias/cronicas/acao").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 4, "acao", "fugir"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(5))
			.andExpect(jsonPath("$.expedicao").isEmpty())
			.andExpect(jsonPath("$.log[0].tipo").value("fuga"));
		mockMvc.perform(post("/experiencias/cronicas/descansar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 5))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.version").value(6))
			.andExpect(jsonPath("$.hp").value(32))
			.andExpect(jsonPath("$.mp").value(19));

		mockMvc.perform(post("/experiencias/cronicas/acao").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 6, "acao", "atacar"))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("CRONICAS_SEM_EXPEDICAO"));
		mockMvc.perform(post("/experiencias/cronicas/acao").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 6, "acao", "dancar"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("CRONICAS_ACAO_INVALIDA"));
		mockMvc.perform(post("/experiencias/cronicas/expedicao/iniciar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 6, "zona", "bosque"))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("CRONICAS_ZONA_BLOQUEADA"));
		mockMvc.perform(post("/experiencias/cronicas/expedicao/iniciar").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 6, "zona", "marte"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("CRONICAS_ZONA_DESCONHECIDA"));
		mockMvc.perform(post("/experiencias/cronicas/atributo").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 6, "atributo", "forca"))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("CRONICAS_SEM_PONTO_ATRIBUTO"));
		mockMvc.perform(post("/experiencias/cronicas/atributo").header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 6, "atributo", "magia"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("CRONICAS_ATRIBUTO_DESCONHECIDO"));
	}

	@Test
	void combatePorTurnosComportamentosDeChefeEProgressao() throws Exception {
		String userId = auth.authenticate(usuario("r10_combate")).userId();
		int v = seed(userId, node -> {
			node.put("nivel", 5);
			node.put("xp", 150);
			node.put("ouro", 100);
			atributos(node, 10, 5, 2, 8);
			equipamento(node, "espada_curta", "armadura_couro", null);
			inventario(node, "pocao_pequena", "2", "pocao_media", "1");
			expedicao(node, "clareira", 4, "guardiao_clareira", 60, 0, 0);
		});
		CronicasView view = cronicas.estado(userId);
		assertThat(view.version()).isEqualTo(v);
		assertThat(view.nivel()).isEqualTo(5);
		assertThat(view.hpMax()).isEqualTo(52);
		assertThat(view.hp()).isEqualTo(52);
		assertThat(view.mpMax()).isEqualTo(13);
		assertThat(view.mp()).isEqualTo(13);
		assertThat(view.ataque()).isEqualTo(20);
		assertThat(view.defesa()).isEqualTo(6);
		assertThat(view.criticoPercent()).isEqualTo(15);
		assertThat(view.esquivaPercent()).isEqualTo(5);
		assertThat(view.expedicao().chefe()).isTrue();
		assertThat(view.expedicao().inimigo().hp()).isEqualTo(60);
		assertThat(view.expedicao().inimigo().hpMax()).isEqualTo(60);
		assertThat(view.expedicao().inimigo().intencao()).isEqualTo("ataque");
		assertThat(view.expedicao().inimigo().turno()).isZero();
		assertThat(view.expedicao().inimigo().enfurecido()).isFalse();

		// 1) Ataque normal sem crítico (rng 2472): 20 - 2 = 18; chefe regenerador ataca por 8 - 6 = 2.
		view = cronicas.acao(userId, v, "atacar", null);
		assertThat(view.version()).isEqualTo(v + 1);
		EventoView dano = evento(view, "dano", "inimigo", "ataque");
		assertThat(dano.valor()).isEqualTo(18L);
		assertThat(dano.critico()).isFalse();
		assertThat(evento(view, "dano", "jogador", "inimigo").valor()).isEqualTo(2L);
		assertThat(view.hp()).isEqualTo(50L);
		// 2) Defender reduz o dano em 60% (2 -> 1) e recupera mana (já cheia).
		view = cronicas.acao(userId, v + 1, "defender", null);
		assertThat(evento(view, "defesa", "jogador", null).valor()).isZero();
		assertThat(evento(view, "dano", "jogador", "inimigo").valor()).isEqualTo(1L);
		assertThat(view.hp()).isEqualTo(49L);
		// 3) Ataque deixa o chefe em 24; no 3º turno ele cura 6 (10% de 60) em vez de atacar.
		view = cronicas.acao(userId, v + 2, "atacar", null);
		assertThat(evento(view, "cura", "inimigo", "guardiao_clareira").valor()).isEqualTo(6L);
		assertThat(view.expedicao().inimigo().hp()).isEqualTo(30L);
		assertThat(view.hp()).isEqualTo(49L);
		assertThat(view.expedicao().inimigo().intencao()).isEqualTo("ataque");
		// 4) Defende o ataque do turno 4.
		view = cronicas.acao(userId, v + 3, "defender", null);
		assertThat(view.hp()).isEqualTo(48L);
		// 5) Ataque deixa o chefe em 12; turno 5 ataca por 2.
		view = cronicas.acao(userId, v + 4, "atacar", null);
		assertThat(view.expedicao().inimigo().hp()).isEqualTo(12L);
		assertThat(view.hp()).isEqualTo(46L);
		// 6) Mata o chefe: vitória, conquista alcançada, zona seguinte aberta, XP vira nível 6,
		// ouro 100 + 25 e loot garantido (broto_radiante).
		view = cronicas.acao(userId, v + 5, "atacar", null);
		assertThat(view.version()).isEqualTo(v + 6);
		assertThat(view.expedicao()).isNull();
		assertThat(temEvento(view, "vitoria", "inimigo", "guardiao_clareira")).isTrue();
		assertThat(view.zonas().get(0).chefeDerrotado()).isTrue();
		assertThat(view.zonas().get(1).desbloqueada()).isTrue();
		assertThat(view.conquistas().get(0).alcancada()).isTrue();
		assertThat(view.conquistas().get(0).resgatada()).isFalse();
		assertThat(view.nivel()).isEqualTo(6);
		assertThat(view.xp()).isEqualTo(30L);
		assertThat(view.xpProximo()).isEqualTo(215L);
		assertThat(view.pontosAtributo()).isEqualTo(1);
		assertThat(view.hp()).isEqualTo(54L);
		assertThat(view.mp()).isEqualTo(14L);
		assertThat(view.ouro()).isEqualTo(125L);
		assertThat(view.inventario()).anyMatch(item -> item.id().equals("broto_radiante") && item.qtd() == 1);
		assertThat(view.log()).anyMatch(evento -> evento.tipo().equals("nivel") && evento.valor() == 6L);
		assertThat(view.missoes().get(0).id()).isEqualTo("principal_guardiao");
		assertThat(view.missoes().get(0).concluida()).isTrue();

		int versao = view.version();
		view = cronicas.gastarAtributo(userId, versao, "forca");
		assertThat(view.atributos().forca()).isEqualTo(11);
		assertThat(view.ataque()).isEqualTo(22);
		assertThat(view.pontosAtributo()).isZero();
		int versaoAtributo = view.version();
		ApiException semPonto = catchThrowableOfType(
			() -> cronicas.gastarAtributo(userId, versaoAtributo, "vitalidade"), ApiException.class);
		assertThat(semPonto.status()).isEqualTo(409);
		assertThat(semPonto.code()).isEqualTo("CRONICAS_SEM_PONTO_ATRIBUTO");

		// Investida: turno 1 anuncia "carregando" (sem dano) e o turno 3 é golpe pesado (1.8x).
		String invUser = auth.authenticate(usuario("r10_inv")).userId();
		int vInv = seed(invUser, node -> expedicao(node, "clareira", 1, "javali_bravo", 22, 1, 0));
		CronicasView vInvView = cronicas.estado(invUser);
		assertThat(vInvView.expedicao().inimigo().intencao()).isEqualTo("carregando");
		vInvView = cronicas.acao(invUser, vInv, "defender", null);
		assertThat(temEvento(vInvView, "carregando", "inimigo", "javali_bravo")).isTrue();
		assertThat(vInvView.hp()).isEqualTo(38L);
		assertThat(vInvView.expedicao().inimigo().intencao()).isEqualTo("golpe_pesado");
		vInvView = cronicas.acao(invUser, vInv + 1, "defender", null);
		assertThat(evento(vInvView, "dano", "jogador", "golpe_pesado").valor()).isEqualTo(4L);
		assertThat(vInvView.hp()).isEqualTo(34L);
		assertThat(vInvView.expedicao().inimigo().intencao()).isEqualTo("ataque");

		// Fúria: lobo abaixo de 50% de vida bate 1.5x (9 -> 14 - 3 = 11; defendendo = 4).
		String furiaUser = auth.authenticate(usuario("r10_furia")).userId();
		int vFuria = seed(furiaUser, node -> expedicao(node, "bosque", 1, "lobo_cinzento", 15, 0, 0));
		CronicasView vFuriaView = cronicas.estado(furiaUser);
		assertThat(vFuriaView.expedicao().inimigo().enfurecido()).isTrue();
		vFuriaView = cronicas.acao(furiaUser, vFuria, "defender", null);
		assertThat(evento(vFuriaView, "dano", "jogador", "furia").valor()).isEqualTo(4L);
		assertThat(vFuriaView.hp()).isEqualTo(34L);

		// Venenoso: a aranha aplica veneno (3 de dano por 2 turnos) a cada 2º turno.
		String venenoUser = auth.authenticate(usuario("r10_veneno")).userId();
		int vVeneno = seed(venenoUser, node -> expedicao(node, "bosque", 1, "aranha_teia", 26, 1, 0));
		CronicasView vVenenoView = cronicas.estado(venenoUser);
		assertThat(vVenenoView.expedicao().inimigo().intencao()).isEqualTo("veneno");
		vVenenoView = cronicas.acao(venenoUser, vVeneno, "defender", null);
		assertThat(evento(vVenenoView, "veneno", "jogador", "aplicado").valor()).isEqualTo(3L);
		assertThat(evento(vVenenoView, "veneno", "jogador", "dano").valor()).isEqualTo(3L);
		assertThat(vVenenoView.veneno()).isNotNull();
		assertThat(vVenenoView.veneno().turnos()).isEqualTo(1);
		assertThat(vVenenoView.hp()).isEqualTo(33L);
		vVenenoView = cronicas.acao(venenoUser, vVeneno + 1, "defender", null);
		assertThat(vVenenoView.veneno()).isNull();
		assertThat(vVenenoView.hp()).isEqualTo(28L);

		// Esquivo: espectro aparece com a marca de esquiva e intenção de ataque.
		String esquivoUser = auth.authenticate(usuario("r10_esquivo")).userId();
		seed(esquivoUser, node -> expedicao(node, "ruinas", 1, "espectro_faminto", 36, 0, 0));
		CronicasView vEsquivo = cronicas.estado(esquivoUser);
		assertThat(vEsquivo.expedicao().inimigo().esquivo()).isTrue();
		assertThat(vEsquivo.expedicao().inimigo().intencao()).isEqualTo("ataque");
	}

	@Test
	void inventarioEquipamentoForjaLojaEDescanso() throws Exception {
		var session = auth.authenticate(usuario("r10_inv"));
		String user = session.userId();
		int v = seed(user, node -> {
			node.put("nivel", 3);
			node.put("hp", 10);
			node.put("mp", 2);
			node.put("ouro", 200);
			inventario(node, "espada_curta", "1", "armadura_couro", "1", "pele_curtida", "2", "teia_seda", "1",
				"osso_antigo", "1", "pocao_pequena", "2", "pocao_media", "1");
		});
		CronicasView view = cronicas.estado(user);
		assertThat(view.hpMax()).isEqualTo(42);
		assertThat(view.hp()).isEqualTo(10);
		assertThat(view.mpMax()).isEqualTo(11);
		assertThat(view.mp()).isEqualTo(2);
		assertThat(view.ataque()).isEqualTo(12);
		assertThat(view.defesa()).isEqualTo(3);

		view = cronicas.descansar(user, v);
		assertThat(view.hp()).isEqualTo(42);
		assertThat(view.mp()).isEqualTo(11);
		assertThat(temEvento(view, "descanso", "jogador", null)).isTrue();

		view = cronicas.equipar(user, view.version(), "espada_curta");
		assertThat(view.ataque()).isEqualTo(14);
		assertThat(view.equipamento().arma()).isEqualTo("espada_curta");
		assertThat(view.inventario()).anyMatch(item -> item.id().equals("arma_graveto") && item.qtd() == 1);
		assertThat(view.inventario()).noneMatch(item -> item.id().equals("espada_curta"));

		view = cronicas.equipar(user, view.version(), "armadura_couro");
		assertThat(view.defesa()).isEqualTo(5);
		int vEquip = view.version();
		ApiException naoEquipavel = catchThrowableOfType(
			() -> cronicas.equipar(user, vEquip, "pele_curtida"), ApiException.class);
		assertThat(naoEquipavel.status()).isEqualTo(400);
		assertThat(naoEquipavel.code()).isEqualTo("CRONICAS_ITEM_NAO_EQUIPAVEL");
		ApiException ausente = catchThrowableOfType(
			() -> cronicas.equipar(user, vEquip, "espada_longa"), ApiException.class);
		assertThat(ausente.status()).isEqualTo(409);
		assertThat(ausente.code()).isEqualTo("CRONICAS_ITEM_AUSENTE");
		ApiException desconhecido = catchThrowableOfType(
			() -> cronicas.equipar(user, vEquip, "foice"), ApiException.class);
		assertThat(desconhecido.status()).isEqualTo(400);
		assertThat(desconhecido.code()).isEqualTo("CRONICAS_ITEM_DESCONHECIDO");

		view = cronicas.desequipar(user, vEquip, "arma");
		assertThat(view.equipamento().arma()).isNull();
		assertThat(view.ataque()).isEqualTo(11);
		assertThat(view.inventario()).anyMatch(item -> item.id().equals("espada_curta") && item.qtd() == 1);
		assertThat(view.inventario()).anyMatch(item -> item.id().equals("arma_graveto") && item.qtd() == 1);
		int vDesequip = view.version();
		ApiException vazio = catchThrowableOfType(
			() -> cronicas.desequipar(user, vDesequip, "acessorio"), ApiException.class);
		assertThat(vazio.status()).isEqualTo(409);
		assertThat(vazio.code()).isEqualTo("CRONICAS_SLOT_VAZIO");
		ApiException slotInvalido = catchThrowableOfType(
			() -> cronicas.desequipar(user, vDesequip, "capa"), ApiException.class);
		assertThat(slotInvalido.status()).isEqualTo(400);
		assertThat(slotInvalido.code()).isEqualTo("CRONICAS_SLOT_DESCONHECIDO");

		view = cronicas.equipar(user, vDesequip, "espada_curta");
		assertThat(view.ataque()).isEqualTo(14);

		view = cronicas.comprar(user, view.version(), "pocao_pequena");
		assertThat(view.ouro()).isEqualTo(192);
		assertThat(view.inventario()).anyMatch(item -> item.id().equals("pocao_pequena") && item.qtd() == 3);
		int vCompra = view.version();
		ApiException naoVendido = catchThrowableOfType(
			() -> cronicas.comprar(user, vCompra, "pocao_grande"), ApiException.class);
		assertThat(naoVendido.status()).isEqualTo(400);
		assertThat(naoVendido.code()).isEqualTo("CRONICAS_ITEM_NAO_VENDIDO");

		view = cronicas.forjar(user, vCompra, "receita_cota_malha");
		assertThat(view.ouro()).isEqualTo(167);
		assertThat(view.inventario()).anyMatch(item -> item.id().equals("cota_malha") && item.qtd() == 1);
		assertThat(view.inventario()).noneMatch(item -> item.id().equals("pele_curtida"));
		assertThat(view.inventario()).noneMatch(item -> item.id().equals("teia_seda"));
		assertThat(view.missoes()).anyMatch(missao -> missao.id().equals("secundaria_artesao")
				&& missao.concluida() && missao.progresso() == 1);
		int vForja = view.version();
		ApiException semMateriais = catchThrowableOfType(
			() -> cronicas.forjar(user, vForja, "receita_cota_malha"), ApiException.class);
		assertThat(semMateriais.status()).isEqualTo(400);
		assertThat(semMateriais.code()).isEqualTo("CRONICAS_MATERIAIS_INSUFICIENTES");
		ApiException receitaInvalida = catchThrowableOfType(
			() -> cronicas.forjar(user, vForja, "receita_foo"), ApiException.class);
		assertThat(receitaInvalida.status()).isEqualTo(400);
		assertThat(receitaInvalida.code()).isEqualTo("CRONICAS_RECEITA_DESCONHECIDA");

		int vMissao = view.version();
		ApiException naoConcluida = catchThrowableOfType(
			() -> cronicas.resgatarMissao(user, vMissao, "principal_guardiao"), ApiException.class);
		assertThat(naoConcluida.status()).isEqualTo(409);
		assertThat(naoConcluida.code()).isEqualTo("CRONICAS_MISSAO_NAO_CONCLUIDA");
		ApiException missaoInvalida = catchThrowableOfType(
			() -> cronicas.resgatarMissao(user, vMissao, "missao_x"), ApiException.class);
		assertThat(missaoInvalida.status()).isEqualTo(400);
		assertThat(missaoInvalida.code()).isEqualTo("CRONICAS_MISSAO_DESCONHECIDA");

		var resgate = cronicas.resgatarMissao(user, vMissao, "secundaria_artesao");
		assertThat(resgate.alreadyGranted()).isFalse();
		assertThat(resgate.ouroGanho()).isEqualTo(20L);
		assertThat(resgate.cronicas().ouro()).isEqualTo(187);
		int versaoResgate = resgate.cronicas().version();
		var repetido = cronicas.resgatarMissao(user, versaoResgate, "secundaria_artesao");
		assertThat(repetido.alreadyGranted()).isTrue();
		assertThat(repetido.cronicas().version()).isEqualTo(versaoResgate);
		assertThat(repetido.cronicas().ouro()).isEqualTo(187);

		String pobre = auth.authenticate(usuario("r10_pobre")).userId();
		int vPobre = seed(pobre, node -> node.put("ouro", 5));
		ApiException semOuro = catchThrowableOfType(
			() -> cronicas.comprar(pobre, vPobre, "pocao_pequena"), ApiException.class);
		assertThat(semOuro.status()).isEqualTo(400);
		assertThat(semOuro.code()).isEqualTo("CRONICAS_OURO_INSUFICIENTE");
	}

	@Test
	void riscoOpcionalExpedicaoDerrotaFugaEConquistaBloqueada() throws Exception {
		String user = auth.authenticate(usuario("r10_risco")).userId();
		int v = seed(user, node -> node.put("ouro", 100));
		ApiException risco = catchThrowableOfType(
			() -> cronicas.iniciarExpedicao(user, v, "clareira", 20L, false), ApiException.class);
		assertThat(risco.status()).isEqualTo(400);
		assertThat(risco.code()).isEqualTo("CRONICAS_RISCO_NAO_CONFIRMADO");
		assertThat(cronicas.estado(user).ouro()).isEqualTo(100);
		ApiException apostaBaixa = catchThrowableOfType(
			() -> cronicas.iniciarExpedicao(user, v, "clareira", 5L, true), ApiException.class);
		assertThat(apostaBaixa.status()).isEqualTo(400);
		assertThat(apostaBaixa.code()).isEqualTo("CRONICAS_APOSTA_INVALIDA");
		ApiException apostaAlta = catchThrowableOfType(
			() -> cronicas.iniciarExpedicao(user, v, "clareira", 150L, true), ApiException.class);
		assertThat(apostaAlta.status()).isEqualTo(400);
		assertThat(apostaAlta.code()).isEqualTo("CRONICAS_APOSTA_INVALIDA");

		CronicasView view = cronicas.iniciarExpedicao(user, v, "clareira", 20L, true);
		assertThat(view.version()).isEqualTo(v + 1);
		assertThat(view.ouro()).isEqualTo(80);
		assertThat(view.expedicao().apostaOuro()).isEqualTo(20);
		assertThat(evento(view, "expedicao", "jogador", "clareira").valor()).isEqualTo(20L);
		int vExp = view.version();
		ApiException emExpedicao = catchThrowableOfType(
			() -> cronicas.descansar(user, vExp), ApiException.class);
		assertThat(emExpedicao.status()).isEqualTo(409);
		assertThat(emExpedicao.code()).isEqualTo("CRONICAS_EM_EXPEDICAO");
		ApiException equiparEmExpedicao = catchThrowableOfType(
			() -> cronicas.equipar(user, vExp, "espada_curta"), ApiException.class);
		assertThat(equiparEmExpedicao.status()).isEqualTo(409);
		assertThat(equiparEmExpedicao.code()).isEqualTo("CRONICAS_EM_EXPEDICAO");
		ApiException outraExpedicao = catchThrowableOfType(
			() -> cronicas.iniciarExpedicao(user, vExp, "clareira", 0L, false), ApiException.class);
		assertThat(outraExpedicao.status()).isEqualTo(409);
		assertThat(outraExpedicao.code()).isEqualTo("CRONICAS_EM_EXPEDICAO");

		view = cronicas.acao(user, view.version(), "fugir", null);
		assertThat(view.expedicao()).isNull();
		assertThat(view.ouro()).isEqualTo(80);
		assertThat(temEvento(view, "fuga", "jogador", "clareira")).isTrue();

		String pobre = auth.authenticate(usuario("r10_risco_pobre")).userId();
		int vPobre = seed(pobre, node -> node.put("ouro", 10));
		ApiException ouroInsuficiente = catchThrowableOfType(
			() -> cronicas.iniciarExpedicao(pobre, vPobre, "clareira", 20L, true), ApiException.class);
		assertThat(ouroInsuficiente.status()).isEqualTo(400);
		assertThat(ouroInsuficiente.code()).isEqualTo("CRONICAS_OURO_INSUFICIENTE");

		String chefeUser = auth.authenticate(usuario("r10_fuga_bloq")).userId();
		int vChefe = seed(chefeUser, node -> expedicao(node, "clareira", 4, "guardiao_clareira", 60, 0, 0));
		ApiException fugaBloqueada = catchThrowableOfType(
			() -> cronicas.acao(chefeUser, vChefe, "fugir", null), ApiException.class);
		assertThat(fugaBloqueada.status()).isEqualTo(409);
		assertThat(fugaBloqueada.code()).isEqualTo("CRONICAS_FUGA_BLOQUEADA");

		// Aposta paga 2x ao vencer o chefe (sai 20 do ouro, volta 40; +25 de loot do chefe).
		String vencedor = auth.authenticate(usuario("r10_aposta_win")).userId();
		int vWin = seed(vencedor, node -> {
			node.put("ouro", 80);
			expedicao(node, "clareira", 4, "guardiao_clareira", 1, 0, 20);
		});
		CronicasView win = cronicas.acao(vencedor, vWin, "atacar", null);
		assertThat(win.expedicao()).isNull();
		assertThat(win.ouro()).isEqualTo(145);
		assertThat(evento(win, "aposta_ganha", "jogador", null).valor()).isEqualTo(40L);
		assertThat(win.nivel()).isEqualTo(2);
		assertThat(win.xp()).isEqualTo(20L);
		assertThat(win.pontosAtributo()).isEqualTo(1);
		assertThat(win.hp()).isEqualTo(40);
		assertThat(win.zonas().get(0).chefeDerrotado()).isTrue();
		assertThat(win.inventario()).anyMatch(item -> item.id().equals("broto_radiante"));

		ApiException conquistaCedo = catchThrowableOfType(
			() -> cronicas.resgatarConquista(vencedor, win.version(), "conquista_loba"), ApiException.class);
		assertThat(conquistaCedo.status()).isEqualTo(409);
		assertThat(conquistaCedo.code()).isEqualTo("CRONICAS_CONQUISTA_NAO_ALCANCADA");
		ApiException conquistaInvalida = catchThrowableOfType(
			() -> cronicas.resgatarConquista(vencedor, win.version(), "conquista_x"), ApiException.class);
		assertThat(conquistaInvalida.status()).isEqualTo(400);
		assertThat(conquistaInvalida.code()).isEqualTo("CRONICAS_CONQUISTA_DESCONHECIDA");

		// Derrota: perde a aposta (já descontada) e volta com metade da vida máxima.
		String derrotado = auth.authenticate(usuario("r10_derrota")).userId();
		int vDerrota = seed(derrotado, node -> {
			node.put("classe", "arcanista");
			atributos(node, 2, 3, 7, 1);
			node.put("hp", 1);
			node.put("mp", 19);
			node.put("ouro", 50);
			inventario(node);
			expedicao(node, "clareira", 1, "slime_verde", 16, 0, 10);
		});
		CronicasView derrota = cronicas.acao(derrotado, vDerrota, "defender", null);
		assertThat(derrota.expedicao()).isNull();
		assertThat(derrota.ouro()).isEqualTo(50);
		assertThat(derrota.hp()).isEqualTo(11);
		assertThat(temEvento(derrota, "derrota", "jogador", null)).isTrue();
		assertThat(evento(derrota, "aposta_perdida", "jogador", null).valor()).isEqualTo(10L);
	}

	@Test
	void emissaoComOrcamentoIdempotenciaDiariaEConcorrencia() throws Exception {
		var apertada = new ExperienciaEmissionService(jdbc, coins, clock,
			new EmissionLimits(2_000L, 40_000L, 2_000_000L, 10_000L));
		var cronicasLocal = new CronicasRpgService(states, apertada, objectMapper, clock);

		String userA = auth.authenticate(usuario("r10_orcamento")).userId();
		int vA = seed(userA, node -> chefes(node, "guardiao_clareira", "loba_alfa"));
		var primeiro = cronicasLocal.resgatarConquista(userA, vA, "conquista_guardiao");
		assertThat(primeiro.amountMf()).isEqualTo(2_000L);
		assertThat(primeiro.alreadyGranted()).isFalse();
		assertThat(primeiro.cronicas().version()).isEqualTo(vA + 1);
		assertThat(primeiro.cronicas().conquistas().get(0).resgatada()).isTrue();
		assertThat(coins.balance(userA)).isEqualTo(2_000L);

		var retry = cronicasLocal.resgatarConquista(userA, vA, "conquista_guardiao");
		assertThat(retry.alreadyGranted()).isTrue();
		assertThat(retry.amountMf()).isEqualTo(2_000L);
		assertThat(retry.cronicas().version()).isEqualTo(vA + 1);
		assertThat(coins.balance(userA)).isEqualTo(2_000L);

		ApiException esgotado = catchThrowableOfType(
			() -> cronicasLocal.resgatarConquista(userA, vA + 1, "conquista_loba"), ApiException.class);
		assertThat(esgotado.status()).isEqualTo(429);
		assertThat(esgotado.code()).isEqualTo("EXPERIENCIA_ORCAMENTO_ESGOTADO");
		assertThat(coins.balance(userA)).isEqualTo(2_000L);
		CronicasView depois = cronicasLocal.estado(userA);
		assertThat(depois.version()).isEqualTo(vA + 1);
		assertThat(depois.conquistas().get(1).alcancada()).isTrue();
		assertThat(depois.conquistas().get(1).resgatada()).isFalse();

		// Validação HTTP de mana insuficiente e item em combate.
		var session = auth.authenticate(usuario("r10_http_item"));
		seed(session.userId(), node -> {
			node.put("mp", 0);
			inventario(node, "espada_curta", "1");
			expedicao(node, "clareira", 1, "slime_verde", 16, 0, 0);
		});
		mockMvc.perform(post("/experiencias/cronicas/acao").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 1, "acao", "habilidade"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("CRONICAS_MP_INSUFICIENTE"));
		mockMvc.perform(post("/experiencias/cronicas/acao").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 1, "acao", "item", "itemId", "espada_curta"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("CRONICAS_ITEM_NAO_USAVEL"));
		mockMvc.perform(post("/experiencias/cronicas/acao").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 1, "acao", "item", "itemId", "pocao_pequena"))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("CRONICAS_ITEM_AUSENTE"));
		mockMvc.perform(post("/experiencias/cronicas/acao").header("X-Session-Token", session.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(json(java.util.Map.of("expectedVersion", 1, "acao", "item", "itemId", "poção_x"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("CRONICAS_ITEM_DESCONHECIDO"));

		// Diária: 3 abates no dia, resgate idempotente de 1 faísca e reset no dia seguinte.
		String userB = auth.authenticate(usuario("r10_diaria")).userId();
		int vB = seed(userB, node -> {
			node.put("abatesDia", 3);
			node.put("dia", "2027-01-10");
		});
		var diaria = cronicas.resgatarDiaria(userB, vB);
		assertThat(diaria.amountMf()).isEqualTo(1_000L);
		assertThat(diaria.alreadyGranted()).isFalse();
		assertThat(diaria.cronicas().version()).isEqualTo(vB + 1);
		assertThat(diaria.cronicas().diaria().resgatada()).isTrue();
		assertThat(diaria.cronicas().diaria().concluida()).isTrue();
		assertThat(diaria.cronicas().diaria().abates()).isEqualTo(3);
		assertThat(coins.balance(userB)).isEqualTo(1_000L);
		var diariaRetry = cronicas.resgatarDiaria(userB, vB + 1);
		assertThat(diariaRetry.alreadyGranted()).isTrue();
		assertThat(diariaRetry.cronicas().version()).isEqualTo(vB + 1);
		assertThat(coins.balance(userB)).isEqualTo(1_000L);

		String userC = auth.authenticate(usuario("r10_diaria_curta")).userId();
		int vC = seed(userC, node -> node.put("abatesDia", 2));
		ApiException incompleta = catchThrowableOfType(() -> cronicas.resgatarDiaria(userC, vC),
			ApiException.class);
		assertThat(incompleta.status()).isEqualTo(409);
		assertThat(incompleta.code()).isEqualTo("CRONICAS_DIARIA_INCOMPLETA");

		clock.set(INICIO.plus(Duration.ofDays(1)));
		ApiException novoDiaIncompleto = catchThrowableOfType(() -> cronicas.resgatarDiaria(userB, vB + 1),
			ApiException.class);
		assertThat(novoDiaIncompleto.status()).isEqualTo(409);
		assertThat(novoDiaIncompleto.code()).isEqualTo("CRONICAS_DIARIA_INCOMPLETA");
		CronicasView virada = cronicas.estado(userB);
		assertThat(virada.version()).isEqualTo(vB + 1);
		assertThat(virada.diaria().dia()).isEqualTo("2027-01-11");
		assertThat(virada.diaria().abates()).isZero();
		assertThat(virada.diaria().resgatada()).isFalse();
		int vB2 = regravar(userB, vB + 1, node -> {
			node.put("abatesDia", 3);
			node.put("dia", "2027-01-11");
		});
		var segundoDia = cronicas.resgatarDiaria(userB, vB2);
		assertThat(segundoDia.alreadyGranted()).isFalse();
		assertThat(segundoDia.cronicas().version()).isEqualTo(vB2 + 1);
		assertThat(segundoDia.cronicas().diaria().dia()).isEqualTo("2027-01-11");
		assertThat(coins.balance(userB)).isEqualTo(2_000L);

		// Concorrência otimista: duas ações simultâneas com a mesma versão → uma vence, outra 409.
		String userD = auth.authenticate(usuario("r10_conc")).userId();
		int vD = seed(userD, node -> expedicao(node, "clareira", 1, "slime_verde", 16, 0, 0));
		ExecutorService executor = Executors.newFixedThreadPool(2);
		CountDownLatch largada = new CountDownLatch(1);
		try {
			java.util.concurrent.Callable<Object> tarefa = () -> {
				largada.await(5, TimeUnit.SECONDS);
				try {
					return cronicas.acao(userD, vD, "defender", null);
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
				.filter(resultado -> resultado instanceof CronicasView)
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
		assertThat(cronicas.estado(userD).version()).isEqualTo(vD + 1);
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

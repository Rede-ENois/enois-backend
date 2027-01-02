package com.socialcoisa.rede.games.application;

import static com.socialcoisa.rede.games.application.FortalezaCatalogo.COLUNAS;
import static com.socialcoisa.rede.games.application.FortalezaCatalogo.DESAFIO_DIFICULDADE;
import static com.socialcoisa.rede.games.application.FortalezaCatalogo.DESAFIO_ENTRADA_MF;
import static com.socialcoisa.rede.games.application.FortalezaCatalogo.DESAFIO_MAPA;
import static com.socialcoisa.rede.games.application.FortalezaCatalogo.DESAFIO_ONDAS;
import static com.socialcoisa.rede.games.application.FortalezaCatalogo.DESAFIO_OURO;
import static com.socialcoisa.rede.games.application.FortalezaCatalogo.DESAFIO_PREMIO_MF;
import static com.socialcoisa.rede.games.application.FortalezaCatalogo.DESAFIO_VIDA;
import static com.socialcoisa.rede.games.application.FortalezaCatalogo.LINHAS;
import static com.socialcoisa.rede.games.application.FortalezaCatalogo.MAX_EVENTOS_ONDA;
import static com.socialcoisa.rede.games.application.FortalezaCatalogo.MAX_OURO;
import static com.socialcoisa.rede.games.application.FortalezaCatalogo.MAX_TICKS;
import static com.socialcoisa.rede.games.application.FortalezaCatalogo.MAX_TORRES;
import static com.socialcoisa.rede.games.application.FortalezaCatalogo.PASSOS_CENTI;
import static com.socialcoisa.rede.games.application.FortalezaCatalogo.SCHEMA;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.coin.application.port.out.CoinLedgerRepository;
import com.socialcoisa.rede.games.application.ExperienciaPersistentStateService.StateView;
import com.socialcoisa.rede.games.application.FortalezaCatalogo.Celula;
import com.socialcoisa.rede.games.application.FortalezaCatalogo.ConquistaDef;
import com.socialcoisa.rede.games.application.FortalezaCatalogo.Dificuldade;
import com.socialcoisa.rede.games.application.FortalezaCatalogo.EspecDef;
import com.socialcoisa.rede.games.application.FortalezaCatalogo.InimigoDef;
import com.socialcoisa.rede.games.application.FortalezaCatalogo.Mapa;
import com.socialcoisa.rede.games.application.FortalezaCatalogo.Spawn;
import com.socialcoisa.rede.games.application.FortalezaCatalogo.StatsTorre;
import com.socialcoisa.rede.games.application.FortalezaCatalogo.TipoDano;
import com.socialcoisa.rede.games.application.FortalezaCatalogo.TorreDef;
import com.socialcoisa.rede.games.domain.ExperienciaPersistente;
import com.socialcoisa.rede.shared.web.ApiException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Última Fortaleza (Minigames 2.0, jogo 19): tower defense persistente com simulação
 * autoritativa no servidor. A pessoa monta torres entre ondas e o servidor resolve cada onda
 * (spawns, movimento pelo caminho, ataques, lentidão, suporte, curas, invocações de chefe,
 * vazamentos e recompensas). Ouro de partida é recurso interno; Faíscas só saem pelas conquistas
 * (7 no total, uma vez por conta) e pelo prêmio do desafio diário (2 faíscas, entrada opcional de
 * 1 faísca confirmada antes), sempre pelo orçamento oficial de emissão.
 */
@Service
public class FortalezaService {

	public record CelulaView(int x, int y) {
	}

	public record MapaView(String id, int ondas, int vidaBase, int ouroBase, int colunas, int linhas,
			List<CelulaView> caminho) {
	}

	public record TorreView(int id, String tipo, int x, int y, int nivel, int nivelMax, String especializacao,
			Long custoMelhoria, Long custoEspecializacao, List<String> especializacoesDisponiveis,
			long dano, String tipoDano, int cadenciaTicks, int alcance, int areaRaio, int slowPercent,
			int bonusDanoPercent, int bonusCadenciaPercent, long vendaValor) {
	}

	public record PartidaView(String mapa, String dificuldade, String modo, int vida, int vidaMax, long ouro,
			int onda, int ondasTotais, int proximaOnda, long pontuacao, List<TorreView> torres,
			boolean entradaPaga) {
	}

	public record UltimoResultadoView(String mapa, String dificuldade, String modo, long pontuacao, int ondas,
			int ondasTotais, int vida, boolean vitoria, boolean recorde) {
	}

	public record DesafioView(String dia, String mapa, String dificuldade, int ondas, long entradaMf,
			long premioMf, boolean entradaPaga, boolean venceu, boolean resgatado) {
	}

	public record ConquistaView(String id, long recompensaMf, boolean alcancada, boolean resgatada) {
	}

	public record FortalezaView(String game, int version, long servidorEm, String situacao,
			PartidaView partida, UltimoResultadoView ultimoResultado, List<MapaView> mapas,
			DesafioView desafio, List<ConquistaView> conquistas, int melhorOnda) {
	}

	public record EventoOnda(int tick, String tipo, String ref, long valor) {
	}

	public record OndaRelatorio(int onda, int abates, int vazamentos, long ouroGanho, long pontuacaoGanha,
			long danoTotal, int curas, int invocacoes, int vidaRestante, boolean ondaConcluida,
			boolean vitoria, boolean derrota, List<EventoOnda> eventos) {
	}

	public record OndaResultado(OndaRelatorio relatorio, FortalezaView fortaleza) {
	}

	public record ResgateResult(long amountMf, boolean alreadyGranted, FortalezaView fortaleza) {
	}

	public record RankingEntryView(int rank, String username, String name, int pontuacao, int ondas,
			boolean vitoria) {
	}

	public record RankingView(String mapa, String dificuldade, List<RankingEntryView> entries) {
	}

	private static final int RANKING_LIMIT = 20;

	private static final class TorreEstado {
		int id;
		String tipo;
		int x;
		int y;
		int nivel;
		String especializacao;
	}

	private static final class Partida {
		String mapa;
		String dificuldade;
		String modo;
		long seed;
		int vida;
		int vidaMax;
		long ouro;
		int onda;
		int ondasTotais;
		long pontuacao;
		int proximoIdTorre;
		final List<TorreEstado> torres = new ArrayList<>();
		boolean entradaPaga;
	}

	private static final class UltimoResultado {
		String mapa;
		String dificuldade;
		String modo;
		long pontuacao;
		int ondas;
		int ondasTotais;
		int vida;
		boolean vitoria;
		boolean recorde;
	}

	private static final class Estado {
		Partida partida;
		UltimoResultado ultimoResultado;
		int melhorOnda;
		final Set<String> vitorias = new LinkedHashSet<>();
		final Set<String> conquistasResgatadas = new LinkedHashSet<>();
		String desafioDia = "";
		boolean desafioEntradaPaga;
		boolean desafioVenceu;
		boolean desafioResgatado;
		long rngEstado;
	}

	private static final class InimigoRuntime {
		int instanciaId;
		InimigoDef def;
		long hp;
		long hpMax;
		int pos;
		int spawnTick;
		int slowPercent;
		int slowAteTick;
		boolean invocou;
		int velocidade;
		long recompensa;
	}

	private static final class TorreRuntime {
		TorreEstado estado;
		StatsTorre stats;
		int cx;
		int cy;
		int danoEfetivo;
		int cadenciaEfetiva;
		int cooldown;
	}

	private static final class Simulacao {
		int vidaRestante;
		int abates;
		int vazamentos;
		long ouroGanho;
		long pontuacaoGanha;
		long danoTotal;
		int curas;
		int invocacoes;
		boolean ondaConcluida;
		boolean derrota;
		final List<EventoOnda> eventos = new ArrayList<>();
	}

	private record Sessao(Estado estado, int version) {
	}

	private final ExperienciaPersistentStateService states;
	private final ExperienciaEmissionService emissions;
	private final CoinService coins;
	private final JdbcTemplate jdbc;
	private final ObjectMapper mapper;
	private final Clock clock;

	public FortalezaService(ExperienciaPersistentStateService states, ExperienciaEmissionService emissions,
			CoinService coins, JdbcTemplate jdbc, ObjectMapper mapper, Clock clock) {
		this.states = states;
		this.emissions = emissions;
		this.coins = coins;
		this.jdbc = jdbc;
		this.mapper = mapper;
		this.clock = clock;
	}

	/** Leitura do estado; a primeira leitura cria o documento (versão 1). */
	@Transactional
	public FortalezaView estado(String userId) {
		Instant now = clock.instant();
		String hoje = hoje(now);
		StateView salvo = states.get(userId, ExperienciaPersistente.FORTALEZA);
		Estado e = carregar(userId, salvo.state(), now, hoje);
		int versao = salvo.version();
		if (versao == 0) {
			try {
				versao = states.save(userId, ExperienciaPersistente.FORTALEZA, 0, serializar(e)).version();
			}
			catch (ApiException corrida) {
				if (!"EXPERIENCIA_ESTADO_CONFLITO".equals(corrida.code())) {
					throw corrida;
				}
				salvo = states.get(userId, ExperienciaPersistente.FORTALEZA);
				e = carregar(userId, salvo.state(), now, hoje);
				versao = salvo.version();
			}
		}
		return view(e, versao, now);
	}

	@Transactional
	public FortalezaView iniciarPartida(String userId, int expectedVersion, String mapaId,
			String dificuldadeId) {
		Mapa mapa = FortalezaCatalogo.mapa(mapaId)
			.orElseThrow(() -> new ApiException(400, "FORTALEZA_MAPA_DESCONHECIDO", "Mapa desconhecido."));
		Dificuldade dificuldade = Dificuldade.porId(dificuldadeId)
			.orElseThrow(() -> new ApiException(400, "FORTALEZA_DIFICULDADE_DESCONHECIDA",
				"Dificuldade desconhecida."));
		Instant now = clock.instant();
		Estado e = abrir(userId, now).estado();
		exigirSemPartida(e);
		long seed = proximoRandom(e);
		iniciarPartidaInterna(e, mapa, dificuldade, "campanha", seed, false, mapa.ondas(),
			FortalezaCatalogo.vidaInicial(mapa, dificuldade),
			FortalezaCatalogo.ouroInicial(mapa, dificuldade));
		return gravar(userId, expectedVersion, now, e);
	}

	@Transactional
	public FortalezaView iniciarDesafio(String userId, int expectedVersion, Integer entradaFaiscas,
			Boolean confirmarEntrada) {
		int entrada = entradaFaiscas == null ? 0 : entradaFaiscas;
		if (entrada != 0 && entrada != 1) {
			throw new ApiException(400, "FORTALEZA_ENTRADA_INVALIDA", "Entrada do desafio invalida.");
		}
		Instant now = clock.instant();
		String hoje = hoje(now);
		Estado e = abrir(userId, now).estado();
		exigirSemPartida(e);
		Mapa mapa = FortalezaCatalogo.mapa(DESAFIO_MAPA).orElseThrow();
		Dificuldade dificuldade = Dificuldade.porId(DESAFIO_DIFICULDADE).orElseThrow();
		if (entrada == 1 && !e.desafioEntradaPaga) {
			if (!Boolean.TRUE.equals(confirmarEntrada)) {
				throw new ApiException(400, "FORTALEZA_ENTRADA_NAO_CONFIRMADA",
					"Confirme a entrada em Faiscas antes de iniciar o desafio.");
			}
			if (coins.balance(userId) < DESAFIO_ENTRADA_MF) {
				throw new ApiException(400, "FORTALEZA_FAISCAS_INSUFICIENTES",
					"Saldo de Faiscas insuficiente para a entrada do desafio.");
			}
			cobrarEntrada(userId, hoje);
			e.desafioEntradaPaga = true;
		}
		iniciarPartidaInterna(e, mapa, dificuldade, "desafio", FortalezaCatalogo.seedDesafio(hoje),
			e.desafioEntradaPaga, DESAFIO_ONDAS, DESAFIO_VIDA, (long) DESAFIO_OURO);
		return gravar(userId, expectedVersion, now, e);
	}

	@Transactional
	public FortalezaView construirTorre(String userId, int expectedVersion, String tipo, Integer x, Integer y) {
		TorreDef def = FortalezaCatalogo.torre(tipo)
			.orElseThrow(() -> new ApiException(400, "FORTALEZA_TORRE_DESCONHECIDA", "Torre desconhecida."));
		Instant now = clock.instant();
		Estado e = abrir(userId, now).estado();
		Partida p = exigirPartida(e);
		if (x == null || y == null || x < 0 || x >= COLUNAS || y < 0 || y >= LINHAS) {
			throw new ApiException(400, "FORTALEZA_POSICAO_INVALIDA", "Posicao fora do tabuleiro.");
		}
		Mapa mapa = FortalezaCatalogo.mapa(p.mapa).orElseThrow();
		if (mapa.noCaminho(x, y)) {
			throw new ApiException(400, "FORTALEZA_POSICAO_INVALIDA", "Nao e possivel construir no caminho.");
		}
		for (TorreEstado torre : p.torres) {
			if (torre.x == x && torre.y == y) {
				throw new ApiException(400, "FORTALEZA_POSICAO_INVALIDA", "Ja existe uma torre nesta casa.");
			}
		}
		if (p.torres.size() >= MAX_TORRES) {
			throw new ApiException(400, "FORTALEZA_LIMITE_TORRES", "Limite de torres da partida atingido.");
		}
		if (p.ouro < def.custo()) {
			throw new ApiException(400, "FORTALEZA_OURO_INSUFICIENTE", "Ouro insuficiente para construir.");
		}
		p.ouro -= def.custo();
		TorreEstado torre = new TorreEstado();
		torre.id = p.proximoIdTorre++;
		torre.tipo = def.id();
		torre.x = x;
		torre.y = y;
		torre.nivel = 1;
		torre.especializacao = null;
		p.torres.add(torre);
		return gravar(userId, expectedVersion, now, e);
	}

	@Transactional
	public FortalezaView melhorarTorre(String userId, int expectedVersion, Integer torreId) {
		Instant now = clock.instant();
		Estado e = abrir(userId, now).estado();
		Partida p = exigirPartida(e);
		TorreEstado torre = acharTorre(p, torreId);
		TorreDef def = FortalezaCatalogo.torre(torre.tipo).orElseThrow();
		if (torre.nivel >= def.nivelMaximo()) {
			throw new ApiException(409, "FORTALEZA_TORRE_NIVEL_MAXIMO", "Torre ja esta no nivel maximo.");
		}
		long custo = def.custoMelhoria(torre.nivel);
		if (p.ouro < custo) {
			throw new ApiException(400, "FORTALEZA_OURO_INSUFICIENTE", "Ouro insuficiente para melhorar.");
		}
		p.ouro -= custo;
		torre.nivel += 1;
		return gravar(userId, expectedVersion, now, e);
	}

	@Transactional
	public FortalezaView especializarTorre(String userId, int expectedVersion, Integer torreId,
			String especializacaoId) {
		Instant now = clock.instant();
		Estado e = abrir(userId, now).estado();
		Partida p = exigirPartida(e);
		TorreEstado torre = acharTorre(p, torreId);
		TorreDef def = FortalezaCatalogo.torre(torre.tipo).orElseThrow();
		EspecDef espec = def.especializacao(especializacaoId)
			.orElseThrow(() -> new ApiException(400, "FORTALEZA_ESPECIALIZACAO_DESCONHECIDA",
				"Especializacao desconhecida para esta torre."));
		if (torre.nivel < def.nivelMaximo()) {
			throw new ApiException(409, "FORTALEZA_TORRE_SEM_NIVEL",
				"Melhore a torre ate o nivel maximo antes de especializar.");
		}
		if (torre.especializacao != null) {
			throw new ApiException(409, "FORTALEZA_TORRE_JA_ESPECIALIZADA", "Torre ja especializada.");
		}
		if (p.ouro < espec.custo()) {
			throw new ApiException(400, "FORTALEZA_OURO_INSUFICIENTE", "Ouro insuficiente para especializar.");
		}
		p.ouro -= espec.custo();
		torre.especializacao = espec.id();
		return gravar(userId, expectedVersion, now, e);
	}

	@Transactional
	public FortalezaView venderTorre(String userId, int expectedVersion, Integer torreId) {
		Instant now = clock.instant();
		Estado e = abrir(userId, now).estado();
		Partida p = exigirPartida(e);
		TorreEstado torre = acharTorre(p, torreId);
		TorreDef def = FortalezaCatalogo.torre(torre.tipo).orElseThrow();
		long reembolso = FortalezaCatalogo.valorVenda(def, torre.nivel, torre.especializacao);
		p.ouro = Math.min(MAX_OURO, p.ouro + reembolso);
		p.torres.remove(torre);
		return gravar(userId, expectedVersion, now, e);
	}

	@Transactional
	public FortalezaView abandonar(String userId, int expectedVersion) {
		Instant now = clock.instant();
		Estado e = abrir(userId, now).estado();
		exigirPartida(e);
		e.partida = null;
		e.ultimoResultado = null;
		return gravar(userId, expectedVersion, now, e);
	}

	@Transactional
	public OndaResultado iniciarOnda(String userId, int expectedVersion) {
		Instant now = clock.instant();
		String hoje = hoje(now);
		Sessao s = abrir(userId, now);
		Estado e = s.estado();
		Partida p = exigirPartida(e);
		int onda = p.onda + 1;
		if (onda > p.ondasTotais) {
			throw new ApiException(409, "FORTALEZA_SEM_PARTIDA", "A partida ja terminou.");
		}
		Mapa mapa = FortalezaCatalogo.mapa(p.mapa).orElseThrow();
		Dificuldade dificuldade = Dificuldade.porId(p.dificuldade).orElseThrow();
		List<Spawn> spawns = FortalezaCatalogo.gerarOnda(p.mapa, p.dificuldade, onda, p.seed, p.ondasTotais);
		Simulacao sim = simular(p, mapa, dificuldade, onda, spawns);
		p.vida = sim.vidaRestante;
		p.ouro = Math.min(MAX_OURO, p.ouro + sim.ouroGanho);
		p.pontuacao += sim.pontuacaoGanha;
		boolean vitoria = false;
		boolean derrota = sim.derrota || !sim.ondaConcluida;
		if (sim.ondaConcluida) {
			p.onda = onda;
			e.melhorOnda = Math.max(e.melhorOnda, p.onda);
			if (onda >= p.ondasTotais) {
				vitoria = true;
				long bonus = p.vida * 30L;
				p.pontuacao += bonus;
				sim.pontuacaoGanha += bonus;
			}
		}
		if (vitoria || derrota) {
			finalizarPartida(userId, e, p, vitoria, now);
		}
		StateView gravado = states.save(userId, ExperienciaPersistente.FORTALEZA, expectedVersion,
			serializar(e));
		OndaRelatorio relatorio = new OndaRelatorio(onda, sim.abates, sim.vazamentos, sim.ouroGanho,
			sim.pontuacaoGanha, sim.danoTotal, sim.curas, sim.invocacoes, p.vida, sim.ondaConcluida,
			vitoria, derrota && !vitoria, sim.eventos);
		return new OndaResultado(relatorio, view(e, gravado.version(), now));
	}

	@Transactional
	public ResgateResult resgatarConquista(String userId, int expectedVersion, String conquistaId) {
		ConquistaDef conquista = FortalezaCatalogo.conquista(conquistaId)
			.orElseThrow(() -> new ApiException(400, "FORTALEZA_CONQUISTA_DESCONHECIDA",
				"Conquista desconhecida."));
		Instant now = clock.instant();
		Sessao s = abrir(userId, now);
		Estado e = s.estado();
		String ref = "conquista:" + conquista.id();
		String mensagem = "Conquista da Ultima Fortaleza: " + conquista.id();
		if (e.conquistasResgatadas.contains(conquista.id())) {
			var grant = emissions.grant(userId, ExperienciaPersistente.FORTALEZA, conquista.recompensaMf(),
				ref, mensagem);
			return new ResgateResult(grant.amountMf(), true, view(e, s.version(), now));
		}
		if (!alcancada(conquista.id(), e)) {
			throw new ApiException(409, "FORTALEZA_CONQUISTA_NAO_ALCANCADA",
				"Conquista ainda nao alcancada.");
		}
		var grant = emissions.grant(userId, ExperienciaPersistente.FORTALEZA, conquista.recompensaMf(), ref,
			mensagem);
		e.conquistasResgatadas.add(conquista.id());
		StateView gravado = states.save(userId, ExperienciaPersistente.FORTALEZA, expectedVersion,
			serializar(e));
		return new ResgateResult(grant.amountMf(), grant.alreadyGranted(), view(e, gravado.version(), now));
	}

	@Transactional
	public ResgateResult resgatarDesafio(String userId, int expectedVersion) {
		Instant now = clock.instant();
		String hoje = hoje(now);
		Sessao s = abrir(userId, now);
		Estado e = s.estado();
		String ref = "desafio:" + hoje;
		String mensagem = "Premio do desafio da Ultima Fortaleza: " + hoje;
		if (!e.desafioEntradaPaga) {
			throw new ApiException(409, "FORTALEZA_DESAFIO_SEM_ENTRADA",
				"O desafio de hoje nao teve entrada paga.");
		}
		if (e.desafioResgatado) {
			var grant = emissions.grant(userId, ExperienciaPersistente.FORTALEZA, DESAFIO_PREMIO_MF, ref,
				mensagem);
			return new ResgateResult(grant.amountMf(), true, view(e, s.version(), now));
		}
		if (!e.desafioVenceu) {
			throw new ApiException(409, "FORTALEZA_DESAFIO_NAO_VENCIDO", "Vença o desafio de hoje primeiro.");
		}
		var grant = emissions.grant(userId, ExperienciaPersistente.FORTALEZA, DESAFIO_PREMIO_MF, ref,
			mensagem);
		e.desafioResgatado = true;
		StateView gravado = states.save(userId, ExperienciaPersistente.FORTALEZA, expectedVersion,
			serializar(e));
		return new ResgateResult(grant.amountMf(), grant.alreadyGranted(), view(e, gravado.version(), now));
	}

	public RankingView ranking(String mapaId, String dificuldadeId) {
		Mapa mapa = FortalezaCatalogo.mapa(mapaId)
			.orElseThrow(() -> new ApiException(400, "FORTALEZA_MAPA_DESCONHECIDO", "Mapa desconhecido."));
		Dificuldade dificuldade = Dificuldade.porId(dificuldadeId)
			.orElseThrow(() -> new ApiException(400, "FORTALEZA_DIFICULDADE_DESCONHECIDA",
				"Dificuldade desconhecida."));
		List<RankingEntryView> entries = jdbc.query("""
			select u.username, u.name, s.pontuacao, s.ondas, s.vitoria
			from experiencia_fortaleza_scores s join users u on u.id = s.user_id
			where s.mapa = ? and s.dificuldade = ? and s.pontuacao > 0
			order by s.pontuacao desc, s.achieved_at asc, s.user_id asc
			limit ?
			""", (rs, rowNum) -> new RankingEntryView(rowNum + 1, rs.getString("username"), rs.getString("name"),
				rs.getInt("pontuacao"), rs.getInt("ondas"), rs.getBoolean("vitoria")),
			mapa.id(), dificuldade.id(), RANKING_LIMIT);
		return new RankingView(mapa.id(), dificuldade.id(), entries);
	}

	private void finalizarPartida(String userId, Estado e, Partida p, boolean vitoria, Instant now) {
		int ondasConcluidas = vitoria ? p.ondasTotais : p.onda;
		int pontuacaoInt = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, p.pontuacao));
		boolean recorde = registrarPontuacao(userId, p.mapa, p.dificuldade, pontuacaoInt, ondasConcluidas,
			vitoria, now);
		UltimoResultado resultado = new UltimoResultado();
		resultado.mapa = p.mapa;
		resultado.dificuldade = p.dificuldade;
		resultado.modo = p.modo;
		resultado.pontuacao = p.pontuacao;
		resultado.ondas = ondasConcluidas;
		resultado.ondasTotais = p.ondasTotais;
		resultado.vida = p.vida;
		resultado.vitoria = vitoria;
		resultado.recorde = recorde;
		e.ultimoResultado = resultado;
		e.melhorOnda = Math.max(e.melhorOnda, ondasConcluidas);
		if ("campanha".equals(p.modo)) {
			if (vitoria) {
				e.vitorias.add(p.mapa + ":" + p.dificuldade);
			}
		}
		else if ("desafio".equals(p.modo) && vitoria && e.desafioEntradaPaga) {
			e.desafioVenceu = true;
		}
		e.partida = null;
	}

	private boolean registrarPontuacao(String userId, String mapa, String dificuldade, int pontuacao,
			int ondas, boolean vitoria, Instant now) {
		if (pontuacao <= 0) {
			return false;
		}
		Timestamp ts = Timestamp.from(now);
		List<int[]> existentes = jdbc.query("""
			select pontuacao, ondas, vitoria from experiencia_fortaleza_scores
			where user_id = ? and mapa = ? and dificuldade = ?
			""", (rs, rowNum) -> new int[] { rs.getInt("pontuacao"), rs.getInt("ondas"),
				rs.getBoolean("vitoria") ? 1 : 0 }, userId, mapa, dificuldade);
		if (existentes.isEmpty()) {
			try {
				jdbc.update("""
					insert into experiencia_fortaleza_scores
					(user_id, mapa, dificuldade, pontuacao, ondas, vitoria, achieved_at, updated_at)
					values (?, ?, ?, ?, ?, ?, ?, ?)
					""", userId, mapa, dificuldade, pontuacao, ondas, vitoria, ts, ts);
				return true;
			}
			catch (DataIntegrityViolationException raced) {
				existentes = jdbc.query("""
					select pontuacao, ondas, vitoria from experiencia_fortaleza_scores
					where user_id = ? and mapa = ? and dificuldade = ?
					""", (rs, rowNum) -> new int[] { rs.getInt("pontuacao"), rs.getInt("ondas"),
						rs.getBoolean("vitoria") ? 1 : 0 }, userId, mapa, dificuldade);
				if (existentes.isEmpty()) {
					return false;
				}
			}
		}
		int atualPontuacao = existentes.get(0)[0];
		int atualOndas = existentes.get(0)[1];
		boolean atualVitoria = existentes.get(0)[2] == 1;
		if (pontuacao > atualPontuacao) {
			jdbc.update("""
				update experiencia_fortaleza_scores
				set pontuacao = ?, ondas = ?, vitoria = ?, achieved_at = ?, updated_at = ?
				where user_id = ? and mapa = ? and dificuldade = ?
				""", pontuacao, ondas, vitoria, ts, ts, userId, mapa, dificuldade);
			return true;
		}
		if (pontuacao == atualPontuacao && (ondas > atualOndas || (vitoria && !atualVitoria))) {
			jdbc.update("""
				update experiencia_fortaleza_scores
				set ondas = ?, vitoria = ?, updated_at = ?
				where user_id = ? and mapa = ? and dificuldade = ?
				""", Math.max(ondas, atualOndas), vitoria || atualVitoria, ts, userId, mapa, dificuldade);
		}
		return false;
	}

	private long cobrarEntrada(String userId, String hoje) {
		String ref = "experiencias:fortaleza:desafio:" + hoje + ":entrada:" + userId;
		long ja = coins.lossOf(userId, ref);
		if (ja > 0) {
			return ja;
		}
		try {
			return coins.loseToTreasury(userId, DESAFIO_ENTRADA_MF, ref,
				"Entrada no desafio diario da Ultima Fortaleza: " + hoje);
		}
		catch (CoinLedgerRepository.DuplicateEntry raced) {
			return coins.lossOf(userId, ref);
		}
	}

	private static void iniciarPartidaInterna(Estado e, Mapa mapa, Dificuldade dificuldade, String modo,
			long seed, boolean entradaPaga, int ondasTotais, int vidaMax, long ouroInicial) {
		Partida p = new Partida();
		p.mapa = mapa.id();
		p.dificuldade = dificuldade.id();
		p.modo = modo;
		p.seed = seed;
		p.vidaMax = vidaMax;
		p.vida = vidaMax;
		p.ouro = ouroInicial;
		p.onda = 0;
		p.ondasTotais = ondasTotais;
		p.pontuacao = 0L;
		p.proximoIdTorre = 1;
		p.entradaPaga = entradaPaga;
		e.partida = p;
		e.ultimoResultado = null;
	}

	private Simulacao simular(Partida p, Mapa mapa, Dificuldade dificuldade, int onda,
			List<Spawn> spawns) {
		Simulacao sim = new Simulacao();
		sim.vidaRestante = p.vida;
		List<TorreRuntime> torres = prepararTorres(p);
		List<InimigoRuntime> inimigos = new ArrayList<>();
		int[] proximaInstancia = { 1 };
		int spawnIdx = 0;
		int comprimento = mapa.comprimentoCenti();
		List<Celula> caminho = mapa.caminho();
		int ultimoTick = 0;
		if (!spawns.isEmpty()) {
			ultimoTick = spawns.get(spawns.size() - 1).tick();
		}
		int limiteTicks = Math.min(MAX_TICKS, ultimoTick + 4000);
		boolean encerrada = false;
		for (int tick = 0; tick <= limiteTicks && !encerrada; tick++) {
			while (spawnIdx < spawns.size() && spawns.get(spawnIdx).tick() <= tick) {
				Spawn spawn = spawns.get(spawnIdx++);
				InimigoDef def = FortalezaCatalogo.inimigo(spawn.inimigoId()).orElseThrow();
				InimigoRuntime novo = criarInimigo(def, onda, dificuldade, 0, tick, proximaInstancia[0]++);
				inimigos.add(novo);
			}
			if (tick > 0) {
				List<InimigoRuntime> vazados = new ArrayList<>();
				for (InimigoRuntime inimigo : inimigos) {
					if (inimigo.spawnTick >= tick || inimigo.hp <= 0) {
						continue;
					}
					int velocidade = inimigo.velocidade;
					if (!inimigo.def.imuneLentidao() && inimigo.slowAteTick > tick) {
						velocidade = Math.max(1, velocidade * (100 - inimigo.slowPercent) / 100);
					}
					inimigo.pos += velocidade;
					if (inimigo.pos >= comprimento) {
						vazados.add(inimigo);
					}
				}
				for (InimigoRuntime vazado : vazados) {
					inimigos.remove(vazado);
					sim.vazamentos += 1;
					sim.vidaRestante -= 1;
					adicionarEvento(sim, tick, "vazamento", vazado.def.id(), 1L);
					if (sim.vidaRestante <= 0) {
						sim.vidaRestante = 0;
						sim.derrota = true;
						encerrada = true;
						break;
					}
				}
				if (encerrada) {
					break;
				}
				aplicarCuras(inimigos, tick, caminho, sim);
			}
			for (TorreRuntime torre : torres) {
				if (torre.cooldown > 0) {
					torre.cooldown -= 1;
				}
			}
			for (TorreRuntime torre : torres) {
				if (torre.cooldown > 0) {
					continue;
				}
				InimigoRuntime alvo = escolherAlvo(torre, inimigos, caminho);
				if (alvo == null) {
					continue;
				}
				torre.cooldown = torre.cadenciaEfetiva;
				disparar(torre, alvo, inimigos, caminho, tick, onda, dificuldade, sim, proximaInstancia);
				removerMortos(inimigos, tick, sim);
			}
			if (sim.vidaRestante <= 0) {
				sim.derrota = true;
				encerrada = true;
				break;
			}
			if (spawnIdx >= spawns.size() && inimigos.isEmpty()) {
				sim.ondaConcluida = true;
				encerrada = true;
			}
		}
		if (!sim.derrota && !sim.ondaConcluida) {
			sim.derrota = true;
		}
		return sim;
	}

	private List<TorreRuntime> prepararTorres(Partida p) {
		List<TorreRuntime> atacantes = new ArrayList<>();
		List<TorreRuntime> suportes = new ArrayList<>();
		for (TorreEstado estado : p.torres) {
			TorreDef def = FortalezaCatalogo.torre(estado.tipo).orElse(null);
			if (def == null) {
				continue;
			}
			StatsTorre stats = FortalezaCatalogo.statsTorre(def, estado.nivel, estado.especializacao);
			if (stats.tipoDano() == TipoDano.SUPORTE) {
				TorreRuntime rt = new TorreRuntime();
				rt.estado = estado;
				rt.stats = stats;
				rt.cx = estado.x * PASSOS_CENTI + PASSOS_CENTI / 2;
				rt.cy = estado.y * PASSOS_CENTI + PASSOS_CENTI / 2;
				suportes.add(rt);
			}
			else {
				TorreRuntime rt = new TorreRuntime();
				rt.estado = estado;
				rt.stats = stats;
				rt.cx = estado.x * PASSOS_CENTI + PASSOS_CENTI / 2;
				rt.cy = estado.y * PASSOS_CENTI + PASSOS_CENTI / 2;
				atacantes.add(rt);
			}
		}
		for (TorreRuntime torre : atacantes) {
			int bonusDano = 0;
			int bonusCadencia = 0;
			for (TorreRuntime suporte : suportes) {
				long alcance = (long) suporte.stats.alcance() * 10L;
				long dx = suporte.cx - torre.cx;
				long dy = suporte.cy - torre.cy;
				if (dx * dx + dy * dy <= alcance * alcance) {
					bonusDano += suporte.stats.bonusDanoPercent();
					bonusCadencia += suporte.stats.bonusCadenciaPercent();
				}
			}
			bonusDano = Math.min(100, bonusDano);
			bonusCadencia = Math.min(60, bonusCadencia);
			torre.danoEfetivo = (int) Math.max(1L, torre.stats.dano() * (100 + bonusDano) / 100L);
			torre.cadenciaEfetiva = Math.max(2, torre.stats.cadencia() * (100 - bonusCadencia) / 100);
			torre.cooldown = 0;
		}
		return atacantes;
	}

	private static InimigoRuntime criarInimigo(InimigoDef def, int onda, Dificuldade dificuldade, int pos,
			int tick, int instanciaId) {
		InimigoRuntime inimigo = new InimigoRuntime();
		inimigo.instanciaId = instanciaId;
		inimigo.def = def;
		inimigo.hpMax = FortalezaCatalogo.hpInicial(def, onda, dificuldade);
		inimigo.hp = inimigo.hpMax;
		inimigo.pos = pos;
		inimigo.spawnTick = tick;
		inimigo.slowPercent = 0;
		inimigo.slowAteTick = 0;
		inimigo.invocou = false;
		inimigo.velocidade = FortalezaCatalogo.velocidadeInicial(def, dificuldade);
		inimigo.recompensa = FortalezaCatalogo.recompensaInicial(def, dificuldade);
		return inimigo;
	}

	private void aplicarCuras(List<InimigoRuntime> inimigos, int tick, List<Celula> caminho, Simulacao sim) {
		for (InimigoRuntime curador : inimigos) {
			if (curador.hp <= 0 || curador.def.curaValor() <= 0 || curador.def.curaIntervaloTicks() <= 0
					|| tick % curador.def.curaIntervaloTicks() != 0) {
				continue;
			}
			int[] pontoCurador = pontoInimigo(caminho, curador.pos);
			long raio2 = (long) curador.def.curaRaio() * curador.def.curaRaio();
			int totalCurado = 0;
			for (InimigoRuntime outro : inimigos) {
				if (outro == curador || outro.hp <= 0 || outro.hp >= outro.hpMax) {
					continue;
				}
				int[] pontoOutro = pontoInimigo(caminho, outro.pos);
				long dx = pontoOutro[0] - pontoCurador[0];
				long dy = pontoOutro[1] - pontoCurador[1];
				if (dx * dx + dy * dy <= raio2) {
					int cura = (int) Math.min(curador.def.curaValor(), outro.hpMax - outro.hp);
					outro.hp += cura;
					totalCurado += cura;
				}
			}
			if (totalCurado > 0) {
				sim.curas += totalCurado;
				adicionarEvento(sim, tick, "cura", curador.def.id(), totalCurado);
			}
		}
	}

	private static int[] pontoInimigo(List<Celula> caminho, int pos) {
		int total = (caminho.size() - 1) * PASSOS_CENTI;
		int limitado = Math.max(0, Math.min(total, pos));
		int segmento = Math.min(limitado / PASSOS_CENTI, caminho.size() - 2);
		int resto = limitado - segmento * PASSOS_CENTI;
		Celula a = caminho.get(segmento);
		Celula b = caminho.get(segmento + 1);
		int px = a.x() * PASSOS_CENTI + PASSOS_CENTI / 2 + (b.x() - a.x()) * resto;
		int py = a.y() * PASSOS_CENTI + PASSOS_CENTI / 2 + (b.y() - a.y()) * resto;
		return new int[] { px, py };
	}

	private static InimigoRuntime escolherAlvo(TorreRuntime torre, List<InimigoRuntime> inimigos,
			List<Celula> caminho) {
		long alcance = (long) torre.stats.alcance() * 10L;
		long alcance2 = alcance * alcance;
		InimigoRuntime melhor = null;
		for (InimigoRuntime inimigo : inimigos) {
			if (inimigo.hp <= 0) {
				continue;
			}
			int[] ponto = pontoInimigo(caminho, inimigo.pos);
			long dx = ponto[0] - torre.cx;
			long dy = ponto[1] - torre.cy;
			if (dx * dx + dy * dy <= alcance2) {
				if (melhor == null || inimigo.pos > melhor.pos
						|| (inimigo.pos == melhor.pos && inimigo.instanciaId < melhor.instanciaId)) {
					melhor = inimigo;
				}
			}
		}
		return melhor;
	}

	private void disparar(TorreRuntime torre, InimigoRuntime alvo, List<InimigoRuntime> inimigos,
			List<Celula> caminho, int tick, int onda, Dificuldade dificuldade, Simulacao sim,
			int[] proximaInstancia) {
		List<InimigoRuntime> atingidos = new ArrayList<>();
		atingidos.add(alvo);
		if (torre.stats.area() > 0) {
			long area = (long) torre.stats.area() * 10L;
			long area2 = area * area;
			int[] pontoAlvo = pontoInimigo(caminho, alvo.pos);
			for (InimigoRuntime inimigo : inimigos) {
				if (inimigo == alvo || inimigo.hp <= 0) {
					continue;
				}
				int[] ponto = pontoInimigo(caminho, inimigo.pos);
				long dx = ponto[0] - pontoAlvo[0];
				long dy = ponto[1] - pontoAlvo[1];
				if (dx * dx + dy * dy <= area2) {
					atingidos.add(inimigo);
				}
			}
		}
		List<InimigoRuntime> invocados = new ArrayList<>();
		for (InimigoRuntime inimigo : atingidos) {
			int resistencia = torre.stats.tipoDano() == TipoDano.FISICO ? inimigo.def.resFisica()
					: inimigo.def.resMagica();
			long dano = Math.max(1L, torre.danoEfetivo * (100 - resistencia) / 100L);
			inimigo.hp -= dano;
			sim.danoTotal += dano;
			if (torre.stats.tipoDano() == TipoDano.MAGICO && torre.stats.slowPercent() > 0
					&& !inimigo.def.imuneLentidao()) {
				if (inimigo.slowAteTick <= tick) {
					inimigo.slowPercent = torre.stats.slowPercent();
					inimigo.slowAteTick = tick + torre.stats.slowTicks();
				}
				else if (torre.stats.slowPercent() >= inimigo.slowPercent) {
					inimigo.slowPercent = torre.stats.slowPercent();
					inimigo.slowAteTick = Math.max(inimigo.slowAteTick, tick + torre.stats.slowTicks());
				}
			}
			if (inimigo.hp > 0 && !inimigo.invocou && inimigo.def.invocaEmMetadePercent() > 0
					&& inimigo.hp * 100L <= inimigo.hpMax * inimigo.def.invocaEmMetadePercent()) {
				inimigo.invocou = true;
				InimigoDef invocadoDef = FortalezaCatalogo.inimigo(inimigo.def.invocaId()).orElse(null);
				if (invocadoDef != null) {
					for (int i = 0; i < inimigo.def.invocaQtd(); i++) {
						InimigoRuntime novo = criarInimigo(invocadoDef, onda, dificuldade, inimigo.pos, tick,
							proximaInstancia[0]++);
						invocados.add(novo);
					}
					sim.invocacoes += 1;
					adicionarEvento(sim, tick, "invocacao", invocadoDef.id(), inimigo.def.invocaQtd());
				}
			}
		}
		inimigos.addAll(invocados);
	}

	private void removerMortos(List<InimigoRuntime> inimigos, int tick, Simulacao sim) {
		List<InimigoRuntime> mortos = new ArrayList<>();
		for (InimigoRuntime inimigo : inimigos) {
			if (inimigo.hp <= 0) {
				mortos.add(inimigo);
			}
		}
		for (InimigoRuntime morto : mortos) {
			inimigos.remove(morto);
			sim.abates += 1;
			sim.ouroGanho += morto.recompensa;
			sim.pontuacaoGanha += morto.def.pontuacao();
			adicionarEvento(sim, tick, "abate", morto.def.id(), morto.def.pontuacao());
		}
	}

	private static void adicionarEvento(Simulacao sim, int tick, String tipo, String ref, long valor) {
		if (sim.eventos.size() < MAX_EVENTOS_ONDA) {
			sim.eventos.add(new EventoOnda(tick, tipo, ref, valor));
		}
	}

	private static TorreEstado acharTorre(Partida p, Integer torreId) {
		if (torreId != null) {
			for (TorreEstado torre : p.torres) {
				if (torre.id == torreId) {
					return torre;
				}
			}
		}
		throw new ApiException(409, "FORTALEZA_TORRE_NAO_ENCONTRADA", "Torre nao encontrada na partida.");
	}

	private static void exigirSemPartida(Estado e) {
		if (e.partida != null) {
			throw new ApiException(409, "FORTALEZA_PARTIDA_ATIVA",
				"Termine ou abandone a partida em andamento antes de comecar outra.");
		}
	}

	private static Partida exigirPartida(Estado e) {
		if (e.partida == null) {
			throw new ApiException(409, "FORTALEZA_SEM_PARTIDA", "Nao ha partida em andamento.");
		}
		return e.partida;
	}

	private static boolean alcancada(String conquistaId, Estado e) {
		return switch (conquistaId) {
			case "conquista_onda_10" -> e.melhorOnda >= 10;
			case "conquista_vitoria_vau" -> venceuMapa(e, "vau_do_rio");
			case "conquista_vitoria_serpentina" -> venceuMapa(e, "serpentina");
			case "conquista_vitoria_muralha" -> venceuMapa(e, "ultima_muralha");
			case "conquista_lenda" -> venceuDificil(e);
			default -> false;
		};
	}

	private static boolean venceuMapa(Estado e, String mapaId) {
		for (String vitoria : e.vitorias) {
			if (vitoria.startsWith(mapaId + ":")) {
				return true;
			}
		}
		return false;
	}

	private static boolean venceuDificil(Estado e) {
		for (String vitoria : e.vitorias) {
			if (vitoria.endsWith(":dificil")) {
				return true;
			}
		}
		return false;
	}

	private FortalezaView view(Estado e, int version, Instant now) {
		String situacao = e.partida != null ? "ativa"
				: e.ultimoResultado != null ? (e.ultimoResultado.vitoria ? "vitoria" : "derrota") : "ocioso";
		PartidaView partidaView = e.partida == null ? null : partidaView(e.partida);
		UltimoResultadoView ultimoView = e.ultimoResultado == null ? null
				: new UltimoResultadoView(e.ultimoResultado.mapa, e.ultimoResultado.dificuldade,
					e.ultimoResultado.modo, e.ultimoResultado.pontuacao, e.ultimoResultado.ondas,
					e.ultimoResultado.ondasTotais, e.ultimoResultado.vida, e.ultimoResultado.vitoria,
					e.ultimoResultado.recorde);
		List<MapaView> mapas = new ArrayList<>();
		for (Mapa mapa : FortalezaCatalogo.mapas()) {
			List<CelulaView> caminho = mapa.caminho().stream()
				.map(celula -> new CelulaView(celula.x(), celula.y()))
				.toList();
			mapas.add(new MapaView(mapa.id(), mapa.ondas(), mapa.vidaBase(), mapa.ouroBase(), COLUNAS, LINHAS,
				caminho));
		}
		DesafioView desafio = new DesafioView(e.desafioDia, DESAFIO_MAPA, DESAFIO_DIFICULDADE, DESAFIO_ONDAS,
			DESAFIO_ENTRADA_MF, DESAFIO_PREMIO_MF, e.desafioEntradaPaga, e.desafioVenceu,
			e.desafioResgatado);
		List<ConquistaView> conquistas = new ArrayList<>();
		for (ConquistaDef def : FortalezaCatalogo.conquistas()) {
			conquistas.add(new ConquistaView(def.id(), def.recompensaMf(), alcancada(def.id(), e),
				e.conquistasResgatadas.contains(def.id())));
		}
		return new FortalezaView("fortaleza", version, now.toEpochMilli(), situacao, partidaView, ultimoView,
			mapas, desafio, conquistas, e.melhorOnda);
	}

	private PartidaView partidaView(Partida p) {
		List<TorreView> torres = new ArrayList<>();
		for (TorreEstado torre : p.torres) {
			TorreDef def = FortalezaCatalogo.torre(torre.tipo).orElse(null);
			if (def == null) {
				continue;
			}
			StatsTorre stats = FortalezaCatalogo.statsTorre(def, torre.nivel, torre.especializacao);
			Long custoMelhoria = torre.nivel < def.nivelMaximo() ? def.custoMelhoria(torre.nivel) : null;
			Long custoEspec = torre.nivel >= def.nivelMaximo() && torre.especializacao == null
					? def.custoEspecializacao() : null;
			List<String> especs = torre.nivel >= def.nivelMaximo() && torre.especializacao == null
					? def.especializacoes().stream().map(EspecDef::id).toList() : List.of();
			torres.add(new TorreView(torre.id, torre.tipo, torre.x, torre.y, torre.nivel, def.nivelMaximo(),
				torre.especializacao, custoMelhoria, custoEspec, especs, stats.dano(),
				stats.tipoDano().name().toLowerCase(Locale.ROOT), stats.cadencia(), stats.alcance(),
				stats.area(), stats.slowPercent(), stats.bonusDanoPercent(), stats.bonusCadenciaPercent(),
				FortalezaCatalogo.valorVenda(def, torre.nivel, torre.especializacao)));
		}
		return new PartidaView(p.mapa, p.dificuldade, p.modo, p.vida, p.vidaMax, p.ouro, p.onda,
			p.ondasTotais, Math.min(p.onda + 1, p.ondasTotais), p.pontuacao, torres, p.entradaPaga);
	}

	private Sessao abrir(String userId, Instant now) {
		StateView salvo = states.get(userId, ExperienciaPersistente.FORTALEZA);
		Estado estado = carregar(userId, salvo.state(), now, hoje(now));
		return new Sessao(estado, salvo.version());
	}

	private FortalezaView gravar(String userId, int expectedVersion, Instant now, Estado e) {
		StateView gravado = states.save(userId, ExperienciaPersistente.FORTALEZA, expectedVersion,
			serializar(e));
		return view(e, gravado.version(), now);
	}

	private Estado carregar(String userId, JsonNode node, Instant now, String hoje) {
		Estado e = new Estado();
		boolean valido = node != null && node.isObject() && node.has("schema")
				&& node.path("schema").asInt(-1) == SCHEMA;
		if (!valido) {
			e.rngEstado = semente(now, userId);
			e.desafioDia = hoje;
			return e;
		}
		e.rngEstado = textoLong(node, "rngEstado", 0L);
		if (e.rngEstado == 0L) {
			e.rngEstado = semente(now, userId);
		}
		e.desafioDia = texto(node, "desafioDia", hoje);
		e.desafioEntradaPaga = node.path("desafioEntradaPaga").asBoolean(false);
		e.desafioVenceu = node.path("desafioVenceu").asBoolean(false);
		e.desafioResgatado = node.path("desafioResgatado").asBoolean(false);
		if (!hoje.equals(e.desafioDia)) {
			e.desafioDia = hoje;
			e.desafioEntradaPaga = false;
			e.desafioVenceu = false;
			e.desafioResgatado = false;
		}
		e.melhorOnda = (int) limitar(textoLong(node, "melhorOnda", 0L), 0L, 100L);
		JsonNode vitorias = node.path("vitorias");
		if (vitorias.isArray()) {
			for (JsonNode item : vitorias) {
				String valor = item.asString(null);
				if (valor != null && valor.indexOf(':') > 0) {
					String[] partes = valor.split(":", 2);
					if (FortalezaCatalogo.mapa(partes[0]).isPresent()
							&& Dificuldade.porId(partes[1]).isPresent()) {
						e.vitorias.add(valor);
					}
				}
			}
		}
		JsonNode resgatadas = node.path("conquistasResgatadas");
		if (resgatadas.isArray()) {
			for (JsonNode item : resgatadas) {
				String id = item.asString(null);
				if (id != null && FortalezaCatalogo.conquista(id).isPresent()) {
					e.conquistasResgatadas.add(id);
				}
			}
		}
		e.ultimoResultado = carregarResultado(node.path("ultimoResultado"));
		e.partida = carregarPartida(node.path("partida"));
		return e;
	}

	private Partida carregarPartida(JsonNode node) {
		if (!node.isObject()) {
			return null;
		}
		String mapaId = texto(node, "mapa", null);
		Dificuldade dificuldade = Dificuldade.porId(texto(node, "dificuldade", null)).orElse(null);
		String modo = texto(node, "modo", "campanha");
		if (FortalezaCatalogo.mapa(mapaId).isEmpty() || dificuldade == null
				|| (!"campanha".equals(modo) && !"desafio".equals(modo))) {
			return null;
		}
		Mapa mapa = FortalezaCatalogo.mapa(mapaId).orElseThrow();
		Partida p = new Partida();
		p.mapa = mapa.id();
		p.dificuldade = dificuldade.id();
		p.modo = modo;
		p.seed = textoLong(node, "seed", 0L);
		if (p.seed == 0L) {
			return null;
		}
		p.ondasTotais = (int) limitar(textoLong(node, "ondasTotais", mapa.ondas()), 1L, 60L);
		p.onda = (int) limitar(textoLong(node, "onda", 0L), 0L, p.ondasTotais - 1L);
		p.vidaMax = (int) limitar(textoLong(node, "vidaMax", FortalezaCatalogo.vidaInicial(mapa, dificuldade)),
			1L, 500L);
		p.vida = (int) limitar(textoLong(node, "vida", p.vidaMax), 0L, p.vidaMax);
		if (p.vida <= 0) {
			return null;
		}
		p.ouro = limitar(textoLong(node, "ouro", 0L), 0L, MAX_OURO);
		p.pontuacao = limitar(textoLong(node, "pontuacao", 0L), 0L, 1_000_000_000L);
		p.entradaPaga = node.path("entradaPaga").asBoolean(false);
		p.proximoIdTorre = (int) limitar(textoLong(node, "proximoIdTorre", 1L), 1L, 10_000L);
		Set<String> ocupadas = new LinkedHashSet<>();
		JsonNode torres = node.path("torres");
		if (torres.isArray()) {
			for (JsonNode item : torres) {
				TorreDef def = FortalezaCatalogo.torre(texto(item, "tipo", null)).orElse(null);
				int x = (int) textoLong(item, "x", -1L);
				int y = (int) textoLong(item, "y", -1L);
				if (def == null || x < 0 || x >= COLUNAS || y < 0 || y >= LINHAS || mapa.noCaminho(x, y)
						|| !ocupadas.add(x + ":" + y) || p.torres.size() >= MAX_TORRES) {
					continue;
				}
				TorreEstado torre = new TorreEstado();
				torre.id = (int) limitar(textoLong(item, "id", p.proximoIdTorre), 1L, 10_000L);
				torre.tipo = def.id();
				torre.x = x;
				torre.y = y;
				torre.nivel = (int) limitar(textoLong(item, "nivel", 1L), 1L, def.nivelMaximo());
				String especId = texto(item, "especializacao", null);
				torre.especializacao = especId != null && def.especializacao(especId).isPresent()
						? especId : null;
				p.torres.add(torre);
				p.proximoIdTorre = Math.max(p.proximoIdTorre, torre.id + 1);
			}
		}
		return p;
	}

	private UltimoResultado carregarResultado(JsonNode node) {
		if (!node.isObject()) {
			return null;
		}
		String mapaId = texto(node, "mapa", null);
		Dificuldade dificuldade = Dificuldade.porId(texto(node, "dificuldade", null)).orElse(null);
		if (FortalezaCatalogo.mapa(mapaId).isEmpty() || dificuldade == null) {
			return null;
		}
		UltimoResultado r = new UltimoResultado();
		r.mapa = mapaId;
		r.dificuldade = dificuldade.id();
		r.modo = "desafio".equals(texto(node, "modo", "campanha")) ? "desafio" : "campanha";
		r.pontuacao = limitar(textoLong(node, "pontuacao", 0L), 0L, 1_000_000_000L);
		r.ondas = (int) limitar(textoLong(node, "ondas", 0L), 0L, 100L);
		r.ondasTotais = (int) limitar(textoLong(node, "ondasTotais", 1L), 1L, 100L);
		r.vida = (int) limitar(textoLong(node, "vida", 0L), 0L, 500L);
		r.vitoria = node.path("vitoria").asBoolean(false);
		r.recorde = node.path("recorde").asBoolean(false);
		return r;
	}

	private JsonNode serializar(Estado e) {
		ObjectNode node = mapper.createObjectNode();
		node.put("schema", SCHEMA);
		node.put("rngEstado", e.rngEstado);
		node.put("melhorOnda", e.melhorOnda);
		ArrayNode vitorias = node.putArray("vitorias");
		for (String vitoria : e.vitorias) {
			vitorias.add(vitoria);
		}
		ArrayNode resgatadas = node.putArray("conquistasResgatadas");
		for (String id : e.conquistasResgatadas) {
			resgatadas.add(id);
		}
		node.put("desafioDia", e.desafioDia);
		node.put("desafioEntradaPaga", e.desafioEntradaPaga);
		node.put("desafioVenceu", e.desafioVenceu);
		node.put("desafioResgatado", e.desafioResgatado);
		if (e.ultimoResultado == null) {
			node.putNull("ultimoResultado");
		}
		else {
			ObjectNode r = node.putObject("ultimoResultado");
			r.put("mapa", e.ultimoResultado.mapa);
			r.put("dificuldade", e.ultimoResultado.dificuldade);
			r.put("modo", e.ultimoResultado.modo);
			r.put("pontuacao", e.ultimoResultado.pontuacao);
			r.put("ondas", e.ultimoResultado.ondas);
			r.put("ondasTotais", e.ultimoResultado.ondasTotais);
			r.put("vida", e.ultimoResultado.vida);
			r.put("vitoria", e.ultimoResultado.vitoria);
			r.put("recorde", e.ultimoResultado.recorde);
		}
		if (e.partida == null) {
			node.putNull("partida");
		}
		else {
			Partida p = e.partida;
			ObjectNode partida = node.putObject("partida");
			partida.put("mapa", p.mapa);
			partida.put("dificuldade", p.dificuldade);
			partida.put("modo", p.modo);
			partida.put("seed", p.seed);
			partida.put("vida", p.vida);
			partida.put("vidaMax", p.vidaMax);
			partida.put("ouro", p.ouro);
			partida.put("onda", p.onda);
			partida.put("ondasTotais", p.ondasTotais);
			partida.put("pontuacao", p.pontuacao);
			partida.put("proximoIdTorre", p.proximoIdTorre);
			partida.put("entradaPaga", p.entradaPaga);
			ArrayNode torres = partida.putArray("torres");
			for (TorreEstado torre : p.torres) {
				ObjectNode t = torres.addObject();
				t.put("id", torre.id);
				t.put("tipo", torre.tipo);
				t.put("x", torre.x);
				t.put("y", torre.y);
				t.put("nivel", torre.nivel);
				if (torre.especializacao == null) {
					t.putNull("especializacao");
				}
				else {
					t.put("especializacao", torre.especializacao);
				}
			}
		}
		return node;
	}

	private static long proximoRandom(Estado e) {
		long x = e.rngEstado;
		if (x == 0L) {
			x = 0x2545F4914F6CDD1DL;
		}
		x ^= (x << 13);
		x ^= (x >>> 7);
		x ^= (x << 17);
		e.rngEstado = x;
		return x;
	}

	private static long semente(Instant now, String userId) {
		long x = now.toEpochMilli() ^ ((long) userId.hashCode() * 0x9E3779B97F4A7C15L);
		x ^= (x >>> 33);
		x *= 0xFF51AFD7ED558CCDL;
		x ^= (x >>> 33);
		return x == 0L ? 0x2545F4914F6CDD1DL : x;
	}

	private static String hoje(Instant now) {
		return LocalDate.from(now.atZone(ExperienciaEmissionService.ZONE)).toString();
	}

	private static long textoLong(JsonNode node, String campo, long padrao) {
		JsonNode valor = node.path(campo);
		if (valor.isNumber()) {
			return valor.asLong();
		}
		if (valor.isString()) {
			try {
				return Long.parseLong(valor.asString().trim());
			}
			catch (NumberFormatException invalido) {
				return padrao;
			}
		}
		return padrao;
	}

	private static String texto(JsonNode node, String campo, String padrao) {
		JsonNode valor = node.path(campo);
		return valor.isString() ? valor.asString() : padrao;
	}

	private static long limitar(long valor, long minimo, long maximo) {
		return Math.max(minimo, Math.min(maximo, valor));
	}
}

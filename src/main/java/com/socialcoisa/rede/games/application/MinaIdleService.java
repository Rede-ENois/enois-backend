package com.socialcoisa.rede.games.application;

import static com.socialcoisa.rede.games.application.MinaIdleCatalogo.INTERVALO_CHEFE;
import static com.socialcoisa.rede.games.application.MinaIdleCatalogo.MAX_CLIQUES;
import static com.socialcoisa.rede.games.application.MinaIdleCatalogo.MAX_CRISTAIS;
import static com.socialcoisa.rede.games.application.MinaIdleCatalogo.MAX_MINERIO;
import static com.socialcoisa.rede.games.application.MinaIdleCatalogo.MAX_OFFLINE_MS;
import static com.socialcoisa.rede.games.application.MinaIdleCatalogo.MAX_PROFUNDIDADE;
import static com.socialcoisa.rede.games.application.MinaIdleCatalogo.MS_PER_HOUR;
import static com.socialcoisa.rede.games.application.MinaIdleCatalogo.chefeMaxHp;
import static com.socialcoisa.rede.games.application.MinaIdleCatalogo.cristaisChefe;
import static com.socialcoisa.rede.games.application.MinaIdleCatalogo.custoProfundidade;
import static com.socialcoisa.rede.games.application.MinaIdleCatalogo.ehChefe;
import static com.socialcoisa.rede.games.application.MinaIdleCatalogo.percentual;
import static com.socialcoisa.rede.games.application.MinaIdleCatalogo.poderPorClique;
import static com.socialcoisa.rede.games.application.MinaIdleCatalogo.reliquiaId;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.games.application.ExperienciaPersistentStateService.StateView;
import com.socialcoisa.rede.games.application.MinaIdleCatalogo.Marco;
import com.socialcoisa.rede.games.application.MinaIdleCatalogo.Melhoria;
import com.socialcoisa.rede.games.domain.ExperienciaPersistente;
import com.socialcoisa.rede.shared.web.ApiException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Mina Infinita (Minigames 2.0, jogo 17): clicker incremental persistente com estado autoritativo
 * no servidor. Cliques, melhorias, escavação de profundidade, chefes a cada 5 andares, relíquias,
 * forja de cristais e produção automática offline (teto de 8 h, relógio do servidor). Minério e
 * cristais são recursos internos do jogo; Faíscas só saem pelos marcos de profundidade, pagos uma
 * vez pelo orçamento oficial de emissão ({@link ExperienciaEmissionService}).
 */
@Service
public class MinaIdleService {

	public record MelhoriaView(String id, int nivel, int nivelMax, Long proximoCusto, boolean usaCristais,
			boolean desbloqueada, int requisitoProfundidade, long producaoPorHora) {
	}

	public record MarcoView(String id, int profundidade, long recompensaMf, boolean alcancado,
			boolean resgatado) {
	}

	public record MinaView(String game, int version, long servidorEm, long ultimaSincronizacao,
			long minerio, long minerioPorHora, long cristais, int profundidade, int profundidadeMax,
			long poderPorClique, int bonusPercentual, boolean producaoLimitadaOffline, long chefeHp,
			long chefeMaxHp, List<MelhoriaView> melhorias, List<String> reliquias,
			List<MarcoView> marcos) {
	}

	public record ResgateResult(long amountMf, boolean alreadyGranted, MinaView mina) {
	}

	private record Tick(long ganhoMinerio, boolean limitadoOffline, long restoProducao) {
	}

	private static final class Estado {
		long minerio;
		long cristais;
		int profundidade;
		long chefeHp;
		final Map<Melhoria, Integer> niveis = new EnumMap<>(Melhoria.class);
		long lastTickAt;
		long restoProducao;
		final Set<Marco> marcos = EnumSet.noneOf(Marco.class);

		Estado copia() {
			Estado copia = new Estado();
			copia.minerio = minerio;
			copia.cristais = cristais;
			copia.profundidade = profundidade;
			copia.chefeHp = chefeHp;
			copia.niveis.putAll(niveis);
			copia.lastTickAt = lastTickAt;
			copia.restoProducao = restoProducao;
			copia.marcos.addAll(marcos);
			return copia;
		}
	}

	private final ExperienciaPersistentStateService states;
	private final ExperienciaEmissionService emissions;
	private final ObjectMapper mapper;
	private final Clock clock;

	public MinaIdleService(ExperienciaPersistentStateService states, ExperienciaEmissionService emissions,
			ObjectMapper mapper, Clock clock) {
		this.states = states;
		this.emissions = emissions;
		this.mapper = mapper;
		this.clock = clock;
	}

	/** Leitura com prévia do tick; a primeira leitura cria a mina (versão 1). */
	@Transactional
	public MinaView estado(String userId) {
		Instant now = clock.instant();
		StateView salvo = states.get(userId, ExperienciaPersistente.MINA);
		Estado estado = carregar(salvo.state(), now);
		int versao = salvo.version();
		if (versao == 0) {
			try {
				versao = states.save(userId, ExperienciaPersistente.MINA, 0, serializar(estado)).version();
			}
			catch (ApiException corrida) {
				if (!"EXPERIENCIA_ESTADO_CONFLITO".equals(corrida.code())) {
					throw corrida;
				}
				salvo = states.get(userId, ExperienciaPersistente.MINA);
				estado = carregar(salvo.state(), now);
				versao = salvo.version();
			}
		}
		long ultima = estado.lastTickAt;
		Tick tick = calcularTick(estado, now);
		aplicarTick(estado, tick);
		return view(estado, versao, now, tick.limitadoOffline(), ultima);
	}

	@Transactional
	public MinaView minerar(String userId, int expectedVersion, Integer cliques) {
		int golpes = validarCliques(cliques);
		Instant now = clock.instant();
		StateView salvo = states.get(userId, ExperienciaPersistente.MINA);
		Estado estado = carregar(salvo.state(), now);
		materializarTick(estado, now);
		long ganho = golpes * poderDe(estado);
		estado.minerio = Math.min(MAX_MINERIO, estado.minerio + ganho);
		StateView gravado = states.save(userId, ExperienciaPersistente.MINA, expectedVersion, serializar(estado));
		return view(estado, gravado.version(), now, false, now.toEpochMilli());
	}

	@Transactional
	public MinaView golpear(String userId, int expectedVersion, Integer cliques) {
		int golpes = validarCliques(cliques);
		Instant now = clock.instant();
		StateView salvo = states.get(userId, ExperienciaPersistente.MINA);
		Estado estado = carregar(salvo.state(), now);
		materializarTick(estado, now);
		if (estado.chefeHp <= 0) {
			throw new ApiException(409, "MINA_SEM_CHEFE", "Nao ha rocha-chefe ativa nesta profundidade.");
		}
		long dano = golpes * poderDe(estado);
		estado.chefeHp = Math.max(0, estado.chefeHp - dano);
		if (estado.chefeHp == 0) {
			int chefe = estado.profundidade + 1;
			estado.profundidade = chefe;
			estado.cristais = Math.min(MAX_CRISTAIS, estado.cristais + cristaisChefe(chefe));
		}
		StateView gravado = states.save(userId, ExperienciaPersistente.MINA, expectedVersion, serializar(estado));
		return view(estado, gravado.version(), now, false, now.toEpochMilli());
	}

	@Transactional
	public MinaView melhorar(String userId, int expectedVersion, String melhoriaId) {
		Melhoria melhoria = Melhoria.porId(melhoriaId)
			.orElseThrow(() -> new ApiException(400, "MINA_MELHORIA_DESCONHECIDA", "Melhoria desconhecida."));
		Instant now = clock.instant();
		StateView salvo = states.get(userId, ExperienciaPersistente.MINA);
		Estado estado = carregar(salvo.state(), now);
		materializarTick(estado, now);
		int nivel = estado.niveis.get(melhoria);
		if (nivel >= melhoria.maximo) {
			throw new ApiException(409, "MINA_MELHORIA_MAXIMA", "Essa melhoria ja esta no nivel maximo.");
		}
		if (melhoria.requisitoProfundidade > 0 && estado.profundidade < melhoria.requisitoProfundidade) {
			throw new ApiException(409, "MINA_MELHORIA_BLOQUEADA", "Essa melhoria ainda nao esta disponivel.");
		}
		long custo = melhoria.custo(nivel);
		if (melhoria.usaCristais()) {
			if (estado.cristais < custo) {
				throw new ApiException(400, "MINA_CRISTAIS_INSUFICIENTES", "Cristais insuficientes.");
			}
			estado.cristais -= custo;
		}
		else {
			if (estado.minerio < custo) {
				throw new ApiException(400, "MINA_MINERIO_INSUFICIENTE", "Minerio insuficiente.");
			}
			estado.minerio -= custo;
		}
		estado.niveis.put(melhoria, nivel + 1);
		StateView gravado = states.save(userId, ExperienciaPersistente.MINA, expectedVersion, serializar(estado));
		return view(estado, gravado.version(), now, false, now.toEpochMilli());
	}

	@Transactional
	public MinaView escavar(String userId, int expectedVersion) {
		Instant now = clock.instant();
		StateView salvo = states.get(userId, ExperienciaPersistente.MINA);
		Estado estado = carregar(salvo.state(), now);
		materializarTick(estado, now);
		if (estado.chefeHp > 0) {
			throw new ApiException(409, "MINA_CHEFE_ATIVO", "Quebre a rocha-chefe antes de cavar mais fundo.");
		}
		if (estado.profundidade >= MAX_PROFUNDIDADE) {
			throw new ApiException(409, "MINA_PROFUNDIDADE_MAXIMA", "A mina ja chegou a profundidade maxima.");
		}
		int proxima = estado.profundidade + 1;
		long custo = custoProfundidade(proxima);
		if (estado.minerio < custo) {
			throw new ApiException(400, "MINA_MINERIO_INSUFICIENTE", "Minerio insuficiente.");
		}
		estado.minerio -= custo;
		if (ehChefe(proxima)) {
			estado.chefeHp = chefeMaxHp(proxima);
		}
		else {
			estado.profundidade = proxima;
		}
		StateView gravado = states.save(userId, ExperienciaPersistente.MINA, expectedVersion, serializar(estado));
		return view(estado, gravado.version(), now, false, now.toEpochMilli());
	}

	/**
	 * Resgata um marco de profundidade (uma vez por conta) pagando Faíscas pelo orçamento oficial.
	 * Repetir o pedido devolve o mesmo resgate sem nova cobrança de orçamento.
	 */
	@Transactional
	public ResgateResult resgatar(String userId, int expectedVersion, String marcoId) {
		Marco marco = Marco.porId(marcoId)
			.orElseThrow(() -> new ApiException(400, "MINA_MARCO_DESCONHECIDO", "Marco desconhecido."));
		Instant now = clock.instant();
		StateView salvo = states.get(userId, ExperienciaPersistente.MINA);
		Estado estado = carregar(salvo.state(), now);
		String ref = "marco:" + marco.id;
		if (estado.marcos.contains(marco)) {
			emissions.grant(userId, ExperienciaPersistente.MINA, marco.recompensaMf, ref,
				"Marco da Mina: " + marco.id);
			long ultima = estado.lastTickAt;
			Tick tick = calcularTick(estado, now);
			Estado previa = estado.copia();
			aplicarTick(previa, tick);
			return new ResgateResult(marco.recompensaMf, true,
				view(previa, salvo.version(), now, tick.limitadoOffline(), ultima));
		}
		materializarTick(estado, now);
		if (estado.profundidade < marco.profundidade) {
			throw new ApiException(409, "MINA_MARCO_NAO_ALCANCADO", "Profundidade insuficiente para este marco.");
		}
		var grant = emissions.grant(userId, ExperienciaPersistente.MINA, marco.recompensaMf, ref,
			"Marco da Mina: " + marco.id);
		estado.marcos.add(marco);
		StateView gravado = states.save(userId, ExperienciaPersistente.MINA, expectedVersion, serializar(estado));
		return new ResgateResult(grant.amountMf(), false,
			view(estado, gravado.version(), now, false, now.toEpochMilli()));
	}

	private static int validarCliques(Integer cliques) {
		if (cliques == null || cliques < 1 || cliques > MAX_CLIQUES) {
			throw new ApiException(400, "MINA_CLIQUES_INVALIDOS",
				"Envie entre 1 e " + MAX_CLIQUES + " cliques por acao.");
		}
		return cliques;
	}

	private Estado carregar(JsonNode node, Instant now) {
		Estado estado = new Estado();
		boolean valido = node != null && node.isObject() && node.has("schema")
			&& node.path("schema").asInt(-1) == MinaIdleCatalogo.SCHEMA;
		if (!valido) {
			inicializar(estado, now);
			return estado;
		}
		estado.minerio = limitar(textoLong(node, "minerio", 0L), 0L, MAX_MINERIO);
		estado.cristais = limitar(textoLong(node, "cristais", 0L), 0L, MAX_CRISTAIS);
		estado.profundidade = (int) limitar(textoLong(node, "profundidade", 0L), 0L, MAX_PROFUNDIDADE);
		long nowMs = now.toEpochMilli();
		estado.lastTickAt = textoLong(node, "lastTickAt", nowMs);
		if (estado.lastTickAt <= 0) {
			estado.lastTickAt = nowMs;
		}
		estado.restoProducao = limitar(textoLong(node, "restoProducao", 0L), 0L, MS_PER_HOUR - 1);
		JsonNode niveis = node.path("niveis");
		for (Melhoria melhoria : Melhoria.values()) {
			int nivel = niveis.isObject() ? niveis.path(melhoria.id).asInt(melhoria.inicial) : melhoria.inicial;
			estado.niveis.put(melhoria, (int) limitar(nivel, melhoria.inicial, melhoria.maximo));
		}
		long chefeHp = limitar(textoLong(node, "chefeHp", 0L), 0L, 100_000L);
		if (chefeHp > 0 && ehChefe(estado.profundidade + 1)) {
			estado.chefeHp = Math.min(chefeHp, chefeMaxHp(estado.profundidade + 1));
		}
		JsonNode marcos = node.path("marcosResgatados");
		if (marcos.isArray()) {
			for (JsonNode item : marcos) {
				Marco.porId(item.asString(null)).ifPresent(estado.marcos::add);
			}
		}
		return estado;
	}

	private static void inicializar(Estado estado, Instant now) {
		for (Melhoria melhoria : Melhoria.values()) {
			estado.niveis.put(melhoria, melhoria.inicial);
		}
		estado.lastTickAt = now.toEpochMilli();
	}

	private Tick calcularTick(Estado estado, Instant now) {
		long bruto = now.toEpochMilli() - estado.lastTickAt;
		long elapsed = bruto <= 0 ? 0L : Math.min(bruto, MAX_OFFLINE_MS);
		boolean limitado = bruto > MAX_OFFLINE_MS;
		long rate = producaoPorHora(estado);
		long total = estado.restoProducao + rate * elapsed;
		long ganho = total / MS_PER_HOUR;
		long novoResto = total % MS_PER_HOUR;
		return new Tick(ganho, limitado, novoResto);
	}

	private static void aplicarTick(Estado estado, Tick tick) {
		estado.minerio = Math.min(MAX_MINERIO, estado.minerio + tick.ganhoMinerio);
		estado.restoProducao = tick.restoProducao;
	}

	private void materializarTick(Estado estado, Instant now) {
		Tick tick = calcularTick(estado, now);
		aplicarTick(estado, tick);
		estado.lastTickAt = now.toEpochMilli();
	}

	private static long poderDe(Estado estado) {
		return poderPorClique(estado.niveis.get(Melhoria.PICARETA), percentualDe(estado));
	}

	private static int percentualDe(Estado estado) {
		int reliquias = Math.min(MinaIdleCatalogo.MAX_RELIQUIAS, estado.profundidade / INTERVALO_CHEFE);
		return percentual(estado.niveis.get(Melhoria.FORJA), reliquias);
	}

	private static long producaoPorHora(Estado estado) {
		long base = Melhoria.APRENDIZ.producao(estado.niveis.get(Melhoria.APRENDIZ))
			+ Melhoria.DUENDE.producao(estado.niveis.get(Melhoria.DUENDE));
		return (base * percentualDe(estado)) / 100L;
	}

	private MinaView view(Estado estado, int version, Instant now, boolean limitadoOffline,
			long ultimaSincronizacao) {
		int reliquiasCount = Math.min(MinaIdleCatalogo.MAX_RELIQUIAS, estado.profundidade / INTERVALO_CHEFE);
		List<String> reliquias = new ArrayList<>();
		for (int i = 1; i <= reliquiasCount; i++) {
			reliquias.add(reliquiaId(i * INTERVALO_CHEFE));
		}
		List<MelhoriaView> melhorias = new ArrayList<>();
		for (Melhoria melhoria : Melhoria.values()) {
			int nivel = estado.niveis.get(melhoria);
			Long proximoCusto = nivel >= melhoria.maximo ? null : melhoria.custo(nivel);
			boolean desbloqueada = melhoria.requisitoProfundidade == 0
				|| estado.profundidade >= melhoria.requisitoProfundidade;
			melhorias.add(new MelhoriaView(melhoria.id, nivel, melhoria.maximo, proximoCusto,
				melhoria.usaCristais(), desbloqueada, melhoria.requisitoProfundidade, melhoria.producao(nivel)));
		}
		List<MarcoView> marcos = new ArrayList<>();
		for (Marco marco : Marco.values()) {
			marcos.add(new MarcoView(marco.id, marco.profundidade, marco.recompensaMf,
				estado.profundidade >= marco.profundidade, estado.marcos.contains(marco)));
		}
		long chefeMax = estado.chefeHp > 0 ? chefeMaxHp(estado.profundidade + 1) : 0L;
		return new MinaView("mina", version, now.toEpochMilli(), ultimaSincronizacao, estado.minerio,
			producaoPorHora(estado), estado.cristais, estado.profundidade, MAX_PROFUNDIDADE,
			poderDe(estado), percentualDe(estado), limitadoOffline, estado.chefeHp, chefeMax, melhorias,
			reliquias, marcos);
	}

	private JsonNode serializar(Estado estado) {
		ObjectNode node = mapper.createObjectNode();
		node.put("schema", MinaIdleCatalogo.SCHEMA);
		node.put("minerio", estado.minerio);
		node.put("cristais", estado.cristais);
		node.put("profundidade", estado.profundidade);
		node.put("chefeHp", estado.chefeHp);
		ObjectNode niveis = node.putObject("niveis");
		for (Melhoria melhoria : Melhoria.values()) {
			niveis.put(melhoria.id, estado.niveis.get(melhoria));
		}
		node.put("lastTickAt", estado.lastTickAt);
		node.put("restoProducao", estado.restoProducao);
		ArrayNode marcos = node.putArray("marcosResgatados");
		for (Marco marco : Marco.values()) {
			if (estado.marcos.contains(marco)) {
				marcos.add(marco.id);
			}
		}
		return node;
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

	private static long limitar(long valor, long minimo, long maximo) {
		return Math.max(minimo, Math.min(maximo, valor));
	}
}

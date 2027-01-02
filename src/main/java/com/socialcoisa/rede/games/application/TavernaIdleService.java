package com.socialcoisa.rede.games.application;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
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
import com.socialcoisa.rede.games.domain.ExperienciaPersistente;
import com.socialcoisa.rede.shared.web.ApiException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Taverna Idle (Minigames 2.0, jogo 16): gerenciamento incremental persistente com estado
 * autoritativo no servidor. O relogio do cliente nunca decide progresso: o servidor acumula
 * moedas/reputacao desde o ultimo tick salvo (no maximo 8 h offline), valida custos e requisitos
 * de melhorias/funcionarios e paga objetivos diarios pelo orcamento oficial de emissao de
 * Faiscas ({@link ExperienciaEmissionService}, ledger unico). Moedas e reputacao da taverna sao
 * recursos internos de jogo: nao sao transferiveis nem convertiveis em Faiscas.
 */
@Service
public class TavernaIdleService {

	public static final ZoneId ZONE = ExperienciaEmissionService.ZONE;
	public static final long MS_PER_HOUR = 3_600_000L;
	public static final long OFFLINE_CAP_MS = 8L * MS_PER_HOUR;
	public static final long MAX_MOEDAS = 1_000_000_000L;
	public static final long MAX_REPUTACAO = 100_000L;
	static final int SCHEMA = 1;
	static final long REPUTACAO_POR_HORA_BASE = 12L;

	public enum Melhoria {
		MESAS("mesas", 1, 25, 15, 1.6, 60),
		COZINHA("cozinha", 0, 20, 40, 1.7, 45),
		ADEGA("adega", 0, 20, 60, 1.75, 30);

		final String id;
		final int inicial;
		final int maximo;
		final long custoBase;
		final double crescimento;
		final long producaoPorNivel;

		Melhoria(String id, int inicial, int maximo, long custoBase, double crescimento, long producaoPorNivel) {
			this.id = id;
			this.inicial = inicial;
			this.maximo = maximo;
			this.custoBase = custoBase;
			this.crescimento = crescimento;
			this.producaoPorNivel = producaoPorNivel;
		}

		long custoProximo(int nivel) {
			return Math.round(custoBase * Math.pow(crescimento, nivel - inicial));
		}

		long producao(int nivel) {
			return producaoPorNivel * nivel;
		}

		static Optional<Melhoria> porId(String id) {
			if (id == null) {
				return Optional.empty();
			}
			for (Melhoria melhoria : values()) {
				if (melhoria.id.equals(id.trim())) {
					return Optional.of(melhoria);
				}
			}
			return Optional.empty();
		}
	}

	public enum Funcionario {
		CRIADO("criado", 120, null, 0, 15, 0),
		COZINHEIRA("cozinheira", 260, Melhoria.COZINHA, 2, 25, 0),
		BARDO("bardo", 600, Melhoria.MESAS, 3, 10, 6);

		final String id;
		final long custo;
		final Melhoria requisito;
		final int requisitoNivel;
		final int bonusProducaoPercentual;
		final int bonusReputacaoPorHora;

		Funcionario(String id, long custo, Melhoria requisito, int requisitoNivel,
				int bonusProducaoPercentual, int bonusReputacaoPorHora) {
			this.id = id;
			this.custo = custo;
			this.requisito = requisito;
			this.requisitoNivel = requisitoNivel;
			this.bonusProducaoPercentual = bonusProducaoPercentual;
			this.bonusReputacaoPorHora = bonusReputacaoPorHora;
		}

		static Optional<Funcionario> porId(String id) {
			if (id == null) {
				return Optional.empty();
			}
			for (Funcionario funcionario : values()) {
				if (funcionario.id.equals(id.trim())) {
					return Optional.of(funcionario);
				}
			}
			return Optional.empty();
		}
	}

	public enum Receita {
		SOPA_RAIZES("sopa_raizes", 1, 5),
		ENSOPADO_VIAJANTE("ensopado_viajante", 3, 5),
		ASSADO_CASA("assado_casa", 5, 5);

		final String id;
		final int requisitoCozinha;
		final int bonusProducaoPercentual;

		Receita(String id, int requisitoCozinha, int bonusProducaoPercentual) {
			this.id = id;
			this.requisitoCozinha = requisitoCozinha;
			this.bonusProducaoPercentual = bonusProducaoPercentual;
		}
	}

	public enum Objetivo {
		MELHORIAS("melhorias", 2, 2_000L),
		MOEDAS("moedas", 300, 2_000L),
		REPUTACAO("reputacao", 4, 1_000L);

		final String id;
		final int alvo;
		final long recompensaMf;

		Objetivo(String id, int alvo, long recompensaMf) {
			this.id = id;
			this.alvo = alvo;
			this.recompensaMf = recompensaMf;
		}

		static Optional<Objetivo> porId(String id) {
			if (id == null) {
				return Optional.empty();
			}
			for (Objetivo objetivo : values()) {
				if (objetivo.id.equals(id.trim())) {
					return Optional.of(objetivo);
				}
			}
			return Optional.empty();
		}
	}

	public record MelhoriaView(String id, int nivel, int nivelMax, Long proximoCusto, long producaoPorHora) {
	}

	public record FuncionarioView(String id, boolean contratado, long custo, String requisitoMelhoria,
			Integer requisitoNivel, int bonusProducaoPercentual, int bonusReputacaoPorHora) {
	}

	public record ReceitaView(String id, boolean desbloqueada, int requisitoCozinha, int bonusProducaoPercentual) {
	}

	public record ObjetivoView(String id, int progresso, int alvo, long recompensaMf, boolean concluido,
			boolean resgatado) {
	}

	public record TavernaView(String game, int version, long servidorEm, long ultimaSincronizacao, long moedas,
			long moedasPorHora, long reputacao, long reputacaoPorHora, boolean producaoLimitadaOffline,
			List<MelhoriaView> melhorias, List<FuncionarioView> funcionarios, List<ReceitaView> receitas,
			String dia, List<ObjetivoView> objetivos) {
	}

	public record ResgateResult(long amountMf, boolean alreadyGranted, TavernaView taverna) {
	}

	private record Tick(long ganhoMoedas, long ganhoReputacao, boolean limitadoOffline, long restoProducao,
			long restoReputacao) {
	}

	private static final class Estado {
		long moedas;
		long reputacao;
		final Map<Melhoria, Integer> melhorias = new EnumMap<>(Melhoria.class);
		final Set<Funcionario> funcionarios = EnumSet.noneOf(Funcionario.class);
		long lastTickAt;
		long restoProducao;
		long restoReputacao;
		String dia;
		int melhoriasDia;
		long moedasDia;
		long reputacaoDia;
		final Set<Objetivo> resgates = EnumSet.noneOf(Objetivo.class);

		Estado copia() {
			Estado copia = new Estado();
			copia.moedas = moedas;
			copia.reputacao = reputacao;
			copia.melhorias.putAll(melhorias);
			copia.funcionarios.addAll(funcionarios);
			copia.lastTickAt = lastTickAt;
			copia.restoProducao = restoProducao;
			copia.restoReputacao = restoReputacao;
			copia.dia = dia;
			copia.melhoriasDia = melhoriasDia;
			copia.moedasDia = moedasDia;
			copia.reputacaoDia = reputacaoDia;
			copia.resgates.addAll(resgates);
			return copia;
		}
	}

	private final ExperienciaPersistentStateService states;
	private final ExperienciaEmissionService emissions;
	private final ObjectMapper mapper;
	private final Clock clock;

	public TavernaIdleService(ExperienciaPersistentStateService states, ExperienciaEmissionService emissions,
			ObjectMapper mapper, Clock clock) {
		this.states = states;
		this.emissions = emissions;
		this.mapper = mapper;
		this.clock = clock;
	}

	/**
	 * Leitura com previa do tick: na primeira leitura a taverna nasce no servidor (versao 1)
	 * para o relogio de producao comecar a contar; depois nao grava nada e a versao so muda em
	 * acoes.
	 */
	@Transactional
	public TavernaView estado(String userId) {
		Instant now = clock.instant();
		StateView salvo = states.get(userId, ExperienciaPersistente.TAVERNA);
		Estado estado = carregar(salvo.state(), now);
		int versao = salvo.version();
		if (versao == 0) {
			try {
				versao = states.save(userId, ExperienciaPersistente.TAVERNA, 0, serializar(estado)).version();
			}
			catch (ApiException corrida) {
				if (!"EXPERIENCIA_ESTADO_CONFLITO".equals(corrida.code())) {
					throw corrida;
				}
				salvo = states.get(userId, ExperienciaPersistente.TAVERNA);
				estado = carregar(salvo.state(), now);
				versao = salvo.version();
			}
		}
		long ultimaSincronizacao = estado.lastTickAt;
		Tick tick = calcularTick(estado, now);
		aplicarTick(estado, tick);
		return view(estado, versao, now, tick.limitadoOffline(), ultimaSincronizacao);
	}

	@Transactional
	public TavernaView melhorar(String userId, int expectedVersion, String melhoriaId) {
		Melhoria melhoria = Melhoria.porId(melhoriaId)
			.orElseThrow(() -> new ApiException(400, "TAVERNA_MELHORIA_DESCONHECIDA",
				"Melhoria desconhecida."));
		Instant now = clock.instant();
		StateView salvo = states.get(userId, ExperienciaPersistente.TAVERNA);
		Estado estado = carregar(salvo.state(), now);
		materializarTick(estado, now);
		int nivel = estado.melhorias.get(melhoria);
		if (nivel >= melhoria.maximo) {
			throw new ApiException(409, "TAVERNA_MELHORIA_MAXIMA", "Esta melhoria ja esta no nivel maximo.");
		}
		long custo = melhoria.custoProximo(nivel);
		if (estado.moedas < custo) {
			throw new ApiException(400, "TAVERNA_MOEDAS_INSUFICIENTES", "Moedas da taverna insuficientes.");
		}
		estado.moedas -= custo;
		estado.melhorias.put(melhoria, nivel + 1);
		estado.melhoriasDia += 1;
		StateView gravado = states.save(userId, ExperienciaPersistente.TAVERNA, expectedVersion, serializar(estado));
		return view(estado, gravado.version(), now, false, now.toEpochMilli());
	}

	@Transactional
	public TavernaView contratar(String userId, int expectedVersion, String funcionarioId) {
		Funcionario funcionario = Funcionario.porId(funcionarioId)
			.orElseThrow(() -> new ApiException(400, "TAVERNA_FUNCIONARIO_DESCONHECIDO",
				"Funcionario desconhecido."));
		Instant now = clock.instant();
		StateView salvo = states.get(userId, ExperienciaPersistente.TAVERNA);
		Estado estado = carregar(salvo.state(), now);
		materializarTick(estado, now);
		if (estado.funcionarios.contains(funcionario)) {
			throw new ApiException(409, "TAVERNA_FUNCIONARIO_CONTRATADO", "Este funcionario ja foi contratado.");
		}
		if (funcionario.requisito != null
				&& estado.melhorias.get(funcionario.requisito) < funcionario.requisitoNivel) {
			throw new ApiException(409, "TAVERNA_FUNCIONARIO_BLOQUEADO",
				"O funcionario ainda nao esta disponivel.");
		}
		if (estado.moedas < funcionario.custo) {
			throw new ApiException(400, "TAVERNA_MOEDAS_INSUFICIENTES", "Moedas da taverna insuficientes.");
		}
		estado.moedas -= funcionario.custo;
		estado.funcionarios.add(funcionario);
		StateView gravado = states.save(userId, ExperienciaPersistente.TAVERNA, expectedVersion, serializar(estado));
		return view(estado, gravado.version(), now, false, now.toEpochMilli());
	}

	/**
	 * Resgata um objetivo diario concedendo Faiscas pelo orcamento oficial. Repetir o pedido
	 * devolve o mesmo resgate (alreadyGranted=true) sem cobrar orcamento de novo.
	 */
	@Transactional
	public ResgateResult resgatar(String userId, int expectedVersion, String objetivoId) {
		Objetivo objetivo = Objetivo.porId(objetivoId)
			.orElseThrow(() -> new ApiException(400, "TAVERNA_OBJETIVO_DESCONHECIDO",
				"Objetivo desconhecido."));
		Instant now = clock.instant();
		StateView salvo = states.get(userId, ExperienciaPersistente.TAVERNA);
		Estado estado = carregar(salvo.state(), now);
		String ref = "obj:" + estado.dia + ":" + objetivo.id;
		if (estado.resgates.contains(objetivo)) {
			emissions.grant(userId, ExperienciaPersistente.TAVERNA, objetivo.recompensaMf, ref,
				"Objetivo diario da taverna: " + objetivo.id);
			long ultimaSincronizacao = estado.lastTickAt;
			Tick tick = calcularTick(estado, now);
			Estado previa = estado.copia();
			aplicarTick(previa, tick);
			return new ResgateResult(objetivo.recompensaMf, true,
				view(previa, salvo.version(), now, tick.limitadoOffline(), ultimaSincronizacao));
		}
		materializarTick(estado, now);
		if (progresso(estado, objetivo) < objetivo.alvo) {
			throw new ApiException(409, "TAVERNA_OBJETIVO_INCOMPLETO", "Objetivo ainda nao concluido.");
		}
		var grant = emissions.grant(userId, ExperienciaPersistente.TAVERNA, objetivo.recompensaMf, ref,
			"Objetivo diario da taverna: " + objetivo.id);
		estado.resgates.add(objetivo);
		StateView gravado = states.save(userId, ExperienciaPersistente.TAVERNA, expectedVersion, serializar(estado));
		return new ResgateResult(grant.amountMf(), false, view(estado, gravado.version(), now, false,
			now.toEpochMilli()));
	}

	private Estado carregar(JsonNode node, Instant now) {
		LocalDate hoje = LocalDate.now(clock.withZone(ZONE));
		Estado estado = new Estado();
		boolean valido = node != null && node.isObject() && node.has("schema")
			&& node.path("schema").asInt(-1) == SCHEMA;
		if (!valido) {
			inicializar(estado, now, hoje);
			return estado;
		}
		estado.moedas = limitar(textoLong(node, "moedas", 0L), 0L, MAX_MOEDAS);
		estado.reputacao = limitar(textoLong(node, "reputacao", 0L), 0L, MAX_REPUTACAO);
		JsonNode melhorias = node.path("melhorias");
		for (Melhoria melhoria : Melhoria.values()) {
			int nivel = melhorias.isObject() ? melhorias.path(melhoria.id).asInt(melhoria.inicial) : melhoria.inicial;
			estado.melhorias.put(melhoria, limitar(nivel, melhoria.inicial, melhoria.maximo));
		}
		JsonNode funcionarios = node.path("funcionarios");
		if (funcionarios.isArray()) {
			for (JsonNode item : funcionarios) {
				Funcionario.porId(item.asString(null)).ifPresent(estado.funcionarios::add);
			}
		}
		long nowMs = now.toEpochMilli();
		estado.lastTickAt = textoLong(node, "lastTickAt", nowMs);
		if (estado.lastTickAt <= 0) {
			estado.lastTickAt = nowMs;
		}
		estado.restoProducao = limitar(textoLong(node, "restoProducao", 0L), 0L, MS_PER_HOUR - 1);
		estado.restoReputacao = limitar(textoLong(node, "restoReputacao", 0L), 0L, MS_PER_HOUR - 1);
		String dia = node.path("dia").asString(null);
		estado.dia = dia == null || dia.isBlank() ? hoje.toString() : dia;
		estado.melhoriasDia = (int) limitar(textoLong(node, "melhoriasDia", 0L), 0L, 100_000L);
		estado.moedasDia = limitar(textoLong(node, "moedasDia", 0L), 0L, MAX_MOEDAS);
		estado.reputacaoDia = limitar(textoLong(node, "reputacaoDia", 0L), 0L, MAX_REPUTACAO);
		JsonNode resgates = node.path("resgates");
		if (resgates.isArray()) {
			for (JsonNode item : resgates) {
				Objetivo.porId(item.asString(null)).ifPresent(estado.resgates::add);
			}
		}
		garantirDia(estado, hoje);
		return estado;
	}

	private static void inicializar(Estado estado, Instant now, LocalDate hoje) {
		estado.moedas = 0L;
		estado.reputacao = 0L;
		for (Melhoria melhoria : Melhoria.values()) {
			estado.melhorias.put(melhoria, melhoria.inicial);
		}
		estado.lastTickAt = now.toEpochMilli();
		estado.dia = hoje.toString();
	}

	private static void garantirDia(Estado estado, LocalDate hoje) {
		String dia = hoje.toString();
		if (!dia.equals(estado.dia)) {
			estado.dia = dia;
			estado.melhoriasDia = 0;
			estado.moedasDia = 0L;
			estado.reputacaoDia = 0L;
			estado.resgates.clear();
		}
	}

	private Tick calcularTick(Estado estado, Instant now) {
		long bruto = now.toEpochMilli() - estado.lastTickAt;
		long elapsed = bruto <= 0 ? 0L : Math.min(bruto, OFFLINE_CAP_MS);
		boolean limitado = bruto > OFFLINE_CAP_MS;
		long producao = producaoPorHora(estado);
		long totalProducao = estado.restoProducao + producao * elapsed;
		long ganhoMoedas = totalProducao / MS_PER_HOUR;
		long novoResto = totalProducao % MS_PER_HOUR;
		long reputacao = reputacaoPorHora(estado);
		long totalReputacao = estado.restoReputacao + reputacao * elapsed;
		long ganhoReputacao = totalReputacao / MS_PER_HOUR;
		long novoRestoReputacao = totalReputacao % MS_PER_HOUR;
		return new Tick(ganhoMoedas, ganhoReputacao, limitado, novoResto, novoRestoReputacao);
	}

	private void materializarTick(Estado estado, Instant now) {
		garantirDia(estado, LocalDate.now(clock.withZone(ZONE)));
		Tick tick = calcularTick(estado, now);
		aplicarTick(estado, tick);
		estado.lastTickAt = now.toEpochMilli();
	}

	private static void aplicarTick(Estado estado, Tick tick) {
		estado.moedas = Math.min(MAX_MOEDAS, estado.moedas + tick.ganhoMoedas);
		estado.reputacao = Math.min(MAX_REPUTACAO, estado.reputacao + tick.ganhoReputacao);
		estado.moedasDia = limitar(estado.moedasDia + tick.ganhoMoedas, 0L, MAX_MOEDAS);
		estado.reputacaoDia = limitar(estado.reputacaoDia + tick.ganhoReputacao, 0L, MAX_REPUTACAO);
		estado.restoProducao = tick.restoProducao;
		estado.restoReputacao = tick.restoReputacao;
	}

	long producaoPorHora(Estado estado) {
		return producaoPorHora(estado.melhorias, estado.funcionarios);
	}

	static long producaoPorHora(Map<Melhoria, Integer> melhorias, Set<Funcionario> funcionarios) {
		long base = 0L;
		for (Melhoria melhoria : Melhoria.values()) {
			base += melhoria.producao(melhorias.getOrDefault(melhoria, melhoria.inicial));
		}
		return base * percentualProducao(melhorias, funcionarios) / 100L;
	}

	static int percentualProducao(Map<Melhoria, Integer> melhorias, Set<Funcionario> funcionarios) {
		int percentual = 100;
		for (Funcionario funcionario : funcionarios) {
			percentual += funcionario.bonusProducaoPercentual;
		}
		int cozinha = melhorias.getOrDefault(Melhoria.COZINHA, 0);
		for (Receita receita : Receita.values()) {
			if (cozinha >= receita.requisitoCozinha) {
				percentual += receita.bonusProducaoPercentual;
			}
		}
		return percentual;
	}

	static long reputacaoPorHora(Estado estado) {
		long taxa = REPUTACAO_POR_HORA_BASE;
		for (Funcionario funcionario : estado.funcionarios) {
			taxa += funcionario.bonusReputacaoPorHora;
		}
		return taxa;
	}

	private static int progresso(Estado estado, Objetivo objetivo) {
		return switch (objetivo) {
			case MELHORIAS -> estado.melhoriasDia;
			case MOEDAS -> (int) Math.min(Integer.MAX_VALUE, estado.moedasDia);
			case REPUTACAO -> (int) Math.min(Integer.MAX_VALUE, estado.reputacaoDia);
		};
	}

	private TavernaView view(Estado estado, int version, Instant now, boolean limitadoOffline,
			long ultimaSincronizacao) {
		List<MelhoriaView> melhorias = new ArrayList<>();
		for (Melhoria melhoria : Melhoria.values()) {
			int nivel = estado.melhorias.get(melhoria);
			Long proximoCusto = nivel >= melhoria.maximo ? null : melhoria.custoProximo(nivel);
			melhorias.add(new MelhoriaView(melhoria.id, nivel, melhoria.maximo, proximoCusto,
				melhoria.producao(nivel)));
		}
		List<FuncionarioView> funcionarios = new ArrayList<>();
		for (Funcionario funcionario : Funcionario.values()) {
			funcionarios.add(new FuncionarioView(funcionario.id, estado.funcionarios.contains(funcionario),
				funcionario.custo, funcionario.requisito == null ? null : funcionario.requisito.id,
				funcionario.requisito == null ? null : funcionario.requisitoNivel,
				funcionario.bonusProducaoPercentual, funcionario.bonusReputacaoPorHora));
		}
		List<ReceitaView> receitas = new ArrayList<>();
		int cozinha = estado.melhorias.get(Melhoria.COZINHA);
		for (Receita receita : Receita.values()) {
			receitas.add(new ReceitaView(receita.id, cozinha >= receita.requisitoCozinha,
				receita.requisitoCozinha, receita.bonusProducaoPercentual));
		}
		List<ObjetivoView> objetivos = new ArrayList<>();
		for (Objetivo objetivo : Objetivo.values()) {
			int progresso = Math.min(objetivo.alvo, progresso(estado, objetivo));
			objetivos.add(new ObjetivoView(objetivo.id, progresso, objetivo.alvo, objetivo.recompensaMf,
				progresso >= objetivo.alvo, estado.resgates.contains(objetivo)));
		}
		return new TavernaView("taverna", version, now.toEpochMilli(), ultimaSincronizacao, estado.moedas,
			producaoPorHora(estado), estado.reputacao, reputacaoPorHora(estado), limitadoOffline, melhorias,
			funcionarios, receitas, estado.dia, objetivos);
	}

	private JsonNode serializar(Estado estado) {
		ObjectNode node = mapper.createObjectNode();
		node.put("schema", SCHEMA);
		node.put("moedas", estado.moedas);
		node.put("reputacao", estado.reputacao);
		ObjectNode melhorias = node.putObject("melhorias");
		for (Melhoria melhoria : Melhoria.values()) {
			melhorias.put(melhoria.id, estado.melhorias.get(melhoria));
		}
		ArrayNode funcionarios = node.putArray("funcionarios");
		for (Funcionario funcionario : Funcionario.values()) {
			if (estado.funcionarios.contains(funcionario)) {
				funcionarios.add(funcionario.id);
			}
		}
		node.put("lastTickAt", estado.lastTickAt);
		node.put("restoProducao", estado.restoProducao);
		node.put("restoReputacao", estado.restoReputacao);
		node.put("dia", estado.dia);
		node.put("melhoriasDia", estado.melhoriasDia);
		node.put("moedasDia", estado.moedasDia);
		node.put("reputacaoDia", estado.reputacaoDia);
		ArrayNode resgates = node.putArray("resgates");
		for (Objetivo objetivo : Objetivo.values()) {
			if (estado.resgates.contains(objetivo)) {
				resgates.add(objetivo.id);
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

	private static int limitar(int valor, int minimo, int maximo) {
		return Math.max(minimo, Math.min(maximo, valor));
	}

	private static long limitar(long valor, long minimo, long maximo) {
		return Math.max(minimo, Math.min(maximo, valor));
	}
}

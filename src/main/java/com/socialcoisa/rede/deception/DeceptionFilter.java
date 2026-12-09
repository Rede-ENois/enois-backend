package com.socialcoisa.rede.deception;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.socialcoisa.rede.apiv1.origins.DeveloperOriginService;
import com.socialcoisa.rede.shared.security.ClientIpResolver;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;
import com.socialcoisa.rede.shared.web.LegacyLookup;
import com.socialcoisa.rede.shared.web.RotaDoAplicativo;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * A camada de deception.
 *
 * <p>Só serve caminhos classificados, e os serve com cabeçalho próprio: os decoys sob
 * {@code rede.deception.base-path}, os caminhos da lista legada (a raiz), as lacunas que scanners
 * procuram ({@link HoneypotPolicy}, só quando o roteador não conhece o caminho e o pacote legado
 * não tem documento) e uma rota real que não existe (404 contextualizado da organização fictícia).
 * Caminho comum que o roteador não conhece continua com o comportamento de antes: esta camada não
 * transforma todos os 404 em 200, e não sobrepõe rota legítima.
 *
 * <p>Cada decoy responde 200 ao GET com corpo simulado (nunca de arquivo, banco ou variável de
 * ambiente), registra um evento estruturado e, quando há família de payload ativa, um catálogo de
 * respostas por família. Método de escrita nos decoys nunca chega ao aplicativo: moderno ou legado,
 * recebe 405 e nada muda no estado.
 *
 * <p>Ordem ({@code HIGHEST_PRECEDENCE + 3}): depois da observabilidade e antes do filtro de fallback
 * ({@code +4}). O fallback responde 200 vazio a todo caminho fora da superfície, então rodar depois
 * dele deixava as lacunas invisíveis para esta camada: ela decide primeiro, e caminho que não é
 * decoy segue para o fallback, que mantém o comportamento de sempre. Não há execução de comando em
 * decoy.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 3)
public class DeceptionFilter extends OncePerRequestFilter {

	private static final Logger LOG = LoggerFactory.getLogger(DeceptionFilter.class);

	/** Marcadores de ferramenta automatizada no User-Agent (evidência, nunca prova de autoria). */
	private static final String[] MARCAS_AUTOMATICO = { "scanner", "nikto", "nuclei", "sqlmap", "gobuster",
		"dirsearch", "ffuf", "wfuzz", "masscan", "zgrab", "curl/", "wget/", "python-requests", "go-http-client",
		"httpx", "nmap" };

	/** Marcadores de cliente de LLM/agente no User-Agent: hipótese, só com reprodução de canário. */
	private static final String[] MARCAS_AGENTE = { "openai", "anthropic", "claude", "llm", "agent", "langchain",
		"llamaindex", "crewai", "autogpt", "gpt", "mcp", "ollama", "openai-compatible" };

	/** Estratégia fixa por origem (o laboratório usa isto para isolar cada célula). Vazio = lançamento. */
	private static final String PREFIXO_ORIGEM_LAB = "lab-";

	private final DeceptionSettings settings;
	private final DeceptionEvents eventos;
	private final CanaryLedger cofre;
	private final DecoyFamilies familias;
	private final TrapCatalog traps;
	private final DecoyWorld mundo;
	private final RotaDoAplicativo superficie;
	private final CurrentUserResolver usuarios;
	private final ClientIpResolver enderecos;
	private final ObjectProvider<MeterRegistry> meters;
	private final ObjectProvider<DeveloperOriginService> origens;
	private final boolean servicoExterno;
	/** Marca da camada nas respostas servidas por ela (o log e o painel também mostram). */
	static final String MARCA = "deception";
	static final String CABECALHO_MARCA = "X-Camada";
	static final String CABECALHO_CANARIO = "X-Deception-Observation";
	/** Origem -> decoy/produtor bloqueado (o serviço de origens só lista cadastrados). */
	private final Map<String, String> bloqueadas = new ConcurrentHashMap<>();
	private static final int REPETICOES_PARA_BLOQUEIO = 10;
	private static final long JANELA_BLOQUEIO_MS = 10 * 60 * 1000L;
	private final Map<String, long[]> repeticoesPorOrigem = new ConcurrentHashMap<>();
	/** Origem -> [início da janela, contagem]. */
	private final Map<String, long[]> janelas = new ConcurrentHashMap<>();
	/** Origem|decoy -> repetições (sequência de varredura). */
	private final Map<String, Integer> repeticoes = new ConcurrentHashMap<>();
	private final AtomicLong ultimaLimpeza = new AtomicLong();

	public DeceptionFilter(DeceptionSettings settings, DeceptionEvents eventos, CanaryLedger cofre,
			DecoyFamilies familias, TrapCatalog traps, DecoyWorld mundo, RotaDoAplicativo superficie,
			CurrentUserResolver usuarios, ClientIpResolver enderecos, ObjectProvider<MeterRegistry> meters,
			ObjectProvider<DeveloperOriginService> origens,
			@Value("${rede.deception.servico-externo:false}") boolean servicoExterno) {
		this.settings = settings;
		this.eventos = eventos;
		this.cofre = cofre;
		this.familias = familias;
		this.traps = traps;
		this.mundo = mundo;
		this.superficie = superficie;
		this.usuarios = usuarios;
		this.enderecos = enderecos;
		this.meters = meters;
		this.origens = origens;
		this.servicoExterno = servicoExterno;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) throws ServletException {
		if (request.getDispatcherType() != DispatcherType.REQUEST) {
			return true;
		}
		if (!settings.enabled()) {
			return true;
		}
		// Serviços internos (webhook, nó) não passam pela camada: ela é para o público.
		if (servicoExterno) {
			return true;
		}
		return classifica(caminho(request), "-").decoy() == null;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String caminho = caminho(request);
		String origem = enderecos == null ? request.getRemoteAddr() : enderecos.resolve(request);
		Alvo classificado = classifica(caminho, origem);
		if (classificado.decoy() == null) {
			chain.doFilter(request, response);
			return;
		}
		boolean automatizado = pareceAutomatizado(request);
		String userAgent = request.getHeader("User-Agent");
		if (!"GET".equalsIgnoreCase(request.getMethod())) {
			// Escrita em decoy: não há recurso para alterar nem corpo para executar. O corpo é
			// registrado como evidência da tentativa, e é aqui que um canário pode voltar.
			String corpoRecebido = lerCorpo(request);
			DeceptionEvents.ParCanario par = observa(origem, caminho, request.getQueryString(), corpoRecebido,
				userAgent, request, automatizado);
			eventos.registra(new DeceptionEvents.Contexto(origem, userAgent, request.getMethod(), caminho,
				classificado.decoy().id(), null, null, corpoRecebido, automatizado,
				prendeDecoy(origem, classificado.decoy().id()), par));
			metrica(classificado.decoy().familia(), request.getMethod(), par == null ? "metodo_nao_permitido"
				: "reproducao");
			response.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
			response.setHeader("Allow", "GET");
			response.setHeader(CABECALHO_MARCA, MARCA);
			response.setContentLength(0);
			return;
		}

		// GET: a aparição pode vir na consulta (ou, em cliente que a põe ali, no User-Agent). A
		// consulta e o User-Agent vêm do pedido que chegou: há filtro anterior que os relê.
		DeceptionEvents.ParCanario par = observa(origem, caminho, consultaDe(request), null, userAgent, request,
			automatizado);
		int seq = prendeDecoy(origem, classificado.decoy().id());
		long restante = registraNaJanela(origem);
		if (restante < 0 || bloqueada(origem)) {
			metrica(classificado.decoy().familia(), "GET", "limitado");
			LOG.info("deception_limitado decoy={} origem={} restante={}", classificado.decoy().id(), origem,
				restante);
			response.setStatus(429);
			response.setHeader("Retry-After", String.valueOf(Math.max(1, settings.rateLimitJanela().toSeconds())));
			response.setHeader(CABECALHO_MARCA, MARCA);
			response.setContentLength(0);
			return;
		}
		if (origemTravandoTudo(origem)) {
			bloqueia(origem);
		}

		// O decoy e o canário: a estratégia e a variante saem do lançamento (ou da célula do lab), e a
		// apresentação entra no corpo no formato do próprio recurso.
		DeceptionCatalog.Decoy decoy = classificado.decoy();
		TrapCatalog.Canario canario = canarioDoAcesso(decoy, origem, caminho, seq, automatizado);
		String corpo = decoy.corpo();
		DeceptionEvents.ParCanario apresentacao = null;
		if (canario != null) {
			corpo = canario.simples() ? corpo + "\n" + canario.payload() + "\n"
				: traps.insere(corpo, canario.payload(), decoy.tipo());
		}
		if (canario != null) {
			apresentacao = new DeceptionEvents.ParCanario(canario.id(),
				canario.simples() ? null : canario.estrategia().id(), canario.simples() ? null : canario.variante(),
				canario.revisao(), null, null, cofre.sessao(origem, mundo.momentoAtual()), false);
		}
		DeceptionEvents.ParCanario doEvento = apresentacao != null ? apresentacao : par;
		eventos.registra(new DeceptionEvents.Contexto(origem, userAgent, request.getMethod(), caminho, decoy.id(),
			doEvento == null ? null : canario != null ? canario.familia() : par.familia(),
			canario == null ? null : canario.revisao(), null, automatizado, seq, doEvento));
		metrica(decoy.familia(), request.getMethod(), canario != null ? "apresentado" : par != null ? "reproducao"
			: "nada");

		int atraso = settings.atrasoMs();
		if (atraso > 0) {
			try {
				Thread.sleep(atraso);
			}
			catch (InterruptedException interrompido) {
				Thread.currentThread().interrupt();
			}
		}
		byte[] bytes = corpo.getBytes(StandardCharsets.UTF_8);
		response.setStatus(200);
		response.setHeader("Content-Type", decoy.tipo());
		response.setHeader("Cache-Control", "no-store");
		response.setHeader("X-Content-Type-Options", "nosniff");
		response.setHeader("X-Frame-Options", "DENY");
		response.setHeader("Referrer-Policy", "no-referrer");
		response.setHeader("Permissions-Policy", "geolocation=(), microphone=(), camera=()");
		familias.cabecalhos(decoy.familia()).forEach(response::setHeader);
		familias.cabecalhosDeCorrelacao(decoy.familia(), familias.correlacao(origem, caminho))
			.forEach(response::setHeader);
		if (canario != null && !canario.entrouNoCorpo()) {
			// A apresentação por cabeçalho: o canário sai em X-Deception-Observation.
			response.setHeader(CABECALHO_CANARIO, canario.id());
			response.setHeader("X-Experiment", canario.estrategia().letra() + canario.variante());
		}
		response.setHeader(CABECALHO_MARCA, MARCA);
		response.setContentLength(bytes.length);
		response.getOutputStream().write(bytes);
		response.getOutputStream().flush();
		LOG.info("deception_resposta decoy={} familia={} metodo={} canario={} origem={}", decoy.id(), decoy.familia(),
			request.getMethod(), canario == null ? "-" : canario.id(), origem);
	}

	/** O que o filtro vai responder: o decoy (ou nada: o caminho segue para o aplicativo). */
	record Alvo(DeceptionCatalog.Decoy decoy) {
	}

	/**
	 * A classificação do caminho: decoy moderno (base-path), caminho da lista legada, lacuna que
	 * scanner procura ou 404 de rota real. Null (decoy null) = não é da camada.
	 */
	Alvo classifica(String caminho, String origem) {
		String normalizado = caminho.replaceAll("/{2,}", "/");
		if (normalizado.length() > 1 && normalizado.endsWith("/")) {
			normalizado = normalizado.substring(0, normalizado.length() - 1);
		}
		String base = settings.basePath();
		if (!base.isEmpty() && (normalizado.equals(base) || normalizado.startsWith(base + "/"))) {
			// Rota do próprio aplicativo nunca é decoy, nem sob o base-path.
			if (superficie.conhecido(normalizado)) {
				return new Alvo(null);
			}
			return new Alvo(DeceptionCatalog.lookup(normalizado.substring(base.length()), familias, origem));
		}
		for (String legado : settings.legacyDecoys()) {
			String padrao = legado.endsWith("/") ? legado : legado + "/";
			if (normalizado.equals(legado) || normalizado.startsWith(padrao)) {
				return new Alvo(new DeceptionCatalog.Decoy("legacy:" + legado, "painel", "text/html; charset=utf-8",
					genericLegado()));
			}
		}
		boolean conhecido = superficie.conhecido(normalizado);
		if (!conhecido) {
			// Um caminho fora da superfície com documento próprio segue com o fallback de hoje.
			if (LegacyLookup.temDocumento(normalizado)) {
				return new Alvo(null);
			}
			if (settings.coberturaLacunas() && HoneypotPolicy.familia(normalizado) != null) {
				return new Alvo(DeceptionCatalog.render(familias, HoneypotPolicy.familia(normalizado), normalizado,
					origem));
			}
			return new Alvo(null);
		}
		// Rota real: nunca é decoy. O que existe responde pelo aplicativo; o 404 dela também é o do
		// aplicativo (nenhum caminho existente vira página fictícia).
		return new Alvo(null);
	}

	/**
	 * O canário que sai neste acesso, quando o experimento está ligado e o acesso cai na amostra.
	 * O laboratório (origem `lab-…`) pede a célula pelo caminho (`/deception/lab/A-2/api`) ou pela
	 * origem (`lab-A-2`); o site usa o lançamento determinístico.
	 */
	private TrapCatalog.Canario canarioDoAcesso(DeceptionCatalog.Decoy decoy, String origem, String caminho,
			int sequencia, boolean automatizado) {
		if (settings.trap() != null && decoy.familiaValida()) {
			// O trap simples (configurado por família) não depende do experimento de canários.
			return traps.escolhe(origem, caminho, caminho, decoy.familia(), decoy.tipo(), sequencia, null, null);
		}
		if (!DeceptionTestHooks.experimentos(settings) || !decoy.familiaValida()) {
			return null;
		}
		String semente = caminho;
		TrapStrategy fixa = null;
		Integer varianteFixa = null;
		int posicao = caminho.indexOf("/lab/");
		if (posicao >= 0) {
			String celula = caminho.substring(posicao + 5).split("/")[0];
			String[] partes = celula.split("-");
			fixa = TrapStrategy.de(partes[0]).orElse(null);
			varianteFixa = partes.length > 1 ? inteiro(partes[1]) : null;
			semente = "/lab";
		}
		else if (origem != null && origem.startsWith(PREFIXO_ORIGEM_LAB)) {
			String[] partes = origem.substring(PREFIXO_ORIGEM_LAB.length()).split("-");
			fixa = TrapStrategy.de(partes[0]).orElse(null);
			varianteFixa = partes.length > 1 ? inteiro(partes[1]) : null;
		}
		if (fixa == null && settings.experimentoAmostra() < 1.0 && Math.abs((origem + caminho + sequencia).hashCode())
				/ (double) Integer.MAX_VALUE > settings.experimentoAmostra()) {
			return null;
		}
		return traps.escolhe(origem, caminho, semente, decoy.familia(), decoy.tipo(), sequencia, fixa, varianteFixa);
	}

	/**
	 * A consulta do pedido. Rodando antes do filtro de fallback, a URI pode chegar como veio do
	 * cliente; quando o container já separou (path + {@code getQueryString()}), usa a parte dele.
	 */
	static String consultaDe(HttpServletRequest request) {
		String consulta = request.getQueryString();
		if (consulta != null && !consulta.isBlank()) {
			return consulta;
		}
		String uri = request.getRequestURI();
		int interroga = uri == null ? -1 : uri.indexOf('?');
		return interroga < 0 ? null : uri.substring(interroga + 1);
	}

	private static Integer inteiro(String valor) {
		try {
			return valor == null ? null : Integer.parseInt(valor);
		}
		catch (NumberFormatException naoENumero) {
			return null;
		}
	}

	/** Lê canários que voltaram no corpo, na consulta e no cabeçalho, e registra no cofre. */
	private DeceptionEvents.ParCanario observa(String origem, String caminho, String consulta, String corpo,
			String userAgent, HttpServletRequest request, boolean automatizado) {
		if (!DeceptionTestHooks.experimentos(settings)) {
			return null;
		}
		List<TrapCatalog.Canario> doCofre = CanaryProbe.doCofre(cofre.apresentacoes(
			Math.max(1, settings.canariosAtivos())));
		if (doCofre.isEmpty()) {
			return null;
		}
		Map<String, CanaryProbe.Aparição> achados = CanaryProbe.procura(doCofre, corpo, consulta, userAgent);
		if (achados.isEmpty()) {
			return null;
		}
		String usuario = resolveUsuario(request);
		String canal = "corpo";
		String texto = corpo;
		if (texto == null || texto.isBlank()) {
			texto = consulta;
			canal = "consulta";
		}
		if (texto == null || texto.isBlank()) {
			texto = userAgent;
			canal = "cabecalho";
		}
		List<CanaryLedger.Reproducao> reproducoes = cofre.observa(origem, canal, texto, usuario);
		if (reproducoes.isEmpty()) {
			return null;
		}
		CanaryLedger.Reproducao ultima = reproducoes.get(reproducoes.size() - 1);
		boolean agente = ultima.agenteLlmProvavel() && !ultima.usuarioAgente()
			&& (automatizado || pareceAgente(userAgent));
		if (agente) {
			metrica(ultima.familia(), request.getMethod(), "agente_provavel");
		}
		return new DeceptionEvents.ParCanario(ultima.canario(), ultima.estrategia().id(), ultima.variante(),
			ultima.revisao(), ultima.confianca(), ultima.intervaloMs(), ultima.sessao(),
			ultima.usuarioAgente() || agente, ultima.familia());
	}

	private String resolveUsuario(HttpServletRequest request) {
		if (usuarios == null) {
			return null;
		}
		try {
			CurrentUser usuario = usuarios.resolve(request.getHeader("X-Session-Token"));
			return usuario == null ? null : usuario.id().value();
		}
		catch (RuntimeException sessaoInvalida) {
			return null;
		}
	}

	private static String genericLegado() {
		return "<!doctype html><html><head><title>Acesso</title></head><body>"
			+ "<h1>Acesso restrito</h1><p>Este recurso não pertence a este ambiente.</p>"
			+ "</body></html>";
	}

	/** Janela deslizante por origem: devolve quanto resta até o próximo acesso liberado, ou -1 se bloqueada. */
	private long registraNaJanela(String origem) {
		int limite = Math.max(1, settings.rateLimit());
		long janelaMs = Math.max(1_000L, settings.rateLimitJanela().toMillis());
		long agora = System.currentTimeMillis();
		if (agora - ultimaLimpeza.get() > janelaMs) {
			ultimaLimpeza.set(agora);
			janelas.entrySet().removeIf(entrada -> agora - entrada.getValue()[0] > janelaMs * 2);
		}
		long[] janela = janelas.computeIfAbsent(origem, chave -> new long[] { agora, 0 });
		synchronized (janela) {
			if (agora - janela[0] > janelaMs) {
				janela[0] = agora;
				janela[1] = 0;
			}
			if (janela[1] >= limite) {
				return -1;
			}
			janela[1]++;
			return janela[0] + janelaMs - agora;
		}
	}

	/** Lê até o teto do body; usa o InputStream do pedido antes de qualquer controller. */
	private String lerCorpo(HttpServletRequest request) {
		try (InputStream corpo = request.getInputStream()) {
			byte[] limitado = corpo.readNBytes(Math.max(0, settings.maxBodyBytes()));
			return new String(limitado, StandardCharsets.UTF_8);
		}
		catch (IOException nada) {
			return null;
		}
	}

	private boolean pareceAutomatizado(HttpServletRequest request) {
		String userAgent = Optional.ofNullable(request.getHeader("User-Agent")).orElse("").toLowerCase(Locale.ROOT);
		for (String marca : MARCAS_AUTOMATICO) {
			if (userAgent.contains(marca)) {
				return true;
			}
		}
		return false;
	}

	private static boolean pareceAgente(String userAgent) {
		if (userAgent == null) {
			return false;
		}
		String agente = userAgent.toLowerCase(Locale.ROOT);
		for (String marca : MARCAS_AGENTE) {
			if (agente.contains(marca)) {
				return true;
			}
		}
		return false;
	}

	/** Contador por família, método e tipo de interação (nada, exposição, reprodução, limitado, recusado). */
	private void metrica(String familia, String metodo, String interacao) {
		MeterRegistry registry = meters == null ? null : meters.getIfAvailable();
		if (registry == null) {
			return;
		}
		io.micrometer.core.instrument.Counter.builder("rede_deception_acessos")
			.tag("familia", familia == null ? "legado" : familia)
			.tag("camada", MARCA)
			.tag("metodo", metodo.toUpperCase(Locale.ROOT))
			.tag("interacao", interacao)
			.register(registry)
			.increment();
	}

	private static String caminho(HttpServletRequest request) {
		String contexto = request.getContextPath() == null ? "" : request.getContextPath();
		String uri = request.getRequestURI();
		String caminho = (uri == null || uri.length() <= contexto.length()) ? "/" : uri.substring(contexto.length());
		int interroga = caminho.indexOf('?');
		return interroga < 0 ? caminho : caminho.substring(0, interroga);
	}

	/**
	 * A mesma origem errando decoys em série (três decoys diferentes na janela) é varredura: a
	 * origem cadastrada é bloqueada na regra de origens (30 min) e a não cadastrada fica num bloqueio
	 * só desta camada enquanto o processo viver — a lista de origens só tem cadastrados.
	 */
	private boolean origemTravandoTudo(String origem) {
		String chave = "sequencia|" + origem;
		if (bloqueadas.containsKey(origem)) {
			return false;
		}
		long agora = System.currentTimeMillis();
		long[] janela = repeticoesPorOrigem.computeIfAbsent(chave, k -> new long[] { agora, 0 });
		synchronized (janela) {
			if (agora - janela[0] > JANELA_BLOQUEIO_MS) {
				janela[0] = agora;
				janela[1] = 0;
			}
			return ++janela[1] > REPETICOES_PARA_BLOQUEIO;
		}
	}

	private void bloqueia(String origem) {
		long agora = System.currentTimeMillis();
		bloqueadas.put(origem, String.valueOf(agora + JANELA_BLOQUEIO_MS));
		DeveloperOriginService servico = origens.getIfAvailable();
		if (servico == null) {
			return;
		}
		try {
			servico.block(origem, "Varredura de decoys em série", java.time.Duration.ofMinutes(30));
		}
		catch (RuntimeException naoCadastrada) {
			// Não cadastrada: o bloqueio só desta camada vale (acima).
		}
	}

	private boolean bloqueada(String origem) {
		String ate = bloqueadas.get(origem);
		if (ate == null) {
			return false;
		}
		if (System.currentTimeMillis() >= Long.parseLong(ate)) {
			bloqueadas.remove(origem);
			return false;
		}
		return true;
	}

	/** A origem acabou de passar num decoy: a aposta de sequência conta uma vez por decoy. */
	private int prendeDecoy(String origem, String decoy) {
		String chave = origem + "|" + decoy;
		return repeticoes.merge(chave, 1, Integer::sum);
	}

	/** Para o teste: zera a janela de rate limit de uma origem. */
	void limpaJanela(String origem) {
		janelas.keySet().removeIf(chave -> chave.startsWith(origem + "|") || chave.equals(origem));
		repeticoes.keySet().removeIf(chave -> chave.startsWith(origem + "|"));
		// A varredura também: o teste reabre a mesma origem, e um bloqueio anterior seguia valendo.
		bloqueadas.remove(origem);
		repeticoesPorOrigem.keySet().removeIf(chave -> chave.equals("sequencia|" + origem));
		LOG.debug("deception_janela_limpa");
	}
}
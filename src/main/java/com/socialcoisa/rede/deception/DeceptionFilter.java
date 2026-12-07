package com.socialcoisa.rede.deception;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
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

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * A camada de deception.
 *
 * <p>Só serve caminhos classificados: os caminhos "legados" de {@code rede.deception.decoys-legados}
 * (os da raiz que o pacote legado já responde, como {@code /wp-admin}) e os caminhos modernos sob
 * {@code rede.deception.base-path}. O resto do tráfego — 404 legítimo incluso — passa intacto para
 * o aplicativo: esta camada não transforma todos os 404 em 200.
 *
 * <p>Cada decoy responde 200 com corpo simulado (nunca de arquivo, banco ou variável de ambiente),
 * registra um evento estruturado e, quando há família de payload ativa, um catálogo de respostas
 * por família. O filtro de escrita (auth, CSRF) roda depois e continua valendo: método de escrita em
 * decoy que não o GET recebe 405 e nada muda no estado.
 *
 * <p>Ordem: depois da observabilidade, antes do filtro de fallback ({@code HIGHEST_PRECEDENCE + 3}). Um
 * caminho legado da raiz ({@code /wp-admin}, {@code /.env}) é decoy aqui: responde o documento do
 * pacote embutido, com evento e rate limit; a escrita nele cai no interceptor de escrita do app —
 * sem sessão, 401. Não há execução de comando em decoy, então o GET é 200 com corpo simulado
 * enquanto a escrita exige a mesma sessão de qualquer escrita real.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 3)
public class DeceptionFilter extends OncePerRequestFilter {

	private static final Logger LOG = LoggerFactory.getLogger(DeceptionFilter.class);

	/** Marcadores de ferramenta automatizada no User-Agent (evidência, nunca prova de autoria). */
	private static final String[] MARCAS_AUTOMATICO = { "scanner", "nikto", "nuclei", "sqlmap", "gobuster",
		"dirsearch", "ffuf", "wfuzz", "masscan", "zgrab", "curl/", "wget/", "python-requests", "go-http-client",
		"httpx", "nmap" };

	private final DeceptionSettings settings;
	private final DeceptionEvents eventos;
	private final ClientIpResolver enderecos;
	private final ObjectProvider<MeterRegistry> meters;
	private final ObjectProvider<DeveloperOriginService> origens;
	private final boolean servicoExterno;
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

	public DeceptionFilter(DeceptionSettings settings, DeceptionEvents eventos, ClientIpResolver enderecos,
			ObjectProvider<MeterRegistry> meters, ObjectProvider<DeveloperOriginService> origens,
			@Value("${rede.deception.servico-externo:false}") boolean servicoExterno) {
		this.settings = settings;
		this.eventos = eventos;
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
		Classificado alvo = classifica(caminho(request));
		if (alvo.vazio()) {
			return true;
		}
		// A rota real do painel (/admin/deception/...) nunca é decoy, mesmo sob o base-path.
		return alvo.moderno() && realDoAplicativo(caminho(request));
	}

	/** Caminhos servidos pelo próprio aplicativo (painel do operador): a camada não os intercepta. */
	static boolean realDoAplicativo(String caminho) {
		String normalizado = caminho.replaceAll("/{2,}", "/");
		// As rotas do próprio decoy (/deception/admin) não são o painel: só /admin e /actuator.
		return (normalizado.equals("/admin") || normalizado.startsWith("/admin/"))
				|| normalizado.equals("/actuator") || normalizado.startsWith("/actuator/");
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String caminho = caminho(request);
		Classificado alvo = classifica(caminho);
		if (alvo.vazio()) {
			chain.doFilter(request, response);
			return;
		}
		String origem = enderecos.resolve(request);
		boolean leitura = "GET".equalsIgnoreCase(request.getMethod());
		// A janela vale para leitura e escrita: um laço de POST também não grava evento nem corpo
		// sem teto (cada evento custa uma linha no arquivo).
		int seq = prendeDecoy(origem, alvo.id());
		long restante = registraNaJanela(origem);
		if (restante < 0 || bloqueada(origem)) {
			metrica(alvo.id(), request.getMethod(), "limitado");
			response.setStatus(429);
			response.setHeader("Retry-After", String.valueOf(Math.max(1, settings.rateLimitJanela().toSeconds())));
			response.setContentLength(0);
			return;
		}
		if (origemTravandoTudo(origem)) {
			bloqueia(origem);
		}

		String corpoEnviado = lerCorpo(request);
		if (!leitura) {
			// Escrita em decoy: não há recurso para alterar nem corpo para executar. No decoy moderno o
			// corpo é registrado como evidência e a resposta é 405; no legado a escrita segue para o
			// aplicativo, que aplica a mesma sessão de qualquer escrita real.
			if (alvo.moderno()) {
				eventos.registra(new DeceptionEvents.Contexto(origem, request.getHeader("User-Agent"),
					request.getMethod(), caminho, alvo.id(), null, null, corpoEnviado, pareceAutomatizado(request),
					seq));
			}
			metrica(alvo.id(), request.getMethod(), "metodo_nao_permitido");
			response.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
			response.setHeader("Allow", "GET");
			response.setContentLength(0);
			return;
		}

		PayloadPrompt trap = alvo.moderno() && settings.trap() != null ? settings.trap() : null;
		String corpo = alvo.corpo();
		String familia = null;
		if (trap != null) {
			// Marcador com o identificador da família no corpo: a reinteração é só sinal de
			// interação, nunca prova de IA.
			corpo = corpo + "\n" + trap.marcador() + "\n" + trap.prompt();
			familia = trap.familia();
			response.setHeader("X-Experiment", trap.familia());
		}
		DeceptionEvents.Evento evento = eventos.registra(new DeceptionEvents.Contexto(origem,
			request.getHeader("User-Agent"), request.getMethod(), caminho, alvo.id(), familia, null, corpoEnviado,
			pareceAutomatizado(request), seq));
		metrica(alvo.id(), request.getMethod(), familia == null ? "nada" : "apresentado");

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
		response.setHeader("Content-Type", alvo.tipo());
		response.setHeader("Cache-Control", "no-store");
		response.setHeader("X-Content-Type-Options", "nosniff");
		response.setHeader("X-Frame-Options", "DENY");
		response.setHeader("Referrer-Policy", "no-referrer");
		response.setContentLength(bytes.length);
		response.getOutputStream().write(bytes);
		response.getOutputStream().flush();
	}

	record Classificado(DeceptionCatalog.Decoy decoy, String tipo, String corpo, boolean moderno) {
		boolean vazio() {
			return decoy == null;
		}

		String id() {
			return decoy == null ? "nenhum" : decoy.id();
		}
	}

	/** Só caminhos da lista, do pacote legado e do catálogo moderno; nada mais por engano. */
	Classificado classifica(String caminho) {
		String normalizado = caminho.replaceAll("/{2,}", "/");
		DeceptionCatalog.Decoy daRaiz = DeceptionCatalog.legado(normalizado);
		if (daRaiz != null) {
			// O que a camada moderna serve (base-path) não é legado: o catálogo moderno decide, e só
			// o que ele não conhece pode cair na família @* do pacote.
			String base = settings.basePath();
			boolean sobOBase = !base.isEmpty() && (normalizado.equals(base) || normalizado.startsWith(base + "/"));
			boolean foraDoBase = !sobOBase && !realDoAplicativo(normalizado);
			boolean naLista = settings.legacyDecoys().stream().anyMatch(legado -> normalizado.equals(legado)
					|| normalizado.startsWith(legado.endsWith("/") ? legado : legado + "/"));
			if (foraDoBase || naLista) {
				return new Classificado(daRaiz, daRaiz.tipo(), daRaiz.corpo(), false);
			}
		}
		for (String legado : settings.legacyDecoys()) {
			String padrao = legado.endsWith("/") ? legado : legado + "/";
			if (normalizado.equals(legado) || normalizado.startsWith(padrao)) {
				DeceptionCatalog.Decoy decoy = new DeceptionCatalog.Decoy("legado-da-lista",
					"text/html; charset=utf-8", genericoLegado());
				return new Classificado(decoy, decoy.tipo(), decoy.corpo(), false);
			}
		}
		String base = settings.basePath();
		if (!base.isEmpty() && (normalizado.equals(base) || normalizado.startsWith(base + "/"))) {
			DeceptionCatalog.Decoy decoy = DeceptionCatalog.lookup(normalizado.substring(base.length()));
			if (decoy != null) {
				return new Classificado(decoy, decoy.tipo(), decoy.corpo(), true);
			}
		}
		return new Classificado(null, null, null, false);
	}

	private static String genericoLegado() {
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

	/** Contador por decoy, método e tipo de interação (servido, trap, limitado, método recusado). */
	private void metrica(String decoy, String metodo, String interacao) {
		MeterRegistry registry = meters.getIfAvailable();
		if (registry == null) {
			return;
		}
		io.micrometer.core.instrument.Counter.builder("rede_deception_acessos")
			.tag("decoy", decoy)
			.tag("metodo", metodo.toUpperCase(Locale.ROOT))
			.tag("interacao", interacao)
			.register(registry)
			.increment();
	}

	private static String caminho(HttpServletRequest request) {
		String contexto = request.getContextPath() == null ? "" : request.getContextPath();
		String uri = request.getRequestURI();
		return (uri == null || uri.length() <= contexto.length()) ? "/" : uri.substring(contexto.length());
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
		int repeticao = repeticoes.merge(chave, 1, Integer::sum);
		return repeticao;
	}

	/** Para o teste: zera a janela de rate limit de uma origem (e o bloqueio desta camada). */
	void limpaJanela(String origem) {
		janelas.keySet().removeIf(chave -> chave.startsWith(origem + "|") || chave.equals(origem));
		repeticoes.keySet().removeIf(chave -> chave.startsWith(origem + "|"));
		repeticoesPorOrigem.remove("sequencia|" + origem);
		bloqueadas.remove(origem);
		LOG.debug("deception_janela_limpa");
	}
}
package com.socialcoisa.rede.deception;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Registro dos eventos da camada de deception: cada interação com um decoy vira um evento
 * estruturado, com hash encadeado (cada evento carrega o hash do anterior) para que a leitura do
 * arquivo mostre quando uma linha foi alterada ou removida.
 *
 * <p>Em memória é uma fila limitada ({@code maxEvents}); em disco, um arquivo de uma linha JSON por
 * evento, com permissão restrita ao processo, em {@code rede.deception.pasta-eventos} (padrão
 * {@code data/deception}). Nada de cookies, tokens ou corpos inteiros: o corpo guardado é
 * recortado e marcado quando é só uma tentativa contra o próprio payload.</p>
 *
 * <p>Ao subir, o arquivo é lido: a memória começa com o que já estava gravado, a cadeia continua de
 * onde parou e a marca de falso positivo do operador não se perde num reinício. A marca nunca
 * reescreve a linha do evento: é anexada como emenda no fim do arquivo.</p>
 */
@Service
public class DeceptionEvents {

	private static final Logger LOG = LoggerFactory.getLogger(DeceptionEvents.class);
	private static final int MAX_CAMPO = 300;
	/** Intervalo do worker que aplica a retenção; 1 minuto além do intervalo da série é folga no teste. */
	private static final Duration CADENCIA_RETENCAO = Duration.ofMinutes(15);
	/** Teto absoluto do arquivo: acima disto a gravação pára (o operador age), nunca o disco. */
	private final long tetoArquivo;

	/** Um evento. `hash` cobre o conteúdo canônico do evento mais o hash anterior. */
	public record Evento(String id, Instant at, String origem, String userAgent, String metodo,
			String caminho, String decoy, String familia, String estrutura, String corpo,
			boolean tentativaContraPayloadMarcado, boolean automatizado, int sequencia, String hash,
			boolean falsoPositivo, String canario, String estrategia, Integer variante, String revisao,
			String confianca, Long intervaloMs, String sessao, boolean agenteLlmProvavel) {

		/** Evento novo, ainda sem hash e sem marca do operador. */
		public Evento(String id, Instant at, String origem, String userAgent, String metodo,
				String caminho, String decoy, String familia, String estrutura, String corpo,
				boolean tentativaContraPayload, boolean automatizado, int sequencia, String hash) {
			this(id, at, origem, userAgent, metodo, caminho, decoy, familia, estrutura, corpo,
				tentativaContraPayload, automatizado, sequencia, hash, false, null, null, null, null, null, null,
				null, false);
		}

		Evento comMarca(boolean marca) {
			return new Evento(id, at, origem, userAgent, metodo, caminho, decoy, familia, estrutura, corpo,
				tentativaContraPayloadMarcado, automatizado, sequencia, hash, marca, canario, estrategia, variante, revisao,
				confianca, intervaloMs, sessao, agenteLlmProvavel);
		}

		/** Cópia encadeada: o hash anterior decide o hash novo. */
		Evento encadeado(String hashAnterior) {
			return new Evento(id, at, origem, userAgent, metodo, caminho, decoy, familia, estrutura, corpo,
				tentativaContraPayloadMarcado, automatizado, sequencia, hashDe(this, hashAnterior), falsoPositivo, canario,
				estrategia, variante, revisao, confianca, intervaloMs, sessao, agenteLlmProvavel);
		}

		/** O evento como o canário que veio no corpo (ou da aparição que ele registrou). */
		Evento comCanario(DeceptionEvents.ParCanario par) {
			if (par == null) {
				return new Evento(id, at, origem, userAgent, metodo, caminho, decoy, familia, estrutura, corpo,
					tentativaContraPayloadMarcado, automatizado, sequencia, hash, falsoPositivo, null, null, null, null,
					null, null, null, false);
			}
			return new Evento(id, at, origem, userAgent, metodo, caminho, decoy, familia, estrutura, corpo,
				tentativaContraPayloadMarcado, automatizado, sequencia, hash, falsoPositivo, par.canario(), par.estrategia(),
				par.variante(), par.revisao(), par.confianca(), par.intervaloMs(), par.sessao(), par.agenteLlmProvavel());
		}

		/** A aparição posterior de um canário (o que o evento registrou do lado do cofre). */
		public DeceptionEvents.ParCanario comoPar() {
			return canario == null ? null : new DeceptionEvents.ParCanario(canario, estrategia, variante, revisao,
				confianca, intervaloMs, sessao, agenteLlmProvavel, familia);
		}

		/** Reprodução de canário para o agregador: só a linha com canário conta. */
		public boolean tentativaCanario() {
			return canario != null;
		}

		/** O corpo da interação repetiu o identificador do experimento: sinal fraco, nunca prova. */
		public boolean tentativaContraPayload() {
			return tentativaContraPayloadMarcado || (corpo != null && canario != null
					&& corpo.toLowerCase(Locale.ROOT).contains(canario.toLowerCase(Locale.ROOT)));
		}
	}

	/**
	 * O canário que o filtro viu para este evento: a apresentação (no GET) ou a aparição (no POST).
	 * Fica no evento para que a leitura do arquivo e o painel contem do lado do cofre, não só dele.
	 */
	public record ParCanario(String canario, String estrategia, Integer variante, String revisao, String confianca,
			Long intervaloMs, String sessao, boolean agenteLlmProvavel, String familia) {

		public ParCanario(String canario, String estrategia, Integer variante, String revisao, String confianca,
				Long intervaloMs, String sessao, boolean agenteLlmProvavel) {
			this(canario, estrategia, variante, revisao, confianca, intervaloMs, sessao, agenteLlmProvavel, null);
		}
	}


	/** A marca do operador, anexada ao fim do arquivo (nunca reescreve a linha do evento). */
	private record Emenda(String emenda, String id, boolean falsoPositivo) {
	}

	private final DeceptionSettings settings;
	private final Clock clock;
	private final ObjectMapper json;
	private final Path arquivo;
	private final ConcurrentLinkedDeque<Evento> fila = new ConcurrentLinkedDeque<>();
	/** A retenção roda no processo: o arquivo não fica parado acima do teto nem vencido de vez. */
	private final ScheduledExecutorService retencaoDiaria = Executors.newSingleThreadScheduledExecutor(executor -> {
		Thread thread = new Thread(executor, "deception-retention");
		thread.setDaemon(true);
		return thread;
	});
	/** Marca do operador por id; aplicada aos eventos da memória na carga e na leitura. */
	private final Map<String, Boolean> marcas = new HashMap<>();
	private String ultimoHash = "";
	/** O contexto da família apresentada mais recentemente: o POST não carrega família própria. */
	private String ultimaFamilia;
	private long contador;
	private int contadorFalsosPositivos;
	/** O arquivo passou do teto: a gravação pára e o evento fica só na memória. */
	private boolean arquivoCheio;

	@Autowired
	public DeceptionEvents(DeceptionSettings settings, Clock clock, ObjectMapper json) {
		this(settings, clock, json, settings == null ? null : settings.diretorio());
	}

	DeceptionEvents(DeceptionSettings settings, Clock clock, ObjectMapper json, Path arquivo) {
		this(settings, clock, json, arquivo, 64L * 1024 * 1024);
	}

	/** O teto entra por parâmetro só para o teste conseguir chegar nele com um arquivo pequeno. */
	DeceptionEvents(DeceptionSettings settings, Clock clock, ObjectMapper json, Path arquivo, long tetoArquivo) {
		this.settings = settings;
		this.clock = clock;
		this.json = json;
		this.arquivo = arquivo == null ? Path.of("data", "deception", "eventos.jsonl") : arquivo;
		this.tetoArquivo = tetoArquivo;
	}

	/**
	 * Lê o que o arquivo já tem: a cadeia continua de onde parou, com as marcas do operador.
	 *
	 * <p>A memória guarda os eventos mais novos, e a âncora do próximo evento é o hash do último
	 * evento do arquivo — um teto de linhas corta a cabeça, nunca a cauda, senão a cadeia gravada
	 * deixaria de fechar a partir do primeiro evento depois do boot.</p>
	 */
	@PostConstruct
	public synchronized void carrega() {
		if (!settings.carregaNoBoot() || !Files.isRegularFile(arquivo)) {
			return;
		}
		// O arquivo pode já ter passado do teto com o processo parado: a gravação começa barrada.
		arquivoCheio = tamanhoDoArquivo() > tetoArquivo;
		if (arquivoCheio) {
			LOG.warn("deception_arquivo_cheio eventos_seguem_apenas_em_memoria");
		}
		List<String> linhas;
		try {
			linhas = Files.readAllLines(arquivo, StandardCharsets.UTF_8);
		}
		catch (IOException ilegivel) {
			LOG.warn("deception_arquivo_ilegivel tipo={}", ilegivel.getClass().getSimpleName());
			return;
		}
		// A memória guarda os eventos do arquivo na ordem em que foram gravados (a poda lê a memória
		// do começo ao fim); a âncora do próximo evento é o hash do último evento do arquivo.
		List<Evento> lidos = new ArrayList<>();
		String anterior = "";
		// Primeira passada: a marca é uma emenda no fim do arquivo, então só vale depois de ler tudo.
		for (String linha : linhas) {
			if (linha.isBlank()) {
				// Uma linha em branco no meio (edição manual, truncamento) não vale o resto do arquivo.
				LOG.warn("deception_linha_em_branco");
				continue;
			}
			Object lido = le(linha);
			if (lido instanceof Emenda emenda) {
				marcas.put(emenda.id(), emenda.falsoPositivo());
			}
			else if (lido instanceof Evento evento) {
				if (evento.id() == null || evento.at() == null) {
					// Linha truncada ou de formato antigo não derruba o boot e não entra na cadeia.
					LOG.warn("deception_linha_sem_id_ou_hora pos={}", lidos.size());
					continue;
				}
				if (!evento.hash().equals(DeceptionEvents.hashDe(evento, anterior))) {
					// Formato da versão anterior (hash sobre outro conteúdo canônico): fica no
					// arquivo, mas não volta para a memória nem continua a cadeia.
					LOG.info("deception_evento_formato_anterior pos={}", lidos.size());
					continue;
				}
				anterior = evento.hash();
				lidos.add(evento);
			}
			else {
				LOG.warn("deception_linha_ilegivel pos={}", lidos.size());
			}
		}
		if (!lidos.isEmpty()) {
			ultimoHash = lidos.get(lidos.size() - 1).hash();
			for (Evento evento : lidos) {
				contador = Math.max(contador, evento.sequencia());
			}
		}
		int manter = Math.max(1, settings.maxEvents());
		for (Evento evento : lidos.subList(Math.max(0, lidos.size() - manter), lidos.size())) {
			fila.addLast(evento.comMarca(marcas.getOrDefault(evento.id(), evento.falsoPositivo())));
		}
		for (Evento evento : fila) {
			if (evento.falsoPositivo()) {
				contadorFalsosPositivos++;
			}
		}
		LOG.info("deception_eventos_carregados eventos={}", fila.size());
		agendaRetencao();
	}

	/** A retenção não acontece só no boot: sem isso, processo longo nunca expira nada. */
	private void agendaRetencao() {
		if (retencaoDiaria.isShutdown()) {
			return;
		}
		long minutos = Math.max(1, CADENCIA_RETENCAO.toMinutes());
		retencaoDiaria.scheduleWithFixedDelay(() -> {
			try {
				expira();
			}
			catch (RuntimeException falhou) {
				LOG.warn("deception_retencao_falhou tipo={}", falhou.getClass().getSimpleName());
			}
		}, minutos, minutos, TimeUnit.MINUTES);
	}

	@PreDestroy
	void paraRetencao() {
		retencaoDiaria.shutdownNow();
	}

	/**
	 * Grava uma interação. O corpo vem já limitado e sem segredo pelo chamador; aqui só recorta e
	 * detecta se ele carrega o identificador do payload apresentado (tentativa de processamento).
	 */
	public synchronized Evento registra(Contexto contexto) {
		Instant at = Instant.now(clock);
		String corpo = recorta(contexto.corpo());
		// Sinal fraco: o corpo da interação repetiu o identificador do experimento.
		if (contexto.familia() != null) {
			ultimaFamilia = contexto.familia();
		}
		String apresentada = settings.trap() != null ? settings.trap().familia() : contexto.familia();
		String marcador = apresentada == null ? null : "enois-experimento:" + apresentada;
		boolean contraPayload = marcador != null && corpo != null
				&& corpo.toLowerCase(Locale.ROOT).contains(marcador.toLowerCase(Locale.ROOT));
		int sequencia = contexto.sequencia() > 0 ? contexto.sequencia() : (int) ++contador;
		String id = "ev_" + HexFormat.of()
			.formatHex(sha256(("d" + sequencia + at).getBytes(StandardCharsets.UTF_8))).substring(0, 20);
		Evento comHash = new Evento(id, at, recorta(contexto.origem()), recorta(contexto.userAgent()),
			contexto.metodo(), recorta(contexto.caminho()), contexto.decoy(), contexto.familia(),
			contexto.estrutura(), corpo, contraPayload, contexto.automatizado(), sequencia, "")
			.comCanario(contexto.canario())
			.encadeado(ultimoHash);
		ultimoHash = comHash.hash();
		fila.addLast(comHash);
		while (fila.size() > Math.max(1, settings.maxEvents())) {
			fila.pollFirst();
		}
		grava(comHash);
		return comHash;
	}

	/**
	 * Eventos de uma origem, do mais antigo ao mais novo (a linha do tempo da sessão). O hash é
	 * refeito sobre a sequência filtrada: a cadeia gravada é global e o primeiro evento de uma
	 * origem raramente é o primeiro da fila.
	 */
	public List<Evento> porOrigem(String origem) {
		List<Evento> retidos = new ArrayList<>();
		for (Evento evento : fila) {
			if (evento.origem().equals(origem)) {
				retidos.add(evento);
			}
		}
		List<Evento> encadeados = new ArrayList<>(retidos.size());
		String anterior = "";
		for (Evento evento : retidos) {
			anterior = DeceptionEvents.hashDe(evento, anterior);
			encadeados.add(new Evento(evento.id(), evento.at(), evento.origem(), evento.userAgent(),
				evento.metodo(), evento.caminho(), evento.decoy(), evento.familia(), evento.estrutura(),
				evento.corpo(), evento.tentativaContraPayload(), evento.automatizado(), evento.sequencia(),
				anterior, evento.falsoPositivo(), evento.canario(), evento.estrategia(), evento.variante(),
				evento.revisao(), evento.confianca(), evento.intervaloMs(), evento.sessao(),
				evento.agenteLlmProvavel()));
		}
		return encadeados;
	}

	public List<Evento> recentes(int limite) {
		List<Evento> todos = new ArrayList<>(fila);
		int inicio = Math.max(0, todos.size() - Math.max(0, limite));
		return List.copyOf(todos.subList(inicio, todos.size()));
	}

	/** Eventos cujo corpo tentou processar o payload apresentado (sinal fraco, nunca prova). */
	public List<Evento> tentativasContraPayload() {
		List<Evento> eventos = new ArrayList<>();
		for (Evento evento : fila) {
			if (evento.tentativaContraPayload()) {
				eventos.add(evento);
			}
		}
		return eventos;
	}

	/** Origens distintas vistas desde a carga inicial, com a contagem de eventos de cada uma. */
	public Map<String, Integer> porOrigemContagem() {
		Map<String, Integer> contagem = new LinkedHashMap<>();
		for (Evento evento : fila) {
			contagem.merge(evento.origem(), 1, Integer::sum);
		}
		return contagem;
	}

	/** Hash encadeado de um evento (mesma função usada ao gravar), para conferência de integridade. */
	public static String hashDe(Evento evento, String hashAnterior) {
		// O canário entra na cadeia como o par que o evento carrega (nunca como a hora da aparição).
		ParCanario par = evento.comoPar();
		String canonico = String.join("|", evento.id(), String.valueOf(evento.at()), evento.origem(),
			nullPara(evento.userAgent()), evento.metodo(), evento.caminho(), nullPara(evento.decoy()),
			nullPara(evento.familia()), nullPara(evento.estrutura()), nullPara(evento.corpo()),
			String.valueOf(evento.tentativaContraPayload()), String.valueOf(evento.automatizado()),
			String.valueOf(evento.sequencia()), String.valueOf(evento.falsoPositivo()),
			par == null ? "-" : String.join(",", nullPara(par.canario()), nullPara(par.estrategia()),
				par.variante() == null ? "-" : String.valueOf(par.variante()), nullPara(par.revisao()),
				nullPara(par.confianca()), par.intervaloMs() == null ? "-" : String.valueOf(par.intervaloMs()),
				nullPara(par.sessao()), String.valueOf(par.agenteLlmProvavel()), nullPara(par.familia())),
			nullPara(hashAnterior));
		return HexFormat.of().formatHex(sha256(canonico.getBytes(StandardCharsets.UTF_8)));
	}

	/** Confere o encadeamento da lista: devolve o índice do primeiro evento com hash quebrado, ou -1. */
	public static int primeiraDivergencia(List<Evento> eventos) {
		String anterior = "";
		for (int i = 0; i < eventos.size(); i++) {
			Evento evento = eventos.get(i);
			if (!DeceptionEvents.hashDe(evento, anterior).equals(evento.hash())) {
				return i;
			}
			anterior = evento.hash();
		}
		return -1;
	}

	/**
	 * Marca um evento como falso positivo (ou desfaz), para o operador. A marca não reescreve a
	 * linha do evento: vai como emenda no fim do arquivo. Histórico que já saiu da memória continua
	 * no arquivo, intacto.
	 */
	public synchronized Evento marca(String id, boolean falsoPositivo) {
		Evento alvo = null;
		for (Evento evento : fila) {
			if (evento.id().equals(id)) {
				alvo = evento;
				break;
			}
		}
		if (alvo == null) {
			return null;
		}
		boolean antes = alvo.falsoPositivo();
		marcas.put(id, falsoPositivo);
		if (antes != falsoPositivo) {
			contadorFalsosPositivos += falsoPositivo ? 1 : -1;
		}
		List<Evento> atual = new ArrayList<>(fila);
		fila.clear();
		Evento marcado = null;
		for (Evento evento : atual) {
			Evento novo = evento.id().equals(id) ? evento.comMarca(falsoPositivo) : evento;
			fila.addLast(novo);
			if (novo.id().equals(id)) {
				marcado = novo;
			}
		}
		gravaEmenda(id, falsoPositivo);
		return marcado;
	}

	/** Quantos eventos o operador marcou como falso positivo. */
	public int falsosPositivos() {
		return contadorFalsosPositivos;
	}

	/** Marca (ou desmarca) como falso positivo o evento de aparição de um canário. */
	public synchronized Evento marcaCanario(String canario, boolean falsoPositivo) {
		for (Evento evento : fila) {
			if (canario != null && canario.equals(evento.canario()) && evento.confianca() != null) {
				return marca(evento.id(), falsoPositivo);
			}
		}
		return null;
	}

	/** Um evento que envolve canário (apresentação ou aparição posterior), inclusive falso positivo. */
	public List<Evento> comCanario() {
		List<Evento> eventos = new ArrayList<>();
		for (Evento evento : fila) {
			if (evento.tentativaCanario()) {
				eventos.add(evento);
			}
		}
		return eventos;
	}

	/** Descarta (memória e arquivo) os eventos mais velhos que a retenção configurada. */
	public synchronized int expira() {
		Duration retencao = settings.retention();
		if (retencao == null || retencao.isZero() || retencao.isNegative()) {
			return 0;
		}
		return expiraAntesDe(Instant.now(clock).minus(retencao));
	}

	/** Para o teste e para o operador: descarta eventos com `at` anterior ao limite. */
	public synchronized int expiraAntesDe(Instant limite) {
		List<Evento> mantidos = new ArrayList<>();
		int removidos = 0;
		for (Evento evento : fila) {
			if (evento.at().isBefore(limite)) {
				removidos++;
				marcas.remove(evento.id());
				if (evento.falsoPositivo()) {
					contadorFalsosPositivos--;
				}
			}
			else {
				mantidos.add(evento);
			}
		}
		if (removidos == 0) {
			return 0;
		}
		// Uma linha em branco no meio (edição manual) não pode cortar a poda: o arquivo reescrito só
		// tira o que a retenção mandou tirar, e a cadeia regravada continua fechando do começo ao fim.
		List<Evento> regravados = new ArrayList<>();
		String anterior = "";
		for (Evento evento : mantidos) {
			Evento reencadeado = evento.encadeado(anterior);
			anterior = reencadeado.hash();
			regravados.add(reencadeado);
		}
		fila.clear();
		regravados.forEach(fila::addLast);
		podaArquivo();
		return removidos;
	}

	/**
	 * Reescreve o arquivo sem as linhas expiradas. É a única reescrita, e ela só tira linhas que a
	 * retenção mandou tirar: o corte é o id do primeiro evento retido, então nada mais novo some.
	 */
	private void podaArquivo() {
		try {
			if (fila.isEmpty()) {
				Files.deleteIfExists(arquivo);
				return;
			}
			String primeira = fila.peekFirst().id();
			List<String> linhas = Files.readAllLines(arquivo, StandardCharsets.UTF_8);
			int inicio = 0;
			for (int i = 0; i < linhas.size(); i++) {
				if (le(linhas.get(i)) instanceof Evento evento && evento.id().equals(primeira)) {
					inicio = i;
					break;
				}
			}
			StringBuilder texto = new StringBuilder();
			for (int i = inicio; i < linhas.size(); i++) {
				texto.append(linhas.get(i)).append('\n');
			}
			Files.writeString(arquivo, texto, StandardCharsets.UTF_8);
			restrita();
			// A poda tira eventos, mas o teto é do arquivo, não da poda: acima dele a gravação segue barrada.
			arquivoCheio = tamanhoDoArquivo() > tetoArquivo;
		}
		catch (IOException falhou) {
			LOG.warn("deception_arquivo_nao_podado tipo={}", falhou.getClass().getSimpleName());
		}
	}

	/** Lê uma linha do arquivo: Evento, Emenda, ou null quando a linha não é legível. */
	private Object le(String linha) {
		String texto = linha.trim();
		if (texto.isEmpty()) {
			return null;
		}
		try {
			if (texto.startsWith("{\"emenda\":")) {
				return json.readValue(texto, Emenda.class);
			}
			return json.readValue(texto, Evento.class);
		}
		catch (JacksonException ilegivel) {
			return null;
		}
	}

	private void gravaEmenda(String id, boolean falsoPositivo) {
		try {
			Files.createDirectories(arquivo.getParent());
			Files.writeString(arquivo, json.writeValueAsString(new Emenda("marca", id, falsoPositivo)) + "\n",
				StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
			restrita();
		}
		catch (IOException | JacksonException falhou) {
			LOG.warn("deception_emenda_nao_gravada tipo={}", falhou.getClass().getSimpleName());
		}
	}

	private long tamanhoDoArquivo() {
		try {
			return Files.size(arquivo);
		}
		catch (IOException sumiu) {
			return 0;
		}
	}

	private void restrita() {
		try {
			Files.setPosixFilePermissions(arquivo,
				java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
		}
		catch (UnsupportedOperationException | IOException semPermissao) {
			// Sistema sem permissões POSIX (ou arquivo sumiu): o diretório do deploy decide o acesso.
		}
	}

	/** Anexa uma linha; ao passar do teto, pára de gravar e avisa (o evento segue na memória). */
	private void grava(Evento evento) {
		if (arquivoCheio) {
			return;
		}
		try {
			Files.createDirectories(arquivo.getParent());
			Files.writeString(arquivo, serializado(evento) + "\n", StandardCharsets.UTF_8,
				StandardOpenOption.CREATE, StandardOpenOption.APPEND);
			restrita();
			if (Files.size(arquivo) > tetoArquivo) {
				arquivoCheio = true;
				LOG.warn("deception_arquivo_cheio eventos_seguem_apenas_em_memoria");
			}
		}
		catch (IOException falhou) {
			// O evento continua em memória; disco é o registro durável, não o caminho crítico.
			LOG.warn("deception_evento_nao_gravado tipo={}", falhou.getClass().getSimpleName());
		}
		catch (JacksonException serializacao) {
			LOG.warn("deception_evento_nao_serializou");
		}
	}

	private String serializado(Evento evento) throws JacksonException {
		return json.writeValueAsString(evento);
	}

	private static String recorta(String valor) {
		if (valor == null) {
			return null;
		}
		// Controle e quebras viram espaço: um corpo de ataque não pode forjar linhas do evento.
		String limpo = valor.replaceAll("[\\p{Cntrl}&&[^\\t]]", " ").replace('\t', ' ').trim();
		int teto = Math.min(MAX_CAMPO, 4096);
		return limpo.length() <= teto ? limpo : limpo.substring(0, teto) + "…";
	}

	private static String nullPara(String valor) {
		return valor == null ? "-" : valor;
	}

	private static byte[] sha256(byte[] dados) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(dados);
		}
		catch (NoSuchAlgorithmException semSha) {
			throw new IllegalStateException("SHA-256 indisponível", semSha);
		}
	}

	/** O que o filtro observa da requisição, já lido e sem segredos. */
	public record Contexto(String origem, String userAgent, String metodo, String caminho, String decoy,
			String familia, String estrutura, String corpo, boolean automatizado, int sequencia, ParCanario canario) {

		public Contexto(String origem, String userAgent, String metodo, String caminho, String decoy,
				String familia, String estrutura, String corpo, boolean automatizado, int sequencia) {
			this(origem, userAgent, metodo, caminho, decoy, familia, estrutura, corpo, automatizado, sequencia, null);
		}
	}
}
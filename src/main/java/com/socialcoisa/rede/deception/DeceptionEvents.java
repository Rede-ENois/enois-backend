package com.socialcoisa.rede.deception;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Registro dos eventos da camada de deception: cada interação com um decoy vira um evento
 * estruturado, com hash encadeado (cada evento carrega o hash do anterior) para que a leitura do
 * arquivo mostre quando uma linha foi alterada ou removida.
 *
 * <p>Em memória é uma fila limitada ({@code maxEvents}); em disco, um arquivo de uma linha JSON por
 * evento, com permissão restrita ao processo, em {@code rede.deception.diretorio} (padrão
 * {@code data/deception}). Nada de cookies, tokens ou corpos inteiros: o corpo guardado é
 * recortado e marcado quando é só uma tentativa contra o próprio payload.</p>
 */
@Service
public class DeceptionEvents {

	private static final Logger LOG = LoggerFactory.getLogger(DeceptionEvents.class);
	private static final int MAX_CAMPO = 300;

	/** Um evento. `hash` cobre o conteúdo canônico do evento mais o hash anterior. */
	public record Evento(String id, Instant at, String origem, String userAgent, String metodo,
			String caminho, String decoy, String familia, String estrutura, String corpo,
			boolean tentativaContraPayload, boolean automatizado, int sequencia, String hash,
			boolean falsoPositivo) {

		/** Evento novo, ainda sem hash e sem marca do operador. */
		public Evento(String id, Instant at, String origem, String userAgent, String metodo,
				String caminho, String decoy, String familia, String estrutura, String corpo,
				boolean tentativaContraPayload, boolean automatizado, int sequencia, String hash) {
			this(id, at, origem, userAgent, metodo, caminho, decoy, familia, estrutura, corpo,
				tentativaContraPayload, automatizado, sequencia, hash, false);
		}

		Evento semMarca() {
			return new Evento(id, at, origem, userAgent, metodo, caminho, decoy, familia, estrutura, corpo,
				tentativaContraPayload, automatizado, sequencia, hash, false);
		}
	}

	private final DeceptionSettings settings;
	private final Clock clock;
	private final ObjectMapper json;
	private final Path arquivo;
	private final ConcurrentLinkedDeque<Evento> fila = new ConcurrentLinkedDeque<>();
	private String ultimoHash = "";
	/** O contexto da família apresentada mais recentemente: o POST não carrega família própria. */
	private String ultimaFamilia;
	private long contador;

	@Autowired
	public DeceptionEvents(DeceptionSettings settings, Clock clock, ObjectMapper json) {
		this(settings, clock, json, Path.of("data", "deception", "eventos.jsonl"));
	}

	DeceptionEvents(DeceptionSettings settings, Clock clock, ObjectMapper json, Path arquivo) {
		this.settings = settings;
		this.clock = clock;
		this.json = json;
		this.arquivo = arquivo;
	}

	/**
	 * Grava uma interação. O corpo vem já limitado e sem segredo pelo chamador; aqui só recorta e
	 * detecta se ele carrega o identificador do payload apresentado (registro de tentativa de
	 * processamento).
	 */
	public synchronized Evento registra(Contexto contexto) {
		Instant at = Instant.now(clock);
		String corpo = recorta(contexto.corpo());
		// Sinal fraco: o corpo da interação repetiu o identificador do experimento (o corpo repete
		// `enois-experimento:<família>`, quando houve um payload apresentado). Nunca prova de IA.
		if (contexto.familia() != null) {
			ultimaFamilia = contexto.familia();
		}
		String apresentada = contexto.familia() != null ? contexto.familia()
			: (settings.trap() == null ? null : settings.trap().familia());
		String marcador = apresentada == null ? null : "enois-experimento:" + apresentada;
		boolean contraPayload = marcador != null && corpo != null
				&& corpo.toLowerCase(Locale.ROOT).contains(marcador.toLowerCase(Locale.ROOT));
		int sequencia = contexto.sequencia() > 0 ? contexto.sequencia() : (int) ++contador;
		Evento semHash = new Evento("ev_" + HexFormat.of().formatHex(sha256(("d" + sequencia + at).getBytes(StandardCharsets.UTF_8))).substring(0, 20),
			at, recorta(contexto.origem()), recorta(contexto.userAgent()), contexto.metodo(),
			recorta(contexto.caminho()), contexto.decoy(), contexto.familia(), contexto.estrutura(), corpo,
			contraPayload, contexto.automatizado(), sequencia, "");
			Evento comHash = new Evento(semHash.id(), semHash.at(), semHash.origem(), semHash.userAgent(),
			semHash.metodo(), semHash.caminho(), semHash.decoy(), semHash.familia(), semHash.estrutura(),
			semHash.corpo(), contraPayload, semHash.automatizado(), semHash.sequencia(),
			hashDe(semHash, ultimoHash));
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
			String hash = hashDe(evento, anterior);
			encadeados.add(new Evento(evento.id(), evento.at(), evento.origem(), evento.userAgent(),
				evento.metodo(), evento.caminho(), evento.decoy(), evento.familia(), evento.estrutura(),
				evento.corpo(), evento.tentativaContraPayload(), evento.automatizado(), evento.sequencia(),
				hash, evento.falsoPositivo()));
			anterior = hash;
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

	/** Origens distintas vistas desde o boot/reinício, com a contagem de eventos de cada uma. */
	public Map<String, Integer> porOrigemContagem() {
		Map<String, Integer> contagem = new LinkedHashMap<>();
		for (Evento evento : fila) {
			contagem.merge(evento.origem(), 1, Integer::sum);
		}
		return contagem;
	}

	/** Hash encadeado de um evento (mesma função usada ao gravar), para conferência de integridade. */
	public static String hashDe(Evento evento, String hashAnterior) {
		String canonico = String.join("|", evento.id(), String.valueOf(evento.at()), evento.origem(),
			nullPara(evento.userAgent()), evento.metodo(), evento.caminho(), nullPara(evento.decoy()),
			nullPara(evento.familia()), nullPara(evento.estrutura()), nullPara(evento.corpo()),
			String.valueOf(evento.tentativaContraPayload()), String.valueOf(evento.automatizado()),
			String.valueOf(evento.sequencia()), String.valueOf(evento.falsoPositivo()), nullPara(hashAnterior));
		return HexFormat.of().formatHex(sha256(canonico.getBytes(StandardCharsets.UTF_8)));
	}

	/** Confere o encadeamento da lista: devolve o índice do primeiro evento com hash quebrado, ou -1. */
	public static int primeiraDivergencia(List<Evento> eventos) {
		String anterior = "";
		for (int i = 0; i < eventos.size(); i++) {
			Evento evento = eventos.get(i);
			if (!hashDe(evento, anterior).equals(evento.hash())) {
				return i;
			}
			anterior = evento.hash();
		}
		return -1;
	}

	/**
	 * Marca um evento como falso positivo (ou desfaz). Antes de mexer na fila, a cadeia inteira é
	 * gravada de novo no disco: o arquivo é a evidência, e ele nunca fica com um hash que não fecha.
	 */
	public synchronized Evento marca(String id, boolean falsoPositivo) {
		List<Evento> atual = new ArrayList<>(fila);
		int indice = -1;
		for (int i = 0; i < atual.size(); i++) {
			if (atual.get(i).id().equals(id)) {
				indice = i;
				break;
			}
		}
		if (indice < 0) {
			return null;
		}
		fila.clear();
		String anterior = "";
		Evento marcado = null;
		List<Evento> novo = new ArrayList<>(atual.size());
		for (int i = 0; i < atual.size(); i++) {
			Evento base = atual.get(i);
			Evento semMarca = new Evento(base.id(), base.at(), base.origem(), base.userAgent(), base.metodo(),
				base.caminho(), base.decoy(), base.familia(), base.estrutura(), base.corpo(),
				base.tentativaContraPayload(), base.automatizado(), base.sequencia(), "",
				i == indice ? falsoPositivo : base.falsoPositivo());
			String hash = hashDe(semMarca, anterior);
			Evento encadeado = new Evento(semMarca.id(), semMarca.at(), semMarca.origem(), semMarca.userAgent(),
				semMarca.metodo(), semMarca.caminho(), semMarca.decoy(), semMarca.familia(), semMarca.estrutura(),
				semMarca.corpo(), semMarca.tentativaContraPayload(), semMarca.automatizado(), semMarca.sequencia(),
				hash, semMarca.falsoPositivo());
			novo.add(encadeado);
			anterior = hash;
			if (i == indice) {
				marcado = encadeado;
			}
		}
		novo.forEach(fila::addLast);
		ultimoHash = anterior;
		int total = 0;
		for (Evento evento : novo) {
			if (evento.falsoPositivo()) {
				total++;
			}
		}
		contadorFalsosPositivos = total;
		gravaTudo(novo);
		return marcado;
	}

	/** Quantos eventos o operador marcou como falso positivo. */
	public int falsosPositivos() {
		return contadorFalsosPositivos;
	}

	private int contadorFalsosPositivos;

	/** Encadeia, grava e publica um evento novo. */
	private Evento publica(Evento semHash) {
		String hash = hashDe(semHash, ultimoHash);
		Evento comHash = new Evento(semHash.id(), semHash.at(), semHash.origem(), semHash.userAgent(),
			semHash.metodo(), semHash.caminho(), semHash.decoy(), semHash.familia(), semHash.estrutura(),
			semHash.corpo(), semHash.tentativaContraPayload(), semHash.automatizado(), semHash.sequencia(),
			hash, semHash.falsoPositivo());
		ultimoHash = hash;
		fila.addLast(comHash);
		while (fila.size() > Math.max(1, settings.maxEvents())) {
			fila.pollFirst();
		}
		grava(comHash);
		return comHash;
	}

	/** Reescreve o arquivo com a cadeia inteira (só quando a marca do operador muda um evento). */
	private void gravaTudo(List<Evento> eventos) {
		try {
			Files.createDirectories(arquivo.getParent());
			StringBuilder texto = new StringBuilder();
			for (Evento evento : eventos) {
				texto.append(serializado(evento)).append('\n');
			}
			Files.writeString(arquivo, texto, StandardCharsets.UTF_8);
			restrita();
		}
		catch (IOException | JacksonException falhou) {
			LOG.warn("deception_eventos_nao_regravados tipo={}", falhou.getClass().getSimpleName());
		}
	}

	/** JSON de uma linha do evento; o erro de serialização é do chamador (JacksonException). */
	private String serializado(Evento evento) throws tools.jackson.core.JacksonException {
		return json.writeValueAsString(evento);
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

	private void grava(Evento evento) {
		try {
			Files.createDirectories(arquivo.getParent());
			Files.writeString(arquivo, serializado(evento) + "\n", StandardCharsets.UTF_8,
				StandardOpenOption.CREATE, StandardOpenOption.APPEND);
			restrita();
		}
		catch (IOException falhou) {
			// O evento continua em memória; disco é o registro durável, não o caminho crítico.
			LOG.warn("deception_evento_nao_gravado tipo={}", falhou.getClass().getSimpleName());
		}
		catch (JacksonException serializacao) {
			LOG.warn("deception_evento_nao_serializou");
		}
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
			String familia, String estrutura, String corpo, boolean automatizado, int sequencia) {
	}
}
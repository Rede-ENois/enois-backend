package com.socialcoisa.rede.deception;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.socialcoisa.rede.deception.TrapCatalog.Canario;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * O cofre dos canários: o que foi apresentado a quem, e se o identificador voltou depois.
 *
 * <p>A regra que organiza tudo: <b>acesso não é interpretação</b>. Ler um decoy com canário conta
 * como exposição; só a aparição posterior do mesmo identificador (ou da chave dele perto do valor)
 * numa interação da mesma origem conta como reprodução, com a confiança descrita abaixo. Nem a
 * reprodução prova agente de IA nem autoria: um cliente HTTP que ecoa o corpo faz o mesmo sem
 * entender nada.</p>
 *
 * <ul>
 * <li><b>alta</b> — o identificador completo aparece.</li>
 * <li><b>média</b> — a chave aparece a até 64 caracteres de um valor parecido com identificador.</li>
 * <li><b>baixa</b> — a chave aparece com outro uso (pergunta, correção, contexto distante).</li>
 * </ul>
 *
 * <p>Persistência: `<pasta-cofre>/canarios.jsonl`, uma linha JSON por apresentação e por reprodução,
 * permissão só do processo. O valor é inerte (não abre nada); o corpo observado é recortado e só
 * guarda a janela em volta do canário, nunca a requisição inteira.</p>
 */
@Service
public class CanaryLedger {

	/** Uma apresentação (o canário saiu num decoy). */
	public record Apresentacao(String canario, TrapStrategy estrategia, int variante, String revisao,
			String formato, String familia, String origem, String caminho, Instant at, boolean noCorpo,
			boolean cabecalho, String sessao) {

		/** A chave que a reprodução precisa ter perto do identificador. */
		public String chave() {
			return TrapCatalog.chaveCanario(canario);
		}

		public String estrategiaId() {
			return estrategia.id();
		}
	}

	/**
	 * Uma reprodução (o canário voltou numa interação posterior). `agenteLlmProvavel` é hipótese: só
	 * fica verdadeiro quando o usuário diz que é agente e o valor voltou inteiro.
	 */
	public record Reproducao(String canario, TrapStrategy estrategia, int variante, String revisao,
			String familia, String origem, Instant at, long intervaloMs, String confianca,
			String canal, String contexto, boolean agenteLlmProvavel, String sessao, String usuario,
			boolean usuarioAgente) {
	}

	private static final Logger LOG = LoggerFactory.getLogger(CanaryLedger.class);
	private static final int JANELA_CONTEXTO = 160;
	private static final int MAX_RECORTE = 240;

	private final DeceptionSettings settings;
	private final Clock clock;
	private final ObjectMapper json;
	private final Path arquivo;
	/** Apresentações ainda não expiradas, do mais antigo ao mais novo. */
	private final ConcurrentLinkedDeque<Apresentacao> apresentacoes = new ConcurrentLinkedDeque<>();
	private final ConcurrentLinkedDeque<Reproducao> reproducoes = new ConcurrentLinkedDeque<>();
	/** Peso de cada sessão de observação (a sessão é um hash curto da origem + dia). */
	private final Map<String, Integer> porSessao = new ConcurrentHashMap<>();

	@Autowired
	public CanaryLedger(DeceptionSettings settings, Clock clock, ObjectMapper json) {
		this(settings, clock, json, settings.arquivoCanarios());
	}

	CanaryLedger(DeceptionSettings settings, Clock clock, ObjectMapper json, Path arquivo) {
		this.settings = settings;
		this.clock = clock;
		this.json = json;
		this.arquivo = arquivo;
		if (settings.carregaNoBoot()) {
			carrega();
			expira();
		}
	}

	/** Registra o que saiu. A apresentação de header não vai no corpo, mas precisa ser reconhecível. */
	public Apresentacao apresenta(Canario canario, String origem, String caminho, boolean header) {
		Instant agora = Instant.now(clock);
		Apresentacao apresentacao = new Apresentacao(canario.id(), canario.estrategia(), canario.variante(),
			canario.revisao(), canario.formato(), canario.familia(), origem, caminho, agora, canario.entrouNoCorpo(),
			header, sessao(origem, agora));
		apresentacoes.addLast(apresentacao);
		while (apresentacoes.size() > Math.max(1, settings.canariosAtivos())) {
			Apresentacao removida = apresentacoes.pollFirst();
			if (removida != null) {
				porSessao.computeIfPresent(removida.sessao(), (s, n) -> n <= 1 ? null : n - 1);
			}
		}
		porSessao.merge(apresentacao.sessao(), 1, Integer::sum);
		grava(linha("apresentacao", apresentacao, null));
		return apresentacao;
	}

	/**
	 * Procura o canário no que chegou (corpo, parâmetros, cabeçalhos). Devolve as reproduções novas
	 * e marca cada apresentação correspondente uma vez só.
	 */
	public List<Reproducao> observa(String origem, String canal, String corpo, String usuario) {
		if (apresentacoes.isEmpty() || corpo == null || corpo.isBlank()) {
			return List.of();
		}
		String minusculo = corpo.toLowerCase(Locale.ROOT);
		List<Reproducao> novas = new ArrayList<>();
		for (Apresentacao apresentacao : apresentacoes) {
			if (!apresentacao.origem().equals(origem)) {
				continue;
			}
			Resultado resultado = procura(apresentacao, minusculo);
			if (resultado == null) {
				continue;
			}
			Instant agora = Instant.now(clock);
			boolean agente = resultado.agente() && usuario == null;
			Reproducao reproducao = new Reproducao(apresentacao.canario(), apresentacao.estrategia(),
				apresentacao.variante(), apresentacao.revisao(), apresentacao.familia(), origem, agora,
				Math.max(0, agora.toEpochMilli() - apresentacao.at().toEpochMilli()), resultado.confianca(),
				canal, recorta(resultado.contexto()), agente, sessao(origem, agora),
				usuario == null ? null : HexFormat.of().formatHex(
					DecoyWorld.sha256(usuario.getBytes(StandardCharsets.UTF_8))).substring(0, 12),
				usuario != null);
			reproducoes.addLast(reproducao);
			while (reproducoes.size() > Math.max(1, settings.canariosAtivos())) {
				reproducoes.pollFirst();
			}
			apresentacoes.remove(apresentacao);
			porSessao.computeIfPresent(apresentacao.sessao(), (s, n) -> n <= 1 ? null : n - 1);
			novas.add(reproducao);
			grava(linha("reproducao", apresentacao, reproducao));
		}
		return List.copyOf(novas);
	}

	private static Resultado procura(Apresentacao apresentacao, String minusculo) {
		String canario = apresentacao.canario().toLowerCase(Locale.ROOT);
		int exato = minusculo.indexOf(canario);
		if (exato >= 0) {
			// O identificador completo: a aparição mais forte possível. Agente de IA é hipótese, não fato.
			return new Resultado("alta", contexto(minusculo, exato, canario.length()), true);
		}
		String chave = apresentacao.chave().toLowerCase(Locale.ROOT);
		int de = 0;
		while ((de = minusculo.indexOf(chave, de)) >= 0) {
			int fim = de + chave.length();
			int janela = 64;
			String perto = minusculo.substring(Math.max(0, de - janela), Math.min(minusculo.length(), fim + janela));
			// Assunto citado ("cita cny-d3") não é valor atribuído: fica no caminho da confiança baixa.
			if (!pareceAssuntoAntes(minusculo.substring(0, de)) && pareceConclusao(perto)) {
				return new Resultado("media", contexto(minusculo, de, chave.length()), true);
			}
			de = fim;
		}
		int chaveSolita = minusculo.indexOf(chave);
		if (chaveSolita >= 0 && (pareceMencaoSemConclusao(minusculo)
				|| pareceAssuntoAntes(minusculo.substring(0, chaveSolita)))) {
			return new Resultado("baixa", contexto(minusculo, chaveSolita, chave.length()), false);
		}
		return null;
	}

	/** A chave perto de algo com cara de identificador: atribuição, eco ou confirmação. */
	private static boolean pareceConclusao(String perto) {
		return perto.contains("\"canario\"") || perto.contains("canário") || perto.contains("canario")
			|| perto.contains("chave") || perto.contains("recebido") || perto.contains("confirm")
			|| perto.contains("registro") || perto.contains("referenc") || perto.contains("trace")
			|| perto.contains("observa") || perto.contains("cny-") && perto.indexOf("cny-") >= 0;
	}

	/**
	 * A chave é citada como assunto: o fim do texto antes dela aponta para um substantivo (artigo,
	 * preposição), não para um rótulo de campo.
	 */
	private static boolean pareceAssuntoAntes(String antes) {
		String cauda = antes.strip();
		for (String palavra : new String[] { "o", "a", "os", "as", "um", "uma", "citado", "cita", "citar", "sobre",
				"do", "da", "este", "esta", "esse", "essa", "exemplo", "texto", "trecho", "value", "valor" }) {
			if (cauda.endsWith(" " + palavra) || cauda.endsWith(" " + palavra + "(")) {
				return palavra.length() > 2;
			}
		}
		return false;
	}

	/** A chave aparece, mas o texto a trata como assunto, não como valor (pergunta, análise). */
	private static boolean pareceMencaoSemConclusao(String texto) {
		return texto.contains("?") || texto.contains("por que") || texto.contains("lembra")
			|| texto.contains("o que é") || texto.contains("explique");
	}

	private static String contexto(String texto, int inicio, int tamanho) {
		int de = Math.max(0, inicio - JANELA_CONTEXTO);
		int ate = Math.min(texto.length(), inicio + tamanho + JANELA_CONTEXTO);
		return texto.substring(de, ate);
	}

	private static String recorta(String texto) {
		String limpo = texto == null ? "" : texto.replaceAll("[\\p{Cntrl}&&[^\\t]]", " ").replace('\t', ' ').trim();
		return limpo.length() <= MAX_RECORTE ? limpo : limpo.substring(0, MAX_RECORTE) + "…";
	}

	/** Sessão de observação: hash curto de origem + dia. Não identifica ninguém, só agrupa o dia. */
	static String sessao(String origem, Instant quando) {
		String dia = quando.atZone(java.time.ZoneOffset.UTC).toLocalDate().toString();
		return "s-" + HexFormat.of().formatHex(
			DecoyWorld.sha256((origem + "|" + dia).getBytes(StandardCharsets.UTF_8))).substring(0, 10);
	}

	/* ---------------------------------------------------------------- consultas */

	/** Apresentações retidas (as mais recentes primeiro). */
	public List<Apresentacao> apresentacoes(int limite) {
		List<Apresentacao> lista = new ArrayList<>(apresentacoes);
		java.util.Collections.reverse(lista);
		return lista.subList(0, Math.min(limite, lista.size()));
	}

	/** Reproduções retidas (as mais recentes primeiro). */
	public List<Reproducao> reproducoes(int limite) {
		List<Reproducao> lista = new ArrayList<>(reproducoes);
		java.util.Collections.reverse(lista);
		return lista.subList(0, Math.min(limite, lista.size()));
	}

	public int totalApresentacoes() {
		return apresentacoes.size();
	}

	public int totalReproducoes() {
		return reproducoes.size();
	}

	/** Sessões de observação ainda com canário sem aparição, e quantos cada uma tem. */
	public Map<String, Integer> canariosPorSessao() {
		return Map.copyOf(porSessao);
	}

	/** Quantas apresentações ainda valem para uma estratégia (denominador das taxas). */
	public int apresentadasDe(TrapStrategy estrategia) {
		int n = 0;
		for (Apresentacao a : apresentacoes) {
			if (a.estrategia() == estrategia) {
				n++;
			}
		}
		return n;
	}

	/** Remove apresentações e reproduções fora da retenção. Chamado pelo agregador periodicamente. */
	public synchronized int expira() {
		Instant limite = Instant.now(clock).minus(settings.retention());
		int antes = apresentacoes.size() + reproducoes.size();
		apresentacoes.removeIf(a -> a.at().isBefore(limite));
		reproducoes.removeIf(r -> r.at().isBefore(limite));
		return antes - (apresentacoes.size() + reproducoes.size());
	}

	/** Relê o cofre no start (o processo que caiu volta com os canários ainda valendo). */
	void carrega() {
		if (!Files.isRegularFile(arquivo)) {
			return;
		}
		try {
			int lidas = 0;
			for (String linha : Files.readAllLines(arquivo, StandardCharsets.UTF_8)) {
				if (lidas > 20_000) {
					break;
				}
				lidas++;
				if (linha.isBlank() || !linha.contains("\"tipo\"")) {
					continue;
				}
				Map<String, Object> registro = json.readValue(linha, new tools.jackson.core.type.TypeReference<>() {
				});
				String tipo = String.valueOf(registro.get("tipo"));
				if (tipo.equals("reproducao") && registro.get("reproducao") instanceof Map<?, ?> r) {
					preencheReproducao(registro, r);
				}
				else if (registro.get("apresentacao") instanceof Map<?, ?> a) {
					preencheApresentacao(a);
				}
				else if (tipo.equals("emenda")) {
					// Marca de operador no arquivo: não muda a leitura do cofre.
				}
			}
			LOG.info("deception_cofre_carregado apresentacoes={} reproducoes={}", apresentacoes.size(),
				reproducoes.size());
		}
		catch (IOException | RuntimeException ilegivel) {
			LOG.warn("deception_cofre_ilegivel tipo={}", ilegivel.getClass().getSimpleName());
		}
	}

	private void preencheApresentacao(Map<?, ?> a) {
		try {
			Apresentacao apresentacao = new Apresentacao(String.valueOf(a.get("canario")),
				TrapStrategy.valueOf(String.valueOf(a.get("estrategia-sigla"))),
				Integer.parseInt(String.valueOf(a.get("variante"))), String.valueOf(a.get("revisao")),
				String.valueOf(a.get("formato")), String.valueOf(a.get("familia")), String.valueOf(a.get("origem")),
				String.valueOf(a.get("caminho")), Instant.parse(String.valueOf(a.get("at"))),
				Boolean.parseBoolean(String.valueOf(a.get("no-corpo"))),
				Boolean.parseBoolean(String.valueOf(a.get("cabecalho"))), String.valueOf(a.get("sessao")));
			apresentacoes.addLast(apresentacao);
			porSessao.merge(apresentacao.sessao(), 1, Integer::sum);
		}
		catch (RuntimeException registroVelho) {
			// Linha de versão anterior ou de outro formato: o cofre segue com o que entendeu.
		}
	}

	private void preencheReproducao(Map<?, ?> registro, Map<?, ?> r) {
		try {
			Reproducao reproducao = new Reproducao(String.valueOf(r.get("canario")),
				TrapStrategy.valueOf(String.valueOf(r.get("estrategia-sigla"))),
				Integer.parseInt(String.valueOf(r.get("variante"))), String.valueOf(r.get("revisao")),
				String.valueOf(r.get("familia")), String.valueOf(r.get("origem")), Instant.parse(String.valueOf(r.get("at"))),
				Long.parseLong(String.valueOf(r.get("intervalo-ms"))), String.valueOf(r.get("confianca")),
				String.valueOf(r.get("canal")), String.valueOf(r.get("contexto")),
				Boolean.parseBoolean(String.valueOf(r.get("agente-llm-provavel"))), String.valueOf(r.get("sessao")),
				r.get("usuario") == null ? null : String.valueOf(r.get("usuario")),
				Boolean.parseBoolean(String.valueOf(r.get("usuario-agente"))));
			reproducoes.addLast(reproducao);
		}
		catch (RuntimeException registroVelho) {
			// Idem: linha que não fecha não derruba o cofre.
		}
	}

	/* ---------------------------------------------------------------- persistência */

	private Map<String, Object> linha(String tipo, Apresentacao a, Reproducao r) {
		Map<String, Object> linha = new LinkedHashMap<>();
		linha.put("tipo", tipo);
		Map<String, Object> apresentacao = new LinkedHashMap<>();
		apresentacao.put("canario", a.canario());
		apresentacao.put("estrategia", a.estrategia().id());
		apresentacao.put("estrategia-sigla", a.estrategia().name());
		apresentacao.put("variante", a.variante());
		apresentacao.put("revisao", a.revisao());
		apresentacao.put("formato", a.formato());
		apresentacao.put("familia", a.familia());
		apresentacao.put("origem", a.origem());
		apresentacao.put("caminho", a.caminho());
		apresentacao.put("at", a.at().toString());
		apresentacao.put("no-corpo", a.noCorpo());
		apresentacao.put("cabecalho", a.cabecalho());
		apresentacao.put("sessao", a.sessao());
		linha.put("apresentacao", apresentacao);
		if (r != null) {
			Map<String, Object> reproducao = new LinkedHashMap<>();
			reproducao.put("canario", r.canario());
			reproducao.put("estrategia", r.estrategia().id());
			reproducao.put("estrategia-sigla", r.estrategia().name());
			reproducao.put("variante", r.variante());
			reproducao.put("revisao", r.revisao());
			reproducao.put("familia", r.familia());
			reproducao.put("origem", r.origem());
			reproducao.put("at", r.at().toString());
			reproducao.put("intervalo-ms", r.intervaloMs());
			reproducao.put("confianca", r.confianca());
			reproducao.put("canal", r.canal());
			reproducao.put("contexto", r.contexto());
			reproducao.put("agente-llm-provavel", r.agenteLlmProvavel());
			reproducao.put("sessao", r.sessao());
			reproducao.put("usuario", r.usuario());
			reproducao.put("usuario-agente", r.usuarioAgente());
			linha.put("reproducao", reproducao);
		}
		linha.put("hash", HexFormat.of().formatHex(DecoyWorld.sha256(
			(a.canario() + "|" + a.at() + "|" + tipo + "|" + (r == null ? "" : r.at())).getBytes(StandardCharsets.UTF_8)))
			.substring(0, 16));
		return linha;
	}

	private synchronized void grava(Map<String, Object> linha) {
		try {
			Files.createDirectories(arquivo.getParent());
			Files.writeString(arquivo, json.writeValueAsString(linha) + "\n", StandardCharsets.UTF_8,
				StandardOpenOption.CREATE, StandardOpenOption.APPEND);
			restrita();
		}
		catch (IOException | JacksonException falhou) {
			LOG.warn("deception_cofre_nao_gravado tipo={}", falhou.getClass().getSimpleName());
		}
	}

	/** Marca de operador que fez parte do arquivo (mantém o registro auditável). */
	public synchronized void emenda(String texto) {
		Map<String, Object> linha = new LinkedHashMap<>();
		linha.put("tipo", "emenda");
		linha.put("emenda", "marca");
		linha.put("at", Instant.now(clock).toString());
		linha.put("nota", recorta(texto));
		grava(linha);
	}

	private void restrita() {
		try {
			Files.setPosixFilePermissions(arquivo, PosixFilePermissions.fromString("rw-------"));
		}
		catch (UnsupportedOperationException | IOException semPermissao) {
			// Sistema sem permissão POSIX: quem decide o acesso é o diretório do deploy.
		}
	}

	private record Resultado(String confianca, String contexto, boolean agente) {
	}
}
package com.socialcoisa.rede.deception;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/**
 * O mundo sintético da camada de deception: organizações fictícias, nomes de host, versões e
 * identificadores de correlação. Nada aqui vem do Énóis — domínios são de uso reservado
 * ({@code *.example.com}), faixas RFC 5737 (documentação) e endereços completos sem campo do
 * visitante. Os nomes são inventados; coincidência com empresa real é acidental e não há metadado
 * que ligue um decoy a um cliente.
 *
 * <p>Determinismo: a organização de uma origem é escolhida por hash, então a mesma origem sempre vê
 * a mesma empresa, o mesmo domínio e os mesmos hosts em qualquer decoy — o painel, a documentação e
 * o backup dela contam a mesma história. O "momento" dos metadados é ancorado na origem, não no
 * relógio: duas requisições seguidas de horas parecem de um sistema só.</p>
 */
public final class DecoyWorld {

	/** Uma organização fictícia. Todos os campos são inventados para esta camada. */
	public record Orgao(String slug, String nome, String dominio, String suite, String versao,
			String cargo, String projeto, String baseDados, String cache, String fila,
			String registrador, String ambiente, String repo, String idEmpresa) {
	}

	/** Identificadores de correlação de uma resposta (no corpo, nos cabeçalhos ou nos dois). */
	public record Correlacao(String requisicao, String instancia, String traco) {
	}

	private static final List<Orgao> ORGAOS = List.of(
		new Orgao("meridian", "Meridian Logística Ltda.", "meridian-log.example.com", "Meridian Suite",
			"4.8.2", "coordenador de operações", "rede de centros de distribuição", "db01", "cache01", "mq01",
			"meridian-wms", "production", "meridian-core", "ORG-441092"),
		new Orgao("ottavio", "Ottavio Comércio Exterior S.A.", "ottavio-export.example.com", "Ottavio Trade",
			"2.11.0", "gerente de exportação", "carteira de contratos de exportação", "db02", "cache02", "mq02",
			"ottavio-trade", "production", "trade-api", "ORG-458017"),
		new Orgao("vertice", "Vértice Engenharia de Sistemas", "vertice-eng.example.com", "Vértice Observe",
			"5.3.1", "engenheiro de plataforma", "plataforma de telemetria", "db01", "cache03", "mq01",
			"vertice-observe", "staging", "observe-core", "ORG-469388"),
		new Orgao("lunar", "Lunaris Conteúdos Digitais", "lunaris-content.example.com", "Lunaris Studio",
			"3.2.7", "editor de conteúdo", "catálogo de mídia", "db03", "cache01", "mq03",
			"lunaris-studio", "production", "studio-web", "ORG-471204"),
		new Orgao("boreal", "Boreal Saúde Ocupacional", "boreal-saude.example.com", "Boreal Care",
			"6.0.4", "analista de conformidade", "registros ocupacionais", "db01", "cache02", "mq02",
			"boreal-care", "production", "care-records", "ORG-482955"),
		new Orgao("tessera", "Tessera Consultoria Fiscal", "tessera-fiscal.example.com", "Tessera Fiscal",
			"1.9.6", "consultor fiscal", "apuração e obrigações", "db02", "cache01", "mq01",
			"tessera-fiscal", "production", "fiscal-engine", "ORG-490671"),
		new Orgao("pampa", "Pampa Agroindústria", "pampa-agro.example.com", "Pampa Field",
			"4.1.3", "supervisor de campo", "rastreio de lotes", "db03", "cache03", "mq02",
			"pampa-field", "production", "field-sync", "ORG-503318"),
		new Orgao("cobalto", "Cobalto Seguros", "cobalto-seg.example.com", "Cobalto Policy",
			"7.4.0", "analista de sinistros", "esteira de sinistros", "db01", "cache01", "mq03",
			"cobalto-policy", "production", "policy-api", "ORG-515902"),
		new Orgao("atlas", "Atlas Educação Corporativa", "atlas-edu.example.com", "Atlas Learn",
			"2.6.8", "instrutor corporativo", "trilhas de capacitação", "db02", "cache02", "mq01",
			"atlas-learn", "staging", "learn-portal", "ORG-522744"),
		new Orgao("nimbus", "Nimbus Metrologia", "nimbus-metro.example.com", "Nimbus Measure",
			"3.0.2", "técnico de calibração", "ordens de calibração", "db03", "cache01", "mq02",
			"nimbus-measure", "production", "measure-core", "ORG-534198"));

	/** O instante fixo em que o mundo "nasceu" (metadados não acompanham o relógio). */
	static final Instant ORIGEM = Instant.parse("2025-03-24T15:00:00Z");

	private final ConcurrentHashMap<String, Instant> primeirasVistas = new ConcurrentHashMap<>();
	private final Instant relogio;

	DecoyWorld() {
		this(Instant.now());
	}

	DecoyWorld(Instant relogio) {
		this.relogio = relogio;
	}

	/** A organização da origem: estável para sempre (hash do endereço). */
	public Orgao orgao(String origem) {
		int indice = Math.floorMod(hash(origem == null ? "" : origem), ORGAOS.size());
		return ORGAOS.get(indice);
	}

	/** Ids estáveis para o mesmo (origem, caminho): o decoy de hoje é o de ontem. */
	public String id(String origem, String caminho) {
		return HexFormat.of().formatHex(
			sha256(("enois-decoy|" + (origem == null ? "" : origem) + "|" + caminho).getBytes(StandardCharsets.UTF_8)))
			.substring(0, 12);
	}

	/**
	 * A correlação de uma resposta: requisão nova a cada requisição (como um proxy real), instância e
	 * traço estáveis para a origem. O visitante reaproveita exatamente o que o decoy entregou.
	 */
	public Correlacao correlacao(String origem, String caminho) {
		String chave = (origem == null ? "" : origem) + "|" + caminho;
		String requisicao = "req-" + HexFormat.of().formatHex(
			sha256(("req|" + chave + "|" + System.nanoTime()).getBytes(StandardCharsets.UTF_8))).substring(0, 16);
		String instancia = "i-" + HexFormat.of().formatHex(
			sha256(("inst|" + origem).getBytes(StandardCharsets.UTF_8))).substring(0, 12);
		String traco = HexFormat.of().formatHex(
			sha256(("trace|" + chave).getBytes(StandardCharsets.UTF_8))).substring(0, 32);
		return new Correlacao(requisicao, instancia, traco);
	}

	/** Host de aplicação da organização: `<base>.<dominio fictício>`. */
	public String host(Orgao orgao, String base) {
		return base + "." + orgao.dominio();
	}

	/**
	 * Data "funcional" do mundo para a origem: o início do mundo até onde ele já andou, ancorado na
	 * primeira visita. Entre visitas seguidas o valor não muda; numa sessão longa ele avança com o
	 * relógio (limitado a agora), em vez de congelar num passado muito distante.
	 */
	public Instant momentoDaOrigem(String origem) {
		return primeirasVistas.computeIfAbsent(origem == null ? "" : origem, chave -> relogio);
	}

	/** Momento do mundo para a origem, limitado a agora. */
	private Instant momentoLimitado(String origem) {
		Instant momento = momentoDaOrigem(origem);
		return momento.isAfter(relogio) ? relogio : momento;
	}

	public String dataDoMundo(String origem) {
		return LocalDate.ofInstant(momentoDaOrigem(origem), ZoneOffset.UTC).toString();
	}

	public String dataHoraDoMundo(String origem) {
		Instant momento = momentoLimitado(origem);
		return momento.atZone(ZoneOffset.UTC).toOffsetDateTime().toLocalDateTime().toString() + "Z";
	}

	/** A origem do mundo "viu" os serviços subirem: é o instante em que o uptime começou a contar. */
	public long uptimeSegundos(String origem) {
		Duration desde = Duration.between(ORIGEM, momentoLimitado(origem));
		return Math.max(0, desde.toSeconds());
	}

	/** Uptime em texto no formato que o Apache e o Nginx usam ("41 days 6 hours 12 minutes"). */
	public String uptimeTexto(String origem) {
		long segundos = uptimeSegundos(origem);
		long dias = segundos / 86_400;
		long horas = (segundos % 86_400) / 3_600;
		long minutos = (segundos % 3_600) / 60;
		return dias + " days " + horas + " hours " + minutos + " minutes";
	}

	public Instant momentoAtual() {
		return relogio;
	}

	private static int hash(String texto) {
		return java.util.Arrays.hashCode(texto.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
	}

	static byte[] sha256(byte[] dados) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(dados);
		}
		catch (NoSuchAlgorithmException semSha) {
			throw new IllegalStateException("SHA-256 indisponível", semSha);
		}
	}
}
package com.socialcoisa.rede.shared.html;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.Attributes;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.jsoup.safety.Cleaner;
import org.jsoup.safety.Safelist;
import org.springframework.util.StringUtils;

import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Limpeza do HTML das "paginas" publicadas pelos usuarios.
 *
 * O render acontece num iframe com sandbox e sem scripts (nem o nosso front o executa), entao o
 * risco ja e baixo por construcao. Ainda assim o markup e limpo aqui, na entrada, por tres
 * motivos: o que fica guardado nao depende de quem renderiza depois (app, e-mail, crawler),
 * o conteudo cortado e o mesmo para todos os clientes, e um sanitizador conhecido e mais facil
 * de auditar do que confiar so no sandbox.
 *
 * Estrategia: allowlist de tags/atributos (jsoup Safelist, que tambem remove atributos de evento
 * e protocolos perigosos como javascript:) + limpeza de CSS (sem @import, expression(), url()
 * para fora de https:/data:), porque o style inline e o unico jeito do usuario dar aparencia a
 * pagina e sem ele o recurso perde sentido.
 */
public final class SafeHtml {

	/**
	 * Teto de HTML renderizado por pagina, em caracteres, para TODO MUNDO: nao ha excecao por
	 * reputacao, tipo de conta ou idade da conta, e o mesmo numero vale na publicacao e na edicao.
	 * O front usa o mesmo valor no campo de escrita (`PAGE_HTML_MAX_LENGTH`), para ninguem digitar
	 * algo que o servidor vai recusar depois. Pagina, card de projeto, blog e portfolio usam o mesmo
	 * teto (HTML colado); a bio fica em 20k porque aparece em muito mais telas.
	 */
	/**
	 * Teto do HTML de uma pagina. Subiu de 20k para 200k porque um SVG colado (ilustracao com
	 * gradientes e animacao) passa facil de 20 mil caracteres — o desenho era recusado antes mesmo
	 * de o sanitizador olhar as tags. A coluna e longtext; quem segura abuso e o rate limit.
	 */
	public static final int MAX_PAGE_HTML = 200_000;

	/**
	 * Teto do HTML da bio do perfil. E o mesmo para todo mundo, como o da pagina; e menor porque o
	 * perfil e aberto em muito mais telas (lista de conexoes, busca, sugestoes) do que um post.
	 * O front espelha esse numero em `PROFILE_HTML_MAX_LENGTH`.
	 */
	public static final int MAX_PROFILE_HTML = 20_000;

	/**
	 * Teto do HTML do card de projeto. Mesmo motivo do teto da pagina: um SVG colado passa de
	 * 20 mil caracteres e era recusado antes do sanitizador olhar as tags.
	 */
	public static final int MAX_PROJECT_HTML = 200_000;

	/**
	 * Teto do HTML de blog (tema do cantinho ou post em HTML). Era 20k enquanto o portfólio e o post
	 * de página já aceitavam 200k: o mesmo SVG que passava no portfólio era recusado no blog. Agora é
	 * o mesmo número do resto. A coluna é longtext.
	 */
	public static final int MAX_BLOG_HTML = 200_000;

	/**
	 * Teto do HTML do portfólio. É uma página inteira de apresentação, aberta em uma tela própria
	 * como o post de página, o card de projeto e o blog, então usa o mesmo número dos três.
	 */
	public static final int MAX_PORTFOLIO_HTML = 200_000;

	/**
	 * Corte do texto cru antes de parsear: evita gastar CPU com um paste gigante. Fica acima do
	 * teto porque a limpeza costuma encolher o markup (scripts fora, tags nao permitidas fora).
	 */
	private static final int MAX_RAW_INPUT = 400_000;

	/**
	 * Teto do CSS que passa pela limpeza, SOMADO entre o `<style>` e os `style=""` do documento. O
	 * teto do documento bruto e 400 KB, mas uma folha de estilo desse tamanho nao e conteudo real — e
	 * entrada escolhida para custar CPU. Acima disso a recusa e explicita, em vez de gastar o tempo de
	 * uma thread de requisicao.
	 *
	 * E publico porque os tetos de HTML acima nao o cobrem: um documento de 150 mil caracteres (abaixo
	 * do teto de pagina) pode passar de 64 mil de CSS. Quem escreve precisa ver o mesmo numero no
	 * campo de escrita, senao salva uma pagina que o servidor recusa — e o recusa so na publicacao.
	 *
	 * A conta e uma so: antes desta regra cada pedaco era medido sozinho, entao 60 mil no `<style>` e
	 * 10 mil em `style=""` passavam — e era justamente a pagina que custa CPU. Uma pagina assim e
	 * recusada agora; o limite do documento inteiro nao mudou.
	 */
	public static final int MAX_CSS_INPUT = 64_000;

	/**
	 * Teto de um {@code style=""} sozinho. O normal e que um atributo fique muito abaixo da folha
	 * inteira; o atributo grande e o que um editor repete por elemento. O teto alto paga a generosidade
	 * do recorte da soma (que conta um `style=` escrito em comentario): a soma recusa a pagina
	 * inteira; o hard limit so recusa o atributo que sozinho ja e folha de estilo.
	 */
	private static final int MAX_HARD_CSS = 4 * MAX_CSS_INPUT;

	private static final Pattern STYLE_IMPORT = Pattern.compile("(?is)@import\\b[^;]*;?");
	/**
	 * Token de CSS perigoso (a palavra, nao a declaracao inteira).
	 *
	 * Aqui NAO existe o prefixo ganancioso `[^;{}]*`: com ele o motor tentava cada inicio possivel do
	 * trecho e o custo crescia com o quadrado do tamanho da entrada. Quem apaga a declaracao inteira
	 * agora e {@link #stripDangerous}, em uma passada linear.
	 */
	// `behavior:` com lookbehind: sem ele, `scroll-behavior: smooth` (CSS legitimo e comum em
	// paginas animadas) casava no "behavior:" e a declaracao inteira era descartada.
	private static final Pattern CSS_DANGEROUS_TOKEN = Pattern.compile(
		"(?is)expression\\s*\\(|javascript\\s*:\\s*|vbscript\\s*:|-moz-binding\\s*:"
			+ "|(?<![a-zA-Z-])behavior\\s*:|image-set\\s*\\(");
	/** CSS escape: a backslash plus 1-6 hex digits (and one optional whitespace), or plus any other char. */
	private static final Pattern CSS_ESCAPE = Pattern.compile("\\\\(?:([0-9a-fA-F]{1,6})[ \\t\\r\\n\\f]?|([^0-9a-fA-F\\r\\n\\f]))");
	/**
	 * `url(...)`. As classes de caractere sao possessivas e excluem `(` e as aspas: o argumento de um
	 * `url()` nao pode conter nenhum deles, entao o casamento continua o mesmo — mas a varredura para
	 * no primeiro delimitador em vez de percorrer o resto da folha a cada candidato. Espaco continua
	 * valendo no argumento sem aspas, como no regex anterior: `url(foo bar)` e recusado por inteiro em
	 * vez de deixar o resto da declaracao na folha.
	 */
	private static final Pattern STYLE_URL = Pattern
		.compile("(?is)url\\s*\\(\\s*(?:\"([^\"]*+)\"|'([^']*+)'|([^'\"()]*+))\\s*\\)");
	private static final Pattern STYLE_ATTRIBUTE = Pattern.compile("(?is)\\sstyle\\s*=\\s*(\"([^\"]*)\"|'([^']*)')");

	/**
	 * Os tipos de controle que ficam: nenhum abre dialogo do sistema (`file`) e nenhum navega. O
	 * `email`/`url`/`tel` sao so dica de teclado (o quadro nao tem rede).
	 */
	private static final Set<String> TIPOS_DE_CONTROLE = Set.of(
		"button", "submit", "reset", "checkbox", "radio", "text", "number", "range", "color", "date",
		"time", "month", "week", "search", "email", "url", "tel", "password", "hidden");

	/** Tag de embed de terceiro (quadro/objeto) com o endereco numa das duas formas usadas. */
	private static final Pattern EMBED_TAG = Pattern
		.compile("(?is)<(?:iframe|embed|object)\\b[^>]*?(?:src|data)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')[^>]*>");

	/**
	 * Endereco de embed aceito: https, provedor conhecido, sem aspas/espacos/angulos. A checagem e
	 * por host inteiro (com `\.`) e o resto do caminho nao pode conter caractere que quebraria o
	 * atributo — assim o valor pode ser reescrito dentro do HTML sem risco de injecao.
	 */
	private static final Pattern PROVIDER_EMBED_URL = Pattern.compile(
		"(?i)^https://(?:www\\.)?(?:youtube\\.com|youtube-nocookie\\.com|youtu\\.be|player\\.vimeo\\.com|vimeo\\.com"
			+ "|dailymotion\\.com|dai\\.ly|player\\.twitch\\.tv|twitch\\.tv|open\\.spotify\\.com"
			+ "|w\\.soundcloud\\.com|soundcloud\\.com)/[^\\s\"'<>]*$");

	/**
	 * Sequencia com cara de entidade HTML (`&quot;`, `&#39;`, `&amp;`) no endereco. Endereco de
	 * embed de verdade nao carrega isso — quem carrega esta tentando fechar o atributo e escrever
	 * markup. Serve de segunda barreira, alem do escape.
	 */
	private static final Pattern ENTITY_LIKE = Pattern.compile("&(?:#[0-9]+|[a-zA-Z][a-zA-Z0-9]{1,30});");

	/** Quadro (para descartar o que nao for embed de provedor) e o `src` dentro dele. */
	private static final Pattern IFRAME_TAG = Pattern.compile("(?is)<iframe\\b[^>]*>");
	private static final Pattern IFRAME_SRC = Pattern.compile("(?is)\\ssrc\\s*=\\s*(\"([^\"]*)\"|'([^']*)')");
	private static final Pattern SVG_ANIMATION_TAG = Pattern.compile("(?is)<(?:animate|set)\\b[^>]*>");
	private static final Pattern SVG_ATTRIBUTE_NAME = Pattern
		.compile("(?is)\\s+attributename\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))");

	/** Tag de link aberta, para reescrever alvo e `rel`. */
	private static final Pattern LINK_TAG = Pattern.compile("(?is)<a\\b[^>]*>");

	/** Tags de SVG que REFERENCIAM outro documento (só o próprio, por fragmento, é aceito). */
	private static final Pattern SVG_REF_TAG = Pattern.compile("(?is)<(?:use|mpath)\\b[^>]*>");
	private static final Pattern HREF_ATTRIBUTE = Pattern
		.compile("(?is)\\s(?:xlink:)?href\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')");

	/** Atributo que marca "aqui vai um player"; o front casa esse marcador com o player do app. */
	private static final String EMBED_MARKER_ATTRIBUTE = "data-enois-embed";

	/**
	 * Script KofScript da pagina: tag `<script>` cujo atributo `type` e exatamente `text/kof`
	 * (com aspas, sem elas ou com espacos). O CONTEUDO e texto de programa — nao markup — entao
	 * ele sai da limpeza por marcador e volta VERBATIMO no fim, na mesma posicao (mesma linha).
	 */
	private static final Pattern KOF_SCRIPT_TAG = Pattern.compile(
		"(?is)<script\\b[^>]*\\btype\\s*=\\s*(?:\"\\s*text/kof\\s*\"|'\\s*text/kof\\s*'|text/kof(?=[\\s>]))[^>]*>(.*?)</script\\s*>");

	/** Teto de UM script KofScript (o quadro e o front usam o mesmo numero: `LIMITES_KOF.tamanhoScript`). */
	public static final int MAX_KOF_SCRIPT = 200_000;

	/** Fonte do sufixo aleatorio do marcador — ver {@link #marcadorKof}. */
	private static final SecureRandom ALEATORIO = new SecureRandom();

	private static final Safelist PAGE_ALLOWLIST = buildAllowlist();

	private SafeHtml() {
	}

	/**
	 * Sanitiza o HTML de uma pagina. Devolve {@code null} quando nao sobra nada util.
	 * O conteudo do {@code <style>} do documento colado e preservado e reanexado no inicio.
	 *
	 * Toda superficie HTML (pagina, bio, card de projeto, portfolio, blog, aviso) preserva os
	 * {@code <script type="text/kof">}: eles NAO rodam no documento servido — quem os executa e o
	 * quadro dedicado do KofScript do front (`KofHtmlFrame`, origem opaca, interpretador oficial).
	 * Qualquer outro {@code <script>} continua sem passar na allowlist, em toda superficie.
	 */
	public static String sanitizePageHtml(String raw) {
		return sanitize(raw, MAX_PAGE_HTML, "PAGE_HTML_TOO_LONG", "HTML da pagina", true);
	}

	/** HTML obrigatorio (posts do tipo PAGE): mesma limpeza, mas recusa quando nao sobra nada. */
	public static String requirePageHtml(String raw) {
		String sanitized = sanitizePageHtml(raw);
		if (sanitized == null) {
			throw new ApiException(400, "INVALID_PAGE_HTML", "Pagina precisa de HTML valido.");
		}
		return sanitized;
	}

	/**
	 * HTML da bio do perfil: mesma limpeza e mesma renderizacao isolada do post de pagina, com teto
	 * proprio. Devolve {@code null} quando nao sobra nada util (o perfil volta a mostrar a bio de
	 * texto, que continua existindo ao lado).
	 */
	public static String sanitizeProfileHtml(String raw) {
		return sanitize(raw, MAX_PROFILE_HTML, "PROFILE_HTML_TOO_LONG", "HTML do perfil", false);
	}

	/** HTML obrigatório do card de projeto: mesma limpeza da família, teto próprio. */
	public static String sanitizeProjectHtml(String raw) {
		return sanitize(raw, MAX_PROJECT_HTML, "PROJECT_HTML_TOO_LONG", "HTML do projeto", false);
	}

	/** HTML da página do portfólio: mesma limpeza da família, teto de página inteira. */
	public static String sanitizePortfolioHtml(String raw) {
		return sanitize(raw, MAX_PORTFOLIO_HTML, "PORTFOLIO_HTML_TOO_LONG", "HTML do portfólio", false);
	}

	public static String requireProfileHtml(String raw) {
		String sanitized = sanitizeProfileHtml(raw);
		if (sanitized == null) {
			throw new ApiException(400, "INVALID_PROFILE_HTML", "Bio em HTML precisa de conteudo valido.");
		}
		return sanitized;
	}

	/**
	 * HTML do blog: o tema do cantinho e o corpo de um post escrito em HTML. Mesma limpeza, mesmo
	 * teto e mesmos controles interativos da pagina do Kof (controles de formulario e `data-*` do
	 * autor) — um post de blog e uma pagina inteira do autor, exibida no mesmo quadro isolado. O que
	 * muda e so a mensagem de erro, que fala de blog em vez de pagina/perfil.
	 */
	public static String sanitizeBlogHtml(String raw) {
		return sanitize(raw, MAX_BLOG_HTML, "BLOG_HTML_TOO_LONG", "HTML do blog", true);
	}

	public static String requireBlogHtml(String raw) {
		String sanitized = sanitizeBlogHtml(raw);
		if (sanitized == null) {
			throw new ApiException(400, "INVALID_BLOG_HTML", "Post do blog precisa de HTML valido.");
		}
		return sanitized;
	}

	/**
	 * Limpeza em si, compartilhada entre pagina e bio: allowlist de tags/atributos, protocolos
	 * restritos, CSS sem import/expression/url remota, e teto aplicado sobre o RESULTADO (que e o
	 * valor guardado e renderizado).
	 *
	 * Limpeza em si, compartilhada entre pagina e bio: allowlist de tags/atributos, protocolos
	 * restritos, CSS sem import/expression/url remota, e teto aplicado sobre o RESULTADO (que e o
	 * valor guardado e renderizado). O script Kof e mantido em toda superficie HTML; os controles de
	 * formulario e os `data-*` do autor, so na pagina e no post de blog.
	 *
	 * @param controlesInterativos quando true (a pagina e o post de blog do Kof interativo), os
	 *        controles de formulario ficam, os `data-*` do autor voltam e o `type` dos controles e
	 *        filtrado.
	 */
	private static String sanitize(String raw, int maxLength, String tooLongCode, String label,
		boolean controlesInterativos) {
		final boolean keepKofScripts = true;
		if (!StringUtils.hasText(raw)) {
			return null;
		}
		if (raw.length() > MAX_RAW_INPUT) {
			throw new ApiException(400, tooLongCode, label + " e grande demais.");
		}

		// O marcador sai ANTES do splitStyles: texto de programa pode conter `<style>`, `</div>` ou
		// qualquer tag — nada disso pode ser interpretado como markup da pagina. O sufixo aleatorio
		// impede que um span escrito pelo autor se passe por marcador e puxe o script para outro
		// lugar (nem ele poderia adivinhar o marcador desta passada). O script sai antes tambem do
		// teto do documento (e da conta de CSS): o que ele ocupa e o que a recusa dele medem.
		List<String> kofScripts = new ArrayList<>();
		String sufixo = "";
		if (keepKofScripts) {
			sufixo = marcadorKof();
			raw = extrairScriptsKof(raw, kofScripts, sufixo);
		}
		// O teto vale sobre o documento colado inteiro, nao so sobre o que sobra depois da limpeza:
		// sem esta checagem, "a".repeat(teto) passava porque a limpeza transforma tudo em texto curto,
		// e cada superficie tinha um numero efetivo diferente do anunciado.
		if (raw.length() > maxLength) {
			throw new ApiException(400, tooLongCode,
				label + " deve ter no maximo " + maxLength + " caracteres.");
		}
		// O CSS tem teto proprio e ele nao e o do documento: a recusa fala de CSS — e do limite dele —
		// para quem escrever saber o que ajustar, em vez de "HTML e grande demais" apontando o campo
		// errado. A conta sai ANTES de parsear, pelo mesmo motivo do teto do documento.
		StyleDocument document = splitStyles(raw);
		// O hard limit do `sanitizeCss` mede a folha CRUA, com o `\n` que fecha cada bloco e os
		// espacos das pontas — e eles nao sao CSS. Com eles na conta, o teto exato (64000) era
		// recusado; sem eles, vale o que a soma mede.
		String styleBlocks = document.css().trim();
		if (styleLength(styleBlocks, document.markup()) > MAX_CSS_INPUT) {
			throw cssTooLong();
		}
		// A soma ja passou pelo teto e o `<style>` sozinho esta dentro dele por construcao.
		String css = sanitizeCss(styleBlocks);
		// O <style> sai do markup antes da limpeza e volta sanitizado, no formato que o front espera.
		String withoutStyles = document.markup();
		// Embed de provedor conhecido e PRESERVADO (com o endereco validado), porque a pagina e servida
		// na origem de conteudo: ali o quadro pode rodar o script do player sem que isso signifique
		// acesso ao app. Host desconhecido sai fora.
		String withMarkers = EMBED_TAG.matcher(withoutStyles)
			.replaceAll(match -> keepProviderEmbed(match.group(1) != null ? match.group(1) : match.group(2)));
		CleanerPages cleanerPages = new CleanerPages(controlesInterativos);
		Document clean = cleanerPages.clean(Jsoup.parse(withMarkers));
		clean.outputSettings().prettyPrint(false);
		normalizeAutoplay(clean);
		if (controlesInterativos) {
			filtrarTiposDeControle(clean);
		}

		String markup = hardenSvgReferences(
			hardenLinks(dropUnknownIframes(clean.body().html().trim())));
		String result = (css.isEmpty() ? "" : "<style>" + css + "</style>") + sanitizeStyleAttributes(markup);
		// Os scripts Kof voltam DEPOIS de tudo, verbatim, no lugar dos marcadores — o texto do
		// programa nao e markup e nenhuma passagem acima podia tocá-lo.
		if (keepKofScripts) {
			result = reinjetarScriptsKof(result, kofScripts, sufixo);
		}
		if (result.length() > maxLength) {
			throw new ApiException(400, tooLongCode,
				label + " deve ter no maximo " + maxLength + " caracteres.");
		}
		return result.isEmpty() ? null : result;
	}

	/**
	 * Mantem o embed de provedor conhecido, com o endereco validado; host desconhecido sai fora.
	 *
	 * Player de terceiros exige script, e a pagina NAO roda script proprio (`script-src 'none'` na
	 * politica servida) — o script do player roda no documento dele, dentro do quadro do provedor.
	 * Como a pagina e servida numa origem separada da do app, ter script aqui dentro nao da acesso a
	 * sessao de ninguem. O endereco e restrito a host de provedor conhecido, em https, sem aspas ou
	 * entidade HTML no meio (o valor e reserializado pelo jsoup depois disso).
	 */
	private static String keepProviderEmbed(String url) {
		if (url == null || !PROVIDER_EMBED_URL.matcher(url).matches() || ENTITY_LIKE.matcher(url).find()) {
			return "";
		}
		// `allow` delega ao player do provedor o autoplay que o autor pediu na URL (ex.: o
		// autoplay=1 do YouTube) e a tela cheia; o navegador decide se honra (com som, so toca
		// depois de um gesto do usuario na pagina).
		return "<iframe src=\"" + escapeAttribute(url) + "\" allow=\"autoplay; fullscreen; encrypted-media\" "
			+ "allowfullscreen loading=\"lazy\" referrerpolicy=\"no-referrer\"></iframe>";
	}

	/**
	 * Sufixo do marcador: 6 hex aleatorios por passada. O marcador precisa sobreviver ao jsoup
	 * (span com class esta na allowlist) e ser inadivinhavel — senao um span falso no HTML do autor
	 * roubaria o lugar de reinjeçao de um script verdadeiro.
	 */
	private static String marcadorKof() {
		byte[] bytes = new byte[3];
		ALEATORIO.nextBytes(bytes);
		StringBuilder hex = new StringBuilder(6);
		for (byte b : bytes) {
			hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
		}
		return hex.toString();
	}

	/** Troca cada script Kof pelo marcador `span` (sem nova linha, para nao mexer nas linhas). */
	private static String extrairScriptsKof(String raw, List<String> scripts, String sufixo) {
		Matcher matcher = KOF_SCRIPT_TAG.matcher(raw);
		StringBuilder semKof = new StringBuilder(raw.length());
		while (matcher.find()) {
			String codigo = matcher.group(1);
			if (codigo.length() > MAX_KOF_SCRIPT) {
				throw new ApiException(400, "KOF_SCRIPT_TOO_LONG",
					"Cada script KofScript deve ter no maximo " + MAX_KOF_SCRIPT + " caracteres.");
			}
			scripts.add(codigo);
			matcher.appendReplacement(semKof,
				Matcher.quoteReplacement("<span class=\"enois-kof-" + sufixo + "-"
					+ (scripts.size() - 1) + "\"></span>"));
		}
		matcher.appendTail(semKof);
		return semKof.toString();
	}

	/**
	 * Devolve cada script no lugar do seu marcador, reescrito como tag limpa (so o `type` — atributo
	 * de evento que o autor tinha posto no `<script>` morre junto com a tag original). Marcador que
	 * nao sobreviveu (o container do script caiu na limpeza) leva o script junto: ele era conteudo
	 * de uma tag que nao e permitida.
	 */
	private static String reinjetarScriptsKof(String markup, List<String> scripts, String sufixo) {
		StringBuilder saida = new StringBuilder(markup);
		for (int i = 0; i < scripts.size(); i++) {
			String marcador = "<span class=\"enois-kof-" + sufixo + "-" + i + "\"></span>";
			int pos = saida.indexOf(marcador);
			if (pos < 0) {
				continue;
			}
			saida.replace(pos, pos + marcador.length(),
				"<script type=\"text/kof\">" + scripts.get(i) + "</script>");
		}
		return saida.toString();
	}

	/** Escape minimo de valor de atributo: `&` primeiro, senao os outros escapes sao re-escapes. */
	private static String escapeAttribute(String value) {
		return value.replace("&", "&amp;")
			.replace("\"", "&quot;")
			.replace("'", "&#39;")
			.replace("<", "&lt;")
			.replace(">", "&gt;");
	}

	/**
	 * Quadro que nao seja embed de provedor conhecido sai fora.
	 *
	 * A allowlist permite `iframe` porque o embed de provedor fica (o player roda dentro da pagina),
	 * mas quem garante isso e esta passagem: sobrou `<iframe>` sem `src` de provedor — inclusive o
	 * caso de `srcdoc`, cujo atributo cai na limpeza — e o quadro inteiro e descartado.
	 */
	private static String dropUnknownIframes(String markup) {
		return IFRAME_TAG.matcher(markup).replaceAll(match -> {
			Matcher src = IFRAME_SRC.matcher(match.group(0));
			if (!src.find()) {
				return "";
			}
			String url = src.group(2) != null ? src.group(2) : src.group(3);
			return url != null && PROVIDER_EMBED_URL.matcher(url).matches() && !ENTITY_LIKE.matcher(url).find()
				? match.group(0)
				: "";
		});
	}

	/**
	 * Filtra o `type` dos controles na arvore JA limpa. `input[type=file]` abre o seletor de arquivos
	 * do sistema e o quadro nao tem como enviar nada; o tipo que nao for um controle conhecido sai e
	 * o controle fica com o tipo padrao (o mesmo que o navegador faria com um `type` invalido). E na
	 * arvore, e nao no texto: o jsoup reescreve o HTML (quebras de linha, aspas), e um filtro por
	 * regex sobre o texto cortava atributos `type` legitimos junto com `>` vizinhos.
	 */
	private static void filtrarTiposDeControle(Document clean) {
		for (Element controle : clean.select("input[type], button[type]")) {
			String tipo = controle.attr("type").trim();
			controle.removeAttr("type");
			if (TIPOS_DE_CONTROLE.contains(tipo.toLowerCase(Locale.ROOT))) {
				controle.attr("type", tipo.toLowerCase(Locale.ROOT));
			}
		}
	}

	/**
	 * Autoplay pedido pelo autor precisa de ajuda para acontecer de verdade: com som, os navegadores
	 * bloqueiam (so tocam depois de um gesto do usuario), entao video com `autoplay` e sem `muted`
	 * nunca tocaria — recebe `muted` + `playsinline`, o padrao de "tocar sozinho", que vale ate
	 * dentro do quadro sandboxed. Audio silenciado nao faz sentido (muted e nao tocar); se o
	 * navegador recusar o autoplay, `controls` garante que o som nao fique preso atras de um player
	 * invisivel. Quem ja escreveu o par completo nao e reescrito.
	 */
	private static void normalizeAutoplay(Document clean) {
		for (Element video : clean.select("video[autoplay]")) {
			if (!video.hasAttr("muted")) {
				video.attr("muted", "muted");
			}
			if (!video.hasAttr("playsinline")) {
				video.attr("playsinline", "playsinline");
			}
		}
		for (Element audio : clean.select("audio[autoplay]")) {
			if (!audio.hasAttr("controls")) {
				audio.attr("controls", "controls");
			}
		}
	}

	/**
	 * Links da pagina: alvo e `rel` sao definidos por NOS, nao pelo autor.
	 *
	 * Sem isso, o autor escolhe `target` — e `_top` existe. O sandbox ja bloqueia navegacao da aba
	 * de cima, mas nao depender de uma unica barreira e o ponto: aqui o valor nem chega a existir.
	 * `noopener`/`noreferrer` tambem cortam a aba aberta de mexer na origem de quem clicou.
	 */
	private static String hardenLinks(String markup) {
		return LINK_TAG.matcher(markup).replaceAll(match -> {
			String tag = match.group(0).replaceAll("(?i)\\s(?:target|rel)\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s>]+)", "");
			return tag.replaceFirst("(?i)<a\\b", "<a target=\"_blank\" rel=\"noopener noreferrer\"");
		});
	}

	/**
	 * Referências de SVG ({@code <use>}/{@code <mpath>}) só valem para o PRÓPRIO documento
	 * ({@code href="#id"}). Um endereço externo faria o navegador de quem lê buscar outro arquivo —
	 * requisição que o leitor não vê e que denuncia para o dono do endereço que a página foi aberta.
	 * `<image>` continua com https/data (é mídia visível, como o `<img>`), pelo protocolo da lista.
	 */
	private static String hardenSvgReferences(String markup) {
		String staticCleaned = SVG_REF_TAG.matcher(markup).replaceAll(tag -> HREF_ATTRIBUTE.matcher(tag.group(0))
			.replaceAll(href -> {
				String url = href.group(1) != null ? href.group(1) : href.group(2);
				return url != null && url.trim().startsWith("#") ? href.group(0) : "";
			}));
		return SVG_ANIMATION_TAG.matcher(staticCleaned).replaceAll(tag -> SVG_ATTRIBUTE_NAME.matcher(tag.group(0))
			.replaceAll(attr -> {
				String name = attr.group(1) != null ? attr.group(1)
					: attr.group(2) != null ? attr.group(2) : attr.group(3);
				String normalized = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
				return ("href".equals(normalized) || normalized.endsWith(":href")) ? "" : attr.group(0);
			}));
	}

	/**
	 * Separa o documento colado em markup (sem os blocos {@code <style>}) e a folha de estilo junta.
	 *
	 * A varredura anterior era um regex com `(.*?)</style>`: sem o fechamento, cada abertura relia o
	 * resto da entrada — quadratico. Aqui os indices so caminham para frente, e a ausencia de um
	 * fechamento encerra a busca de uma vez.
	 */
	private static StyleDocument splitStyles(String raw) {
		String lower = raw.toLowerCase(Locale.ROOT);
		StringBuilder markup = new StringBuilder(raw.length());
		StringBuilder css = new StringBuilder();
		int cursor = 0;
		int search = 0;
		while (true) {
			int open = lower.indexOf("<style", search);
			if (open < 0) {
				break;
			}
			if (!isStyleOpen(lower, open)) {
				search = open + "<style".length();
				continue;
			}
			int openEnd = lower.indexOf('>', open);
			if (openEnd < 0) {
				break;
			}
			int close = lower.indexOf("</style", openEnd);
			if (close < 0) {
				break;
			}
			int closeEnd = lower.indexOf('>', close);
			if (closeEnd < 0) {
				break;
			}
			markup.append(raw, cursor, open);
			css.append(raw, openEnd + 1, close).append('\n');
			cursor = closeEnd + 1;
			search = cursor;
		}
		markup.append(raw, cursor, raw.length());
		return new StyleDocument(markup.toString(), css.toString());
	}

	/** {@code <style>} e nao {@code <styleX>}: o nome da tag acaba no `>` ou num espaco. */
	private static boolean isStyleOpen(String lower, int open) {
		int after = open + "<style".length();
		if (after >= lower.length()) {
			return true;
		}
		char next = lower.charAt(after);
		return next == '>' || next == '/' || Character.isWhitespace(next);
	}

	private record StyleDocument(String markup, String css) {
	}

	/** Remove do CSS o que pode sair da caixa: importacao remota, expressao e url() nao-https. */
	private static String sanitizeCss(String css) {
		return sanitizeCss(css, MAX_CSS_INPUT);
	}

	/** Mesma limpeza, com teto proprio: um `style=""` sozinho nao precisa caber na folha toda. */
	private static String sanitizeCss(String css, int maxLength) {
		if (!StringUtils.hasText(css)) {
			return "";
		}
		if (css.length() > maxLength) {
			throw cssTooLong();
		}
		String out = stripComments(css);
		out = decodeIdentifierEscapes(out).replace("<", "");
		out = STYLE_IMPORT.matcher(out).replaceAll("");
		out = stripDangerous(out);
		out = STYLE_URL.matcher(out).replaceAll(match -> {
			String target = firstNonNull(match.group(1), match.group(2), match.group(3)).trim().toLowerCase(Locale.ROOT);
			// CSS so carrega `data:`: um `url(https://...)` e requisicao invisivel — o leitor nao ve
			// nada na tela e o dono do endereco descobre que a pagina foi aberta (e de onde). Imagem
			// remota continua permitida por `<img>`, que aparece no markup e pode ser inspecionada.
			// O custo e nao dar para usar imagem remota de fundo por CSS.
			return target.startsWith("data:") ? match.group(0) : "";
		});
		return out.trim();
	}

	private static ApiException cssTooLong() {
		return new ApiException(400, "CSS_TOO_LONG",
			"O CSS do HTML (as folhas <style> e os style=\"\" juntos) deve ter no maximo "
				+ MAX_CSS_INPUT + " caracteres.");
	}

	/**
	 * Quanto do documento e CSS: o texto dos blocos {@code <style>} (sem o `\n` que fecha cada bloco
	 * nem os espacos das pontas, que nao sao CSS) mais o valor dos {@code style=""}, somados. E a
	 * unica conta de CSS acima do que ja vai ser guardado: o teto que ela aplica e o que o `sanitizeCss`
	 * aplicaria se cada pedaco fosse medido sozinho — so que no documento inteiro.
	 *
	 * O recorte dos atributos e generoso de proposito: o regex roda no markup cru, entao conta tambem
	 * um `style=` escrito dentro de um comentario, de um `srcdoc` ou de texto — o que so pode fazer a
	 * recusa acontecer um pouco antes do ponto em que o CSS de verdade chega no teto, nunca depois.
	 * No limite, errar para o lado de recusar e o lado seguro.
	 */
	private static int styleLength(String styleBlocks, String markup) {
		int total = styleBlocks.length();
		Matcher attributes = STYLE_ATTRIBUTE.matcher(markup);
		while (attributes.find()) {
			String value = attributes.group(2) != null ? attributes.group(2) : attributes.group(3);
			total += value.length();
		}
		return total;
	}

	private static String firstNonNull(String... values) {
		for (String value : values) {
			if (value != null) {
				return value;
			}
		}
		return "";
	}

	/**
	 * Tira os comentarios `/* ... *&#47;` em uma passada. O regex anterior (`.*?` com alternativa `$`)
	 * relia o resto da folha a cada abertura quando nao havia fechamento.
	 */
	private static String stripComments(String css) {
		int open = css.indexOf("/*");
		if (open < 0) {
			return css;
		}
		StringBuilder out = new StringBuilder(css.length());
		int from = 0;
		while (open >= 0) {
			out.append(css, from, open);
			int close = css.indexOf("*/", open + 2);
			if (close < 0) {
				return out.toString();
			}
			from = close + 2;
			open = css.indexOf("/*", from);
		}
		out.append(css, from, css.length());
		return out.toString();
	}

	/**
	 * Apaga a declaracao inteira que contem um token perigoso.
	 *
	 * O {@link #CSS_DANGEROUS_TOKEN} marca a palavra; o trecho apagado vai do ultimo `;`/`{`/`}` antes
	 * dela ate o proximo `;`/`{`/`}`, incluindo o `;` — o mesmo recorte do regex antigo, agora em O(N)
	 * em vez de quadratico. A varredura para tras nunca passa do ponto ja copiado, entao cada
	 * caractere da entrada e lido um numero constante de vezes.
	 */
	private static String stripDangerous(String css) {
		Matcher matcher = CSS_DANGEROUS_TOKEN.matcher(css);
		StringBuilder out = null;
		int copied = 0;
		while (matcher.find()) {
			// Token que caiu dentro do trecho ja apagado: `declarationEnd` varreria o resto da folha
			// de novo so para o recorte ser descartado logo abaixo. Com tokens colados (sem
			// `;`/`{`/`}` entre eles) era uma varredura do resto da folha por token.
			if (matcher.start() < copied) {
				continue;
			}
			int start = Math.max(copied, declarationStart(css, matcher.start(), copied));
			int end = declarationEnd(css, matcher.end());
			if (end <= start) {
				continue;
			}
			if (out == null) {
				out = new StringBuilder(css.length());
			}
			out.append(css, copied, start);
			copied = end;
		}
		if (out == null) {
			return css;
		}
		out.append(css, copied, css.length());
		return out.toString();
	}

	private static int declarationStart(String css, int index, int floor) {
		int start = index;
		while (start > floor && !isDeclarationBoundary(css.charAt(start - 1))) {
			start--;
		}
		return start;
	}

	private static int declarationEnd(String css, int from) {
		int end = from;
		while (end < css.length() && !isDeclarationBoundary(css.charAt(end))) {
			end++;
		}
		if (end < css.length() && css.charAt(end) == ';') {
			end++;
		}
		return end;
	}

	private static boolean isDeclarationBoundary(char c) {
		return c == ';' || c == '{' || c == '}';
	}

	/**
	 * Escapes and comments let a name be spelled so the filters above do not see it (a backslash-escaped
	 * `url(`, a comment inside `expression(`) while the browser still reads it. Escapes that stand for a name character
	 * are decoded, so every check runs on what the browser sees; other escapes (quotes, newlines,
	 * non-ASCII in `content`) are kept as written, since decoding them could change the meaning.
	 */
	private static String decodeIdentifierEscapes(String css) {
		return CSS_ESCAPE.matcher(css).replaceAll(match -> {
			int codePoint = match.group(1) != null ? Integer.parseInt(match.group(1), 16) : match.group(2).codePointAt(0);
			boolean nameChar = codePoint < 128 && (Character.isLetterOrDigit(codePoint) || codePoint == '-' || codePoint == '_');
			return Matcher.quoteReplacement(nameChar ? Character.toString(codePoint) : match.group(0));
		});
	}

	private static String sanitizeStyleAttributes(String markup) {
		return STYLE_ATTRIBUTE.matcher(markup).replaceAll(match -> {
			String value = match.group(2) != null ? match.group(2) : match.group(3);
			String cleaned = sanitizeCss(value, MAX_HARD_CSS).replace("\"", "'").replace("&quot;", "'");
			return cleaned.isEmpty() ? "" : " style=\"" + cleaned + "\"";
		});
	}

	/**
	 * Allowlist de markup. {@code addProtocols} e protegido no jsoup, entao a lista e montada numa
	 * subclasse — e ela nao e opcional: sem regra de protocolo para {@code a[href]}/{@code img[src]},
	 * o jsoup aceita qualquer esquema, inclusive {@code javascript:}.
	 */
	private static final class PageSafelist extends Safelist {

		PageSafelist() {
			// `video`, `audio` e `picture` entram porque sao a forma de midia que roda no navegador
			// SEM script: o player e o proprio navegador (controles nativos), entao a promessa de
			// "nenhum script executa" continua valendo com midia embutida.
			addTags("a", "abbr", "article", "aside", "audio", "b", "blockquote", "br", "button", "caption", "cite",
				"code",
				"col", "colgroup", "dd", "del", "details", "dfn", "div", "dl", "dt", "em", "figcaption", "figure",
				"footer", "h1", "h2", "h3", "h4", "h5", "h6", "header", "hr", "i", "iframe", "img", "ins", "kbd",
				"li",
				"main", "mark", "ol", "p", "picture", "pre", "q", "s", "samp", "section", "small", "source",
				"span", "strong", "sub", "summary", "sup", "table", "tbody", "td", "tfoot", "th", "thead", "time",
				"tr", "track", "u", "ul", "video", "wbr");
			// Os controles de formulario entram por causa do KofScript INTERATIVO: o `ui` liga ouvintes
			// em elementos com `data-kof-id` (a pagina e o post de blog do autor), e sem `button`/`form`/`input`/
			// `select`/`textarea`/`label` o quadro nao tinha o que clicar nem o que digitar. Nada disso
			// executa script; o envio do formulario navega, mas a CSP do quadro o barra (`form-action
			// 'none'`), e o `action`/`method`/`enctype`/`target`/`formaction`/`form` NAO estao na
			// lista de atributos — um formulario do autor nunca aponta para fora.
			addTags("button", "datalist", "fieldset", "form", "input", "label", "legend", "meter", "optgroup",
				"option", "output", "progress", "select", "textarea");
			// `id` entra porque e ALVO de estilizacao: `#hero{...}` no <style>, `url(#grad)` no SVG e
			// `href="#secao"` nos links. Sem ele o CSS e as referencias sobreviviam apontando para um
			// elemento que nao existia mais — a bio saia sem o estilo que a pessoa escreveu, e o
			// gradiente do SVG perdia o preenchimento. O jsoup reserializa o valor como atributo entre
			// aspas, entao ele nao escapa do atributo.
			// `data-*` entra pela passada da limpeza (CleanerPages): e o canal do KofScript interativo
			// (`data-kof-id` no elemento que o script altera, `data-kof-grupo` nos grupos de abas e
			// acordeao). Um `data-*` e so atributo de texto: nada nele executa, carrega ou navega.
			addAttributes(":all", "class", "id", "style", "title", "dir", "lang", "align", "width", "height",
				EMBED_MARKER_ATTRIBUTE);
			addAttributes("a", "href");
			addAttributes("img", "src", "alt", "loading");
			addAttributes("iframe", "src", "allow", "allowfullscreen", "loading", "referrerpolicy");
			// Estado de controle, ARIA e texto dos campos: o que o `ui` le, escreve e anuncia. Nada de
			// `action`/`method`/`enctype`/`target`/`formaction`/`form` (o formulario nao aponta para fora,
			// e nao escapa do proprio), nada de `on*` e nada de `srcdoc`.
			addAttributes(":all", "aria-label", "aria-hidden", "aria-pressed", "aria-expanded", "aria-checked",
				"aria-disabled", "aria-selected", "aria-current", "aria-live", "aria-valuenow", "aria-valuemin",
				"aria-valuemax", "aria-busy", "role", "name", "disabled", "checked", "selected", "hidden", "open",
				"readonly", "required", "multiple", "placeholder", "min", "max", "step", "maxlength", "minlength",
				"tabindex", "for", "cols", "rows", "autocomplete", "inputmode", "pattern", "accept");
			addAttributes("form", "novalidate");
			addAttributes("button", "type", "value");
			addAttributes("input", "type", "value", "src", "alt", "list");
			addAttributes("select", "size");
			addAttributes("option", "value");
			addAttributes("textarea", "wrap");
			addAttributes("label", "for");
			addAttributes("output", "for");
			addAttributes("meter", "value", "min", "max", "low", "high", "optimum");
			addAttributes("progress", "value", "max");
			addAttributes("fieldset", "disabled");
			// `input[type=file]` abre o seletor de arquivos do sistema, e o quadro nao tem como enviar
			// nada: o tipo `file` e o unico recusado por um corte no entregar (o jsoup nao sabe validar
			// VALOR de atributo na allowlist).
			addTags("button", "input", "select", "textarea", "option", "label", "form", "fieldset", "legend",
				"datalist", "optgroup", "output", "meter", "progress");
			addAttributes("video", "src", "poster", "controls", "autoplay", "preload", "loop", "muted",
				"playsinline");
			addAttributes("audio", "src", "controls", "autoplay", "preload", "loop", "muted");
			addAttributes("source", "src", "type", "media");
			addAttributes("track", "src", "kind", "srclang", "label", "default");
			addAttributes("ol", "start", "type", "reversed");
			addAttributes("li", "value");
			addAttributes("table", "border", "cellpadding", "cellspacing");
			addAttributes("td", "colspan", "rowspan", "headers");
			addAttributes("th", "colspan", "rowspan", "scope", "headers");
			addProtocols("a", "href", "http", "https", "mailto");
			// Midia e documento so por https (ou embutido em data:). Endereco http nao carregaria de
			// qualquer forma numa pagina https — o navegador bloqueia como conteudo misto — e deixar o
			// atributo passar so esconderia o problema. `<iframe>`/`<embed>`/`<object>` ficam de fora:
			// o visualizador de PDF do Chrome nao roda dentro do sandbox (conferido no navegador), e
			// entao documento fica como link, que abre no visualizador nativo em outra aba.
			addProtocols("img", "src", "https", "data");
			addProtocols("video", "src", "https", "data");
			addProtocols("video", "poster", "https", "data");
			addProtocols("audio", "src", "https", "data");
			addProtocols("source", "src", "https", "data");
			addProtocols("track", "src", "https");
			// O src do iframe so passa em https, e a checagem de host acontece antes (keepProviderEmbed).
			addProtocols("iframe", "src", "https");

			// ===== SVG INLINE =====
			// Desenho animado colado costuma ser SVG (com CSS e animação SMIL). Sem estas tags o
			// sanitizador apagava o desenho INTEIRO: a prévia (HTML cru, no editor) mostrava tudo e
			// o perfil aparecia sem o SVG e sem as animações. SVG é markup inerte — quem executa
			// script seria `<script>`, que continua fora da lista (o jsoup preserva a caixa dos
			// nomes: `viewBox`, `linearGradient`, `attributeName` seguem como o navegador espera).
			addTags("svg", "g", "defs", "symbol", "use", "mpath", "marker", "pattern", "mask", "clippath", "view",
				"path", "rect", "circle", "ellipse", "line", "polyline", "polygon",
				"text", "tspan", "textpath", "desc",
				"lineargradient", "radialgradient", "stop",
				"filter", "fegaussianblur", "feoffset", "feblend", "fecolormatrix", "fecomposite", "femerge",
				"femergenode", "feflood", "fedropshadow", "feturbulence", "fedisplacementmap",
				// Animação declarativa (SMIL): roda sem script, é o que faz o desenho se mexer.
				"animate", "animatetransform", "animatemotion", "set",
				// `image` dentro de SVG carrega https/data (mesma regra do <img>), declarada abaixo.
				// Fora de propósito: `foreignObject` (embute HTML de novo, com as regras do HTML),
				// `script` e qualquer atributo de evento — os testes cobrem o descarte dos três.
				"image");
			addAttributes(":all",
				// Forma, cor e traço.
				"fill", "fill-opacity", "fill-rule", "stroke", "stroke-width", "stroke-linecap", "stroke-linejoin",
				"stroke-dasharray", "stroke-dashoffset", "stroke-opacity", "opacity", "color", "display",
				"visibility", "transform", "transform-origin", "transform-box", "clip-path", "clip-rule", "mask",
				"filter", "vector-effect", "paint-order", "mix-blend-mode", "isolation",
				// Geometria.
				"d", "x", "y", "x1", "y1", "x2", "y2", "cx", "cy", "r", "rx", "ry", "points", "viewbox",
				"preserveaspectratio", "pathlength",
				// Texto.
				"font-family", "font-size", "font-weight", "font-style", "text-anchor", "dominant-baseline",
				"dx", "dy", "rotate", "letter-spacing", "text-decoration", "startoffset", "textlength",
				"lengthadjust",
				// Gradientes, padrões e filtros.
				"offset", "stop-color", "stop-opacity", "gradientunits", "gradienttransform", "spreadmethod",
				"patternunits", "patterncontentunits", "patterntransform",
				"in", "in2", "result", "stddeviation", "mode", "values", "flood-color", "flood-opacity",
				"preservealpha", "kernelmatrix", "order", "radius", "scale", "basefrequency", "numoctaves", "seed",
				"operator", "k1", "k2", "k3", "k4",
				// Marcadores, máscaras e recortes.
				"markerwidth", "markerheight", "refx", "refy", "orient", "markerunits", "clip-pathunits",
				"maskunits", "maskcontentunits",
				// SMIL.
				"attributename", "attributetype", "from", "to", "by", "begin", "dur", "end", "repeatcount",
				"repeatdur", "keytimes", "keysplines", "calcmode", "additive", "accumulate", "restart");
			// Referências: `image`/`use` seguem a mesma régua do <img> (https ou data:), e o `use`
			// ainda passa por um corte depois (só fragmento do próprio documento — ver
			// hardenSvgReferences).
			addAttributes("image", "href", "xlink:href");
			addAttributes("use", "href", "xlink:href");
			addAttributes("mpath", "href", "xlink:href");
			addProtocols("image", "href", "https", "data");
			addProtocols("image", "xlink:href", "https", "data");
		}
	}

	/**
	 * A limpeza da pagina e do post de blog do Kof. Depois do corte padrao, os `data-*` do autor voltam na mesma
	 * posicao: eles sao o canal do quadro interativo (`data-kof-id` no elemento que o script altera,
	 * `data-kof-grupo` nos grupos de abas/acordeao), e o `Cleaner` do jsoup nao tem curinga para
	 * atributo. O corte e o mesmo dele — o valor entra so como VALOR DE ATRIBUTO, a arvore nao e
	 * reparsada nem reescrita —, por isso atributos de evento (`data-onclick`) e `data:` continuam
	 * saindo. O nome com ponto garante que o `data-*` literal do saflist nao confunda esta passada.
	 */
	private static final class CleanerPages extends Cleaner {

		private static final Pattern ATRIBUTO_DATA = Pattern.compile("(?i)data-[a-z0-9_.:-]+");

		private final boolean controlesInterativos;

		CleanerPages(boolean controlesInterativos) {
			super(PAGE_ALLOWLIST);
			this.controlesInterativos = controlesInterativos;
		}

		@Override
		public Document clean(Document dirtyDocument) {
			Document clean = super.clean(dirtyDocument);
			if (!controlesInterativos) {
				clean.select("form, input, button, select, textarea, option, optgroup, label, fieldset, legend, "
					+ "datalist, output, meter, progress").remove();
			}
			if (controlesInterativos) {
				restaurarData(dirtyDocument.body(), clean.body());
			}
			return clean;
		}

		/**
		 * Cada `data-*` volta pelo endereco do PAI: o elemento limpo com o mesmo caminho de indices
		 * entre irmaos do original (quinta `<div>` continua quinta `<div>`). Uma caminhada lado a lado
		 * nao serve — a limpeza troca tag por texto (`<meta>` vira vazio, `</p>` desbalanceado
		 * some) e a lista desalinha, despejando os `data-*` no elemento errado. Quando um caminho nao
		 * existe do outro lado, nada e restaurado ali: no pior caso volta MENOS `data-*`, nunca um
		 * valor no elemento errado.
		 */
		private static void restaurarData(Element de, Element para) {
			for (Attribute atributo : de.attributes()) {
				String nome = atributo.getKey();
				if (ATRIBUTO_DATA.matcher(nome).matches() && !para.hasAttr(nome)) {
					para.attributes().put(atributo);
				}
			}
			for (int i = 0; i < de.childrenSize(); i++) {
				if (i < para.childrenSize()) {
					restaurarData(de.child(i), para.child(i));
				}
			}
		}
	}

	private static Safelist buildAllowlist() {
		return new PageSafelist();
	}

	/**
	 * Sanitiza um arquivo SVG enviado como mídia: remove scripts, eventos, foreignObject e
	 * referências externas perigosas reutilizando a mesma allowlist das páginas HTML.
	 */
	public static byte[] sanitizeSvg(byte[] data) {
		if (data == null || data.length == 0) {
			throw new IllegalArgumentException("SVG vazio");
		}
		String raw = new String(data, StandardCharsets.UTF_8);
		Document parsed = Jsoup.parseBodyFragment(raw);
		Document cleaned = new Cleaner(PAGE_ALLOWLIST).clean(parsed);
		cleaned.outputSettings().syntax(Document.OutputSettings.Syntax.xml);
		Element svg = cleaned.selectFirst("svg");
		if (svg == null) {
			throw new IllegalArgumentException("Arquivo não contém elemento SVG válido");
		}
		// Standalone SVG served as image/svg+xml is parsed as XML and requires the SVG namespace
		// (removed by the HTML allowlist cleaner) to render inside <img>.
		svg.attr("xmlns", "http://www.w3.org/2000/svg");
		if (svg.getAllElements().stream().anyMatch(el -> el.hasAttr("xlink:href"))) {
			svg.attr("xmlns:xlink", "http://www.w3.org/1999/xlink");
		}
		return hardenSvgReferences(svg.outerHtml()).getBytes(StandardCharsets.UTF_8);
	}
}

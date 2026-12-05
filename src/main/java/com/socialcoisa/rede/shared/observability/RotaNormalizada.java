package com.socialcoisa.rede.shared.observability;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Nome de rota para as métricas HTTP: estável, sem id, sem dado de pessoa.
 *
 * <p>O Micrometer usa o template do handler (`/feed/posts/{postId}`) quando o MVC resolveu o
 * handler. Isso não basta em dois casos: requisição recusada antes do MVC (limite, origem, sessão)
 * chega sem template e o padrão cai no caminho cru — `/feed/posts/<uuid>` vira uma série nova por
 * post; e o nome do perfil no caminho (`/@ana`) é dado de pessoa, que não pode virar rótulo de
 * série no Prometheus. Com milhares de posts e perfis o `uri` explode em cardinalidade, o teto de
 * séries por métrica corta as últimas e o p95 da rota que importa some justamente sob carga.</p>
 *
 * <p>Regra: template do handler (tem `{`) passa intacto; todo o resto vira um padrão da lista
 * fechada abaixo — identificador (UUID, id de recurso, número longo) vira {@code {id}}, nome de
 * usuário vira {@code {usuario}}, e caminho fora da lista vira {@code /outra}. A lista mora aqui,
 * com teste próprio: acrescentar caminho é decisão registrada, não efeito colateral de um
 * controller novo.</p>
 */
public final class RotaNormalizada {

	public static final String METRICA_HTTP = "http.server.requests";

	public static final String TAG_URI = "uri";

	/** Rótulo de requisição que não casou com rota nenhuma (HTTP 404). */
	public static final String NAO_CASOU = "UNMATCHED";

	/** Rótulo de caminho que não está na lista fechada: nunca o caminho cru. */
	public static final String OUTRA = "/outra";

	/** Nome de perfil inventado por quem varre a superfície: não vira série própria. */
	public static final String USUARIO = "/{usuario}";

	/** Teto do rótulo: caminho maior não descreve rota. */
	private static final int MAX_LEN = 160;

	/** UUID, id de recurso (`post_<hex>`, `job_<hex>`) ou sequência de 6+ dígitos. */
	private static final Pattern ID = Pattern.compile(
		"[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
			+ "|[a-z]{2,8}[_-][0-9a-zA-Z]{8,}|\\d{6,}");

	/** Segmento literal: letra, dígito e hífen, sem ser só número e sem cara de identificador. */
	private static final Pattern LITERAL = Pattern.compile("(?![0-9]+$)[a-z0-9-]{1,32}");

	private RotaNormalizada() {
	}

	/**
	 * O rótulo de rota de um caminho bruto (com ou sem query string).
	 *
	 * <p>A tabela cobre a superfície que importa para a latência de entrega — feed, perfil,
	 * mensagens, vitrines — e as rotas operacionais. O resto cai em {@link #OUTRA}.</p>
	 */
	public static String de(String path) {
		if (path == null || path.isBlank() || "/".equals(path)) {
			return "/";
		}
		String caminho = caminhoSemPrefixos(path);
		if (caminho.indexOf('{') >= 0) {
			// Já é template do handler: é o rótulo certo, não mexer.
			return limitar(caminho);
		}
		String[] s = caminho.split("/");
		int inicio = 0;
		while (inicio < s.length && s[inicio].isEmpty()) {
			inicio++;
		}
		if (inicio >= s.length) {
			return "/";
		}
		String primeira = s[inicio];
		String segunda = inicio + 1 < s.length ? s[inicio + 1] : "";
		String terceira = inicio + 2 < s.length ? s[inicio + 2] : "";
		String quarta = inicio + 3 < s.length ? s[inicio + 3] : "";
		String chave = primeira.toLowerCase(Locale.ROOT);
		String rotulo = switch (chave) {
			case "feed" -> feed(segunda, terceira, quarta);
			case "users" -> perfil(segunda, terceira);
			case "ranking" -> "/ranking";
			case "communities" -> listaComId(segunda, "/communities");
			case "events" -> listaComId(segunda, "/events");
			case "jobs" -> listaComId(segunda, "/jobs");
			case "messages", "conversations" -> listaComId(segunda, "/messages");
			case "me" -> "/me" + literal(segunda);
			case "auth" -> literalAte(segunda, terceira, "/auth");
			case "health", "livez", "readyz", "version" -> "/" + chave;
			case "stats" -> literalAte(segunda, "", "/stats");
			case "admin" -> literalAte(segunda, terceira, "/admin");
			default -> primeira.startsWith("@") || primeira.startsWith("~") ? USUARIO : OUTRA;
		};
		return limitar(rotulo);
	}

	private static String feed(String segundo, String terceiro, String quarta) {
		if (segundo.isEmpty()) {
			return "/feed";
		}
		if ("posts".equalsIgnoreCase(segundo)) {
			return "/feed/posts/{id}" + literal(quarta);
		}
		return ehLiteral(segundo) ? "/feed/" + segundo.toLowerCase(Locale.ROOT) : "/feed/{id}";
	}

	private static String perfil(String segundo, String terceiro) {
		if (segundo.isEmpty()) {
			return "/users";
		}
		if ("by-id".equalsIgnoreCase(segundo)) {
			return "/users/by-id/{id}";
		}
		return "/users/{usuario}" + literal(terceiro);
	}

	private static String listaComId(String segundo, String raiz) {
		if (segundo.isEmpty()) {
			return raiz;
		}
		return ehLiteral(segundo) ? raiz + "/" + segundo.toLowerCase(Locale.ROOT) : raiz + "/{id}";
	}

	private static String literal(String segmento) {
		return ehLiteral(segmento) ? "/" + segmento.toLowerCase(Locale.ROOT) : "";
	}

	private static String literalAte(String segundo, String terceiro, String raiz) {
		if (segundo.isEmpty()) {
			return raiz;
		}
		if (!ehLiteral(segundo)) {
			return raiz + "/{id}";
		}
		String primeiro = raiz + "/" + segundo.toLowerCase(Locale.ROOT);
		return terceiro.isEmpty() ? primeiro : ehLiteral(terceiro) ? primeiro + "/" + terceiro.toLowerCase(Locale.ROOT)
				: primeiro + "/{id}";
	}

	/** Segmento em forma de palavra de rota: curto, só ASCII, sem cara de identificador. */
	private static boolean ehLiteral(String segmento) {
		return segmento != null && LITERAL.matcher(segmento).matches() && !ID.matcher(segmento).matches();
	}

	private static String limitar(String rotulo) {
		return rotulo.length() > MAX_LEN ? rotulo.substring(0, MAX_LEN) : rotulo;
	}

	/** Sem query string e sem o prefixo `/api` (o gateway tira; o pod pode receber as duas formas). */
	private static String caminhoSemPrefixos(String path) {
		String caminho = path;
		int interroga = caminho.indexOf('?');
		if (interroga >= 0) {
			caminho = caminho.substring(0, interroga);
		}
		int fragmento = caminho.indexOf('#');
		if (fragmento >= 0) {
			caminho = caminho.substring(0, fragmento);
		}
		if (caminho.startsWith("/api/")) {
			caminho = caminho.substring(4);
		}
		return caminho;
	}
}
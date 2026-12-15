package com.socialcoisa.rede.apiv1.origins;

import java.io.IOException;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import com.socialcoisa.rede.shared.web.RequestPath;
import com.socialcoisa.rede.shared.web.TrustedOriginCors;

import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Toda requisição precisa de uma origem cadastrada para ser atendida.
 *
 * Duas classes de origem:
 * <ul>
 * <li><b>Confiável</b> — as do próprio app ({@code CORS_ALLOWED_ORIGINS}) e os padrões de
 * {@code rede.origins.trusted} (ex.: {@code https://*.b7cloud.com.br}), numa lista única com o CORS
 * ({@link AppOriginRegistry}). Aceitas em todas as rotas; {@code /admin/**} e
 * {@code /moderation/**} exigem uma origem explícita, nunca um subdomínio de curinga.</li>
 * <li><b>Cadastrada</b> — origem de terceiro registrada em {@code /developers/origins}. Aceita nas
 * rotas normais, mas NUNCA em admin/moderação, e pode ser bloqueada automaticamente pelo
 * {@link OriginAbuseGuard} se gerar recusas em série.</li>
 * </ul>
 *
 * Navegador manda {@code Origin}; chamadas de servidor (SSR, curl, integrações) mandam
 * {@code X-Client-Origin}. Se o {@code Origin} vier, ele é a autoridade e o {@code X-Client-Origin}
 * não o substitui — só serve para detectar tentativa de falsificação (contada como suspeita).
 *
 * Fluxos de terceiros/infra sem origem do app (webhook do GitHub, callbacks OAuth/gov.br,
 * health/version, páginas públicas, mídia GET e descadastro) ficam isentos.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
class RequestOriginFilter extends OncePerRequestFilter {

	/**
	 * Cópia anexada a uma denúncia: lida só com assinatura de curto prazo ou sessão do dono/moderação
	 * (ver {@code ReportAttachmentController}). Entra pela lista de rotas sem origem porque é aberta
	 * por servidor e cliente de e-mail (painel, notificação), que não têm a origem do app.
	 */
	private static final PathPattern REPORT_ATTACHMENT_PATH = PathPatternParser.defaultInstance
		.parse("/media/attachments/*");

	private static final PathPattern ADMIN_PATH = PathPatternParser.defaultInstance.parse("/admin/**");
	private static final PathPattern MODERATION_PATH = PathPatternParser.defaultInstance.parse("/moderation/**");

	static final String CLIENT_ORIGIN_HEADER = "X-Client-Origin";

	private final DeveloperOriginService origins;
	private final OriginAbuseGuard abuse;
	/** App origins: a mesma lista que o CORS usa (fonte única, ver {@link AppOriginRegistry}). */
	private final AppOriginRegistry appOrigins;
	private final boolean enforce;

	RequestOriginFilter(DeveloperOriginService origins, OriginAbuseGuard abuse, AppOriginRegistry appOrigins,
			@Value("${rede.origins.enforce:true}") boolean enforce) {
		this.origins = origins;
		this.abuse = abuse;
		this.appOrigins = appOrigins;
		this.enforce = enforce;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		// Marked even when enforcement is off: filters that answer early reflect only these origins.
		boolean credentialedBrowserOrigin = false;
		// A mesma marca da credencial, mas pela lista que o portão consulta: onde o perfil aceita
		// subdomínio de curinga, ele entra na lista de confiança e não na de credencial.
		boolean adminCredentialedOrigin = false;
		String browserOrigin = request.getHeader("Origin");
		if (StringUtils.hasText(browserOrigin) && isTrusted(matchForm(browserOrigin))) {
			adminCredentialedOrigin = true;
		}
		if (StringUtils.hasText(browserOrigin) && isCredentialed(matchForm(browserOrigin))) {
			credentialedBrowserOrigin = true;
			TrustedOriginCors.markTrusted(request, browserOrigin);
		}
		if (!enforce) {
			chain.doFilter(request, response);
			return;
		}
		String path = RequestPath.applicationPath(request);
		String method = request.getMethod();

		// Preflight é sempre respondido, de qualquer origem: ele não executa nada nem devolve dado,
		// e a operação real continua passando por este filtro. Recusar o OPTIONS só transforma a
		// recusa em falha de CORS no navegador — a ação aparece como "sem conexão" sem nunca ter
		// chegado ao servidor.
		//
		// A exceção é o gateway S3: o `OPTIONS` sem `Origin` ali não é preflight, é a pergunta do
		// cliente de credencial sobre o que ela pode fazer. Quem responde é o `S3OptionsFilter`, que
		// roda depois deste (HIGHEST_PRECEDENCE + 6) e fala o vocabulário do S3 — `Allow` da
		// credencial com assinatura, `403` em XML sem ela. Responder `204` aqui engolia a pergunta
		// e dizia que a credencial podia tudo (#1121).
		if ("OPTIONS".equalsIgnoreCase(method) && !optionsDoGatewayS3(request, path)) {
			String preflightOrigin = request.getHeader("Origin");
			if (StringUtils.hasText(preflightOrigin)) {
				if (isAdminPath(request) && !adminCredentialedOrigin) {
					// O front é cross-origin com cookie: `/admin` e `/moderação` só aceitam a origem
					// que o portão aceita (a mesma lista, ver abaixo). Responder "pode" a qualquer
					// outra origem trocava a recusa do portão por um erro de CORS no navegador, sem
					// corpo e sem `x-request-id` — o painel de admin ficava com "NetworkError" em
					// todas as abas. A lista de credencial serve só ao `Allow-Credentials`: onde o
					// perfil aceita subdomínio de curinga, ele passaria no portão e aqui seria recusado.
					denyAdminPreflight(response);
					return;
				}
				setCors(response, preflightOrigin);
				// O front chama a API cross-origin com o cookie de sessão: sem ecoar a credencial
				// aqui o navegador descarta o preflight ("Allow-Credentials ... must be 'true'") e a
				// tela fica sem dados. Só a origem explicita do próprio app recebe isso — origem de
				// terceiro cadastrada e subdominio de curinga continuam saindo sem credencial.
				if (credentialedBrowserOrigin) {
					response.setHeader("Access-Control-Allow-Credentials", "true");
				}
			}
			preflight(request, response);
			return;
		}

		// Fluxos controlados por terceiros ou infraestrutura que não têm origem do app.
		if (bypass(method, path)) {
			chain.doFilter(request, response);
			return;
		}

		String origin = request.getHeader("Origin");
		String clientOrigin = request.getHeader(CLIENT_ORIGIN_HEADER);
		String declared = StringUtils.hasText(origin) ? origin : clientOrigin;

		if (!StringUtils.hasText(declared)) {
			if (allowsNoOrigin(method, path)) {
				chain.doFilter(request, response);
				return;
			}
			reject(request, response, "ORIGIN_REQUIRED",
				"Toda requisicao precisa de origem cadastrada. O navegador envia Origin; chamadas de "
					+ "servidor devem enviar X-Client-Origin com uma origem cadastrada.");
			return;
		}

		String normalized = matchForm(declared);
		boolean trusted = isTrusted(normalized);
		boolean credentialed = isCredentialed(normalized);
		boolean registered = !trusted && origins.allowedOrigins().contains(normalized);

		// Origin presente + X-Client-Origin diferente: tentativa de declarar outra origem.
		if (StringUtils.hasText(origin) && StringUtils.hasText(clientOrigin)
				&& !matchForm(origin).equals(matchForm(clientOrigin))
				&& origins.allowedOrigins().contains(matchForm(origin))) {
			abuse.recordFailure(matchForm(origin));
		}

		if (!trusted && !registered) {
			if (origins.isBlocked(normalized)) {
				reject(request, response, "ORIGIN_BLOCKED",
					"Esta origem foi bloqueada por atividade suspeita. Remova-a em /developers/origins.");
			}
			else {
				reject(request, response, "ORIGIN_NOT_ALLOWED",
					"Cadastre a origem do seu app em /developers/origins para usar a API.");
			}
			return;
		}

		// Admin e moderação: só a origem explicita do frontend, nunca terceiro nem subdominio de curinga.
		if (isAdminPath(request) && !credentialed) {
			if (StringUtils.hasText(origin)) {
				setCors(response, origin);
			}
			abuse.recordFailure(normalized);
			reject(request, response, "ORIGIN_NOT_TRUSTED",
				"Rotas de administracao e moderacao aceitam apenas a origem do frontend.");
			return;
		}

		if (trusted) {
			// O preflight da PROPRIA origem tambem e respondido aqui. Em `/admin` o OPTIONS caia no
			// handler, que exige sessao: o navegador recebia 500 no preflight e o painel de
			// moderacao nunca abria (`NetworkError` no console). O resto segue no CORS estatico.
			if ("OPTIONS".equalsIgnoreCase(method) && StringUtils.hasText(origin)) {
				setCors(response, origin);
				// Only an explicit app origin may send the HttpOnly session cookie.
				if (credentialed) {
					response.setHeader("Access-Control-Allow-Credentials", "true");
				}
				if (preflight(request, response)) {
					return;
				}
			}
			chain.doFilter(request, response);
			return;
		}

		// Origem de terceiro cadastrada: responde o CORS e conta recusas para o bloqueio automático.
		if (StringUtils.hasText(origin)) {
			setCors(response, origin);
			if (preflight(request, response)) {
				return;
			}
		}
		chain.doFilter(request, response);
		int status = response.getStatus();
		if (status == 401 || status == 403 || status == 429) {
			abuse.recordFailure(normalized);
		}
	}

	private boolean isTrusted(String normalized) {
		return appOrigins.isTrusted(normalized);
	}

	/** CORS com credenciais: so origem explicita; curinga de subdominio nao entra. */
	private boolean isCredentialed(String normalized) {
		return appOrigins.isCredentialed(normalized);
	}

	/** Responde o preflight de uma origem de terceiro cadastrada. */
	private static boolean preflight(HttpServletRequest request, HttpServletResponse response)
			throws IOException {
		if (!"OPTIONS".equalsIgnoreCase(request.getMethod())) {
			return false;
		}
		response.setHeader("Access-Control-Allow-Methods", "GET,POST,PUT,PATCH,DELETE,OPTIONS");
		String requested = request.getHeader("Access-Control-Request-Headers");
		response.setHeader("Access-Control-Allow-Headers", StringUtils.hasText(requested) ? requested : "*");
		response.setHeader("Access-Control-Max-Age", "600");
		response.setStatus(204);
		return true;
	}

	private static void setCors(HttpServletResponse response, String origin) {
		response.setHeader("Access-Control-Allow-Origin", origin);
		response.setHeader("Vary", "Origin");
	}

	/** Recusa explícita do preflight de admin/moderação fora da origem do app (ver o comentário acima). */
	private static void denyAdminPreflight(HttpServletResponse response) throws IOException {
		response.setStatus(403);
		response.setHeader("Cache-Control", "no-store");
		// Sem refletir a origem: o navegador lê isto como CORS negado, que é o que o portão diria
		// para o GET/HEAD/escrita logo em seguida.
		response.setContentType(MediaType.APPLICATION_JSON_VALUE);
		response.setCharacterEncoding("UTF-8");
		response.getWriter()
			.write("{\"code\":\"ORIGIN_NOT_TRUSTED\",\"message\":\"Rotas de administracao e moderacao aceitam apenas a origem do frontend.\"}");
	}

	/**
	 * O `OPTIONS` de `/s3` e `/s3/...` (nunca `/s3alguma-coisa`) que não é preflight de navegador:
	 * sem `Access-Control-Request-Method` ele não pergunta pela política de CORS, e o preflight real
	 * continua respondido aqui como em qualquer rota.
	 */
	private static boolean optionsDoGatewayS3(HttpServletRequest request, String path) {
		return eGatewayS3(path) && !StringUtils.hasText(request.getHeader("Access-Control-Request-Method"));
	}

	private static boolean eGatewayS3(String path) {
		return path.startsWith("/s3") && (path.length() == 3 || path.charAt(3) == '/');
	}

	/**
	 * Rotas que pertencem a outro sistema (GitHub, provedores OAuth, gov.br) ou à infraestrutura.
	 * Elas autenticam por conta própria (HMAC, state/nonce) e não têm a origem do app.
	 */
	private static boolean bypass(String method, String path) {
		if (path.equals("/health") || path.equals("/version")) {
			return true;
		}
		if (path.startsWith("/actuator")) {
			return true;
		}
		if (path.startsWith("/webhooks/")) {
			return true;
		}
		if (path.startsWith("/identity/govbr/")) {
			return true;
		}
		// Ponte com o servidor de reunião (gateway do Epapo): chamada de servidor, sem Origin, e
		// com segredo compartilhado próprio conferido no controller.
		if (path.startsWith("/calls/rooms/") || (path.startsWith("/calls/") && path.contains("/gateway/entry/"))) {
			return true;
		}
		return path.startsWith("/auth/oauth/")
				&& ("GET".equalsIgnoreCase(method) || path.endsWith("/callback"));
	}

	/**
	 * Conteúdo público que pode ser aberto direto no navegador, carregado como imagem ou clicado
	 * de um e-mail. Se vier uma origem, ela ainda é validada antes.
	 */
	private static boolean allowsNoOrigin(String method, String path) {
		if (path.startsWith("/pages/")) {
			return true;
		}
		if (path.startsWith("/media/") && "GET".equalsIgnoreCase(method)) {
			return true;
		}
		// A midia servida pelo proprio app (proxy do bucket): `<img>` e `<video>` nao mandam Origin.
		if (path.startsWith("/storage/") && ("GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method))) {
			return true;
		}
		// Figurinha de chat: mesmo caso — o `<img>` do texto e da grade nao manda Origin, e a imagem e
		// conteudo publico de leitura. As rotas de DADOS do catalogo (`/emotes`, `/emotes/index`)
		// continuam exigindo origem.
		if (path.startsWith("/emotes/image/") && ("GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method))) {
			return true;
		}
		// Link de confirmação do novo e-mail: clique no cliente de e-mail, sem Origin.
		if (path.equals("/auth/email/change/confirm") && "GET".equalsIgnoreCase(method)) {
			return true;
		}
		// Feed RSS/Atom do blog: o leitor de RSS e um cliente sem navegador, logo sem Origin. So a
		// leitura do feed abre (GET/HEAD, `/blogs/{slug}/feed.xml`); as rotas de DADOS do blog seguem
		// exigindo origem.
		if (("GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method)) && isBlogFeedPath(path)) {
			return true;
		}
		// Links de descadastro (newsletter do blog e resumo semanal): clique no cliente de e-mail.
		if (path.equals("/blogs/descadastrar") || path.equals("/notifications/digest/unsubscribe")) {
			return true;
		}
		// Cópia de denúncia pelo endereço assinado: sem origem, e nunca renderizada (download opaco).
		if (("GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method))
				&& REPORT_ATTACHMENT_PATH.matches(org.springframework.http.server.PathContainer.parsePath(path))) {
			return true;
		}
		// Nó da rede: o runtime roda em container e fala por curl, sem navegador e sem Origin. A
		// credencial é própria do contrato do nó — token de provisionamento de uso único no enroll,
		// X-Node-Id + X-Node-Key (e a prova de resultado em /tasks) no resto. Sem esta exceção todo
		// enroll morria em 403 ORIGIN_REQUIRED e o bootstrap dizia "token inválido, expirado ou já
		// usado?", culpando a chave do participante por uma recusa que era do gate.
		if (path.startsWith("/network/")) {
			return true;
		}
		// Gateway S3 (§4.59): aws-cli, SDK, rclone e o backup do nó falam SigV4, não navegador, e
		// nunca mandam Origin. Sem esta exceção, com `enforce=true` (produção) TODO cliente S3 levava
		// 403 ORIGIN_REQUIRED — o gateway só funcionava porque a suíte roda com o gate desligado. A
		// porteira é a assinatura, que é mais forte que a origem; uma origem inventada não passa por
		// cima dela.
		return path.startsWith("/s3") && (path.length() == 3 || path.charAt(3) == '/');
	}

	private static boolean isBlogFeedPath(String path) {
		String[] parts = path.split("/", -1);
		return parts.length == 4 && parts[0].isEmpty() && parts[1].equals("blogs") && !parts[2].isEmpty()
			&& parts[3].equals("feed.xml");
	}

	/** Rotas do painel: somente a origem confiável do frontend. */
	private static boolean isAdminPath(HttpServletRequest request) {
		var path = RequestPath.segments(request);
		return ADMIN_PATH.matches(path) || MODERATION_PATH.matches(path);
	}

	private static void reject(HttpServletRequest request, HttpServletResponse response, String code,
			String message) throws IOException {
		response.setStatus(403);
		// Um CDN/proxy não pode guardar o bloqueio e devolvê-lo para uma origem válida depois.
		response.setHeader("Cache-Control", "no-store");
		// Sem o cabeçalho de CORS o navegador mostra a recusa como "falha de rede" e esconde o
		// código real (ORIGIN_NOT_TRUSTED vira CORS na tela). Só a origem confiável é refletida;
		// as recusas por origem não cadastrada/bloqueada continuam sem ele, como antes.
		TrustedOriginCors.apply(request, response);
		response.setContentType(MediaType.APPLICATION_JSON_VALUE);
		response.setCharacterEncoding("UTF-8");
		response.getWriter().write("{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}");
	}

	/** Forma de comparação: esquema/host minúsculos e sem barra final. */
	static String matchForm(String origin) {
		return AppOriginRegistry.matchForm(origin);
	}
}

package com.socialcoisa.rede.shared.web;

import java.io.IOException;
import java.util.Arrays;

import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Headers de seguranca para as respostas da API.
 *
 * A API so devolve JSON, entao uma CSP restritiva e segura — exceto nas paginas de documentacao
 * (Swagger UI), que ficam fora das diretivas quando habilitadas para uso interno.
 */
@Component
class SecurityHeadersFilter extends OncePerRequestFilter {

	private static final String SESSION_COOKIE = "enois_session";

	private static final String STRICT_CSP = "default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'";

	/**
	 * Câmera e microfone ficam abertos para a própria página e para o servidor de reunião que a
	 * gente hospeda — é de onde a pessoa entra na chamada. Nenhum outro domínio entra na lista: a
	 * política continua fechando a mídia para terceiros.
	 */
	private final String permissionsPolicy;

	SecurityHeadersFilter() {
		this("");
	}

	SecurityHeadersFilter(@org.springframework.beans.factory.annotation.Value("${rede.calls.epapo.url:}") String callUrl) {
		String hosts = "";
		if (callUrl != null && !callUrl.isBlank()) {
			try {
				java.net.URI uri = java.net.URI.create(callUrl.trim());
				if (uri.getScheme() != null && uri.getHost() != null) {
					hosts = " " + uri.getScheme() + "://" + uri.getHost()
						+ (uri.getPort() > 0 ? ":" + uri.getPort() : "");
				}
			}
			catch (IllegalArgumentException malformed) {
				// URL inválida não abre nada: a política fica só com `self`.
			}
		}
		this.permissionsPolicy = "geolocation=(), microphone=(self" + hosts + "), camera=(self" + hosts
			+ "), display-capture=(self)";
	}

	/**
	 * O documento do quadro do KofScript e feito para ser embutido pelo app (origem de conteudo):
	 * `DENY` e `frame-ancestors 'none'` aqui seriam a negacao da propria funcao dele. Ele traz a
	 * CSP inteira no cabecalho, com `frame-ancestors` restrito aos dominios do site — mais apertada
	 * que a desta classe, e resolvida no proprio controller. O resto da politica (nosniff, COOP,
	 * CORP, referrer) continua valendo, por isso o filtro nao e pulado: so nao mexe nessas
	 * diretivas de embutir.
	 */
	private static final String KOF_SANDBOX_PATH = "/kof/kof-sandbox.html";

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
			throws ServletException, IOException {
		boolean embutivel = KOF_SANDBOX_PATH.equals(request.getRequestURI());
		if (isDocumentationPath(request.getRequestURI())) {
			response.setHeader("Content-Security-Policy", "frame-ancestors 'none'");
		}
		else if (!embutivel) {
			response.setHeader("Content-Security-Policy", STRICT_CSP);
		}
		response.setHeader("X-Content-Type-Options", "nosniff");
		if (!embutivel) {
			response.setHeader("X-Frame-Options", "DENY");
		}
		response.setHeader("Cross-Origin-Opener-Policy", "same-origin");
		response.setHeader("Cross-Origin-Resource-Policy", "same-site");
		response.setHeader("Referrer-Policy", "no-referrer");
		response.setHeader("Permissions-Policy", permissionsPolicy);
		// O trafego chega pelo ALB (HTTPS); includeSubDomains protege os subdominios do mesmo host.
		response.setHeader("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
		if (isAuthenticated(request)) {
			// Per-user data must not be kept by the browser or shared caches.
			response.setHeader("Cache-Control", "no-store");
		}
		filterChain.doFilter(request, response);
	}

	private boolean isAuthenticated(HttpServletRequest request) {
		if (request.getHeader("X-Session-Token") != null) {
			return true;
		}
		Cookie[] cookies = request.getCookies();
		return cookies != null && Arrays.stream(cookies).anyMatch(c -> SESSION_COOKIE.equals(c.getName()));
	}

	private boolean isDocumentationPath(String path) {
		return path.startsWith("/swagger-ui")
			|| path.startsWith("/v3/api-docs")
			|| path.endsWith("/openapi.json");
	}
}
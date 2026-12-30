package com.socialcoisa.rede.shared.security;

import java.io.IOException;
import java.util.Map;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Limite por IP nas rotas públicas do nó {@code BROWSER} (etapa D): desafio, renovação de
 * credencial, heartbeat, listagem e consumo de permissão.
 *
 * <p>Por que filtro: o runtime do navegador fala sem sessão em algumas dessas portas, então não há
 * a rede de proteção do interceptor de escrita; a regra por caminho garante que nenhuma rota
 * pública nova do bloco nasça sem teto. A resposta é 429 com {@code BROWSER_RATE_LIMITED}, CORS
 * refletido para origem confiável e {@code Retry-After}.</p>
 */
@Component
@Order(2)
class BrowserNodeRateLimitFilter extends OncePerRequestFilter {

	private static final Map<String, String> POST_RULES = Map.of(
		"/network/browser-nodes/challenge", IpRateLimiter.BROWSER_CHALLENGE,
		"/network/browser-nodes/me/credential", IpRateLimiter.BROWSER_CREDENTIAL,
		"/network/browser-nodes/me/heartbeat", IpRateLimiter.BROWSER_HEARTBEAT,
		"/network/browser-nodes/me/permissions/consume", IpRateLimiter.BROWSER_PERMISSION);
	private static final Map<String, String> GET_RULES = Map.of(
		"/network/browser-nodes/me/permissions", IpRateLimiter.BROWSER_PERMISSION);
	/** Rotas com id no caminho (sinais e pares): qualquer método conta no balde de sinalização. */
	private static final Map<String, String> PREFIX_RULES = Map.of(
		"/network/browser-nodes/me/signals", IpRateLimiter.BROWSER_SIGNAL,
		"/network/browser-nodes/me/peers", IpRateLimiter.BROWSER_SIGNAL);

	private final IpRateLimiter limiter;
	private final ClientIpResolver ipResolver;

	BrowserNodeRateLimitFilter(IpRateLimiter limiter, ClientIpResolver ipResolver) {
		this.limiter = limiter;
		this.ipResolver = ipResolver;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
			throws ServletException, IOException {
		String action = actionFor(request);
		if (action != null && !limiter.tryAcquire(action, ipResolver.resolve(request))) {
			RateLimitResponses.send(request, response, 60, "BROWSER_RATE_LIMITED",
				"Muitas requisicoes do navegador voluntario. Aguarde e tente de novo.");
			return;
		}
		filterChain.doFilter(request, response);
	}

	private static String actionFor(HttpServletRequest request) {
		String normalized = normalizedPath(request);
		String method = request.getMethod();
		if ("POST".equalsIgnoreCase(method)) {
			String exact = POST_RULES.get(normalized);
			if (exact != null) {
				return exact;
			}
		}
		if ("GET".equalsIgnoreCase(method)) {
			String exact = GET_RULES.get(normalized);
			if (exact != null) {
				return exact;
			}
		}
		// Preflight CORS (OPTIONS) nunca entra no balde; demais métodos das rotas prefixadas, sim.
		if (!"POST".equalsIgnoreCase(method) && !"GET".equalsIgnoreCase(method)
				&& !"DELETE".equalsIgnoreCase(method)) {
			return null;
		}
		for (Map.Entry<String, String> rule : PREFIX_RULES.entrySet()) {
			String prefix = rule.getKey();
			if (normalized.equals(prefix) || normalized.startsWith(prefix + "/")) {
				return rule.getValue();
			}
		}
		return null;
	}

	private static String normalizedPath(HttpServletRequest request) {
		String path = request.getRequestURI();
		String context = request.getContextPath();
		if (context != null && !context.isEmpty() && path.startsWith(context)) {
			path = path.substring(context.length());
		}
		return path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
	}

	/** A rota da regra, já sem o prefixo de contexto (`/api` em produção, vazio nos testes). */
	private static String pathRule(HttpServletRequest request, Map<String, String> rules) {
		return rules.get(normalizedPath(request));
	}
}

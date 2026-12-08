package com.socialcoisa.rede.shared.web;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Locale;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.socialcoisa.rede.moderation.application.HoneypotGuard;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Vê o campo-armadilha antes de qualquer controller: toda escrita cujo JSON traz
 * {@link HoneypotGuard#FIELD} preenchido ganha a marca {@link HoneypotGuard#DECOY_ATTRIBUTE} no
 * pedido, e o {@link WriteRouteInterceptor} devolve sucesso falso sem deixar a escrita chegar ao
 * banco. É o honeypot que o cadastro, o post e o comentário já têm — replicado para as rotas que
 * ninguém lembrou de proteger.
 *
 * <p>O corpo é lido uma vez e reapresentado ({@link CachedBodyRequest}) porque o InputStream do
 * Servlet é de uso único: o advice de links e o conversor do controller vêm depois daqui e precisam
 * do corpo intacto. A marca não substitui a checagem do controller onde o DTO declara o campo: as
 * duas rotas de conteúdo respondem falsos no formato que o app espera, e a varredura anônima do
 * cadastro continua tendo a resposta falsa própria dela.</p>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 7)
class DecoyBodyFilter extends OncePerRequestFilter {

	/** O mesmo teto do advice de links: corpo maior que isto não passa do parse em lugar nenhum. */
	private static final int MAX_JSON_BODY = 2 * 1024 * 1024;

	private final ObjectMapper objectMapper;

	DecoyBodyFilter(ObjectMapper objectMapper) {
		this.objectMapper = objectMapper;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		String method = request.getMethod();
		if (!"POST".equalsIgnoreCase(method) && !"PUT".equalsIgnoreCase(method)
				&& !"PATCH".equalsIgnoreCase(method) && !"DELETE".equalsIgnoreCase(method)) {
			return true;
		}
		String type = request.getContentType();
		if (type == null) {
			return true;
		}
		String lower = type.toLowerCase(Locale.ROOT);
		return !(lower.startsWith("application/json") || lower.contains("+json"));
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		// Corpo declarado maior que o teto: não materializa só para descobrir que passou. O advice
		// de links recusa o DTO acima do mesmo teto, como sempre recusou.
		if (request.getContentLengthLong() > MAX_JSON_BODY) {
			chain.doFilter(request, response);
			return;
		}
		byte[] body = readBody(request);
		String trap = filledTrap(body);
		HttpServletRequest effective = new CachedBodyRequest(request, body);
		if (trap != null) {
			effective.setAttribute(HoneypotGuard.DECOY_ATTRIBUTE, trap);
		}
		chain.doFilter(effective, response);
	}

	/** Lê o corpo até o teto; se passou (Content-Length mentiroso), ajunta o resto sem alterar nada. */
	private byte[] readBody(HttpServletRequest request) throws IOException {
		byte[] prefix = request.getInputStream().readNBytes(MAX_JSON_BODY + 1);
		if (prefix.length <= MAX_JSON_BODY) {
			return prefix;
		}
		ByteArrayOutputStream all = new ByteArrayOutputStream(prefix.length + 1024);
		all.writeBytes(prefix);
		all.writeBytes(request.getInputStream().readAllBytes());
		return all.toByteArray();
	}

	private String filledTrap(byte[] body) {
		if (body.length == 0) {
			return null;
		}
		try {
			JsonNode value = objectMapper.readTree(body).path(HoneypotGuard.FIELD);
			return value.isString() && !value.asString().isBlank() ? value.asString() : null;
		}
		catch (RuntimeException malformed) {
			// Corpo malformado: o conversor do controller reporta como sempre reportaria.
			return null;
		}
	}
}

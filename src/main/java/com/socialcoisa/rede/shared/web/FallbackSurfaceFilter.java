package com.socialcoisa.rede.shared.web;

import java.io.IOException;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Resposta padronizada para caminhos fora da superfície do aplicativo.
 *
 * <p>Um caminho que o roteador não conhece não precisa cair no formato de erro: a resposta é a
 * mesma em qualquer lugar da internet — 200, corpo em branco. Os utilitários legados que um dia
 * moraram neste domínio (/.env, /.git/config, /admin/, /phpmyadmin...) eram servidos do pacote
 * embutido; desde o relatório #1416 eles respondem em branco como qualquer outro caminho fora da
 * superfície.
 *
 * <p>Ordem: depois da observabilidade (cada atendimento fica no log), antes do filtro de origem —
 * um caminho fora da superfície não deve ganhar tratamento diferente por causa de cabeçalhos.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 4)
class FallbackSurfaceFilter extends OncePerRequestFilter {

	private final RouteSurface superficie;

	FallbackSurfaceFilter(RouteSurface superficie) {
		this.superficie = superficie;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		if (request.getDispatcherType() != DispatcherType.REQUEST) {
			chain.doFilter(request, response);
			return;
		}
		String caminho = caminho(request);
		String normalizado;
		try {
			normalizado = RequestPath.routingPath(request);
		}
		catch (IllegalArgumentException malformed) {
			response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
			response.setContentLength(0);
			return;
		}
		// Um literal codificado pode nao casar com o indice bruto, mas deve chegar aos guards.
		if (superficie.conhecido(caminho)
				|| (!normalizado.equals(caminho) && superficie.conhecido(normalizado))) {
			chain.doFilter(request, response);
			return;
		}
		// Os documentos legados (/.env, /.git/config, /admin/, /phpmyadmin...) não são mais
		// servidos: responderam como isca durante meses e o relatório de segurança #1416 apontou
		// credenciais falsas em 200 público (api.enois.ia.br/.env). Caminho fora da superfície
		// agora é sempre a resposta padronizada em branco, igual em todo canto.
		response.setStatus(200);
		response.setContentLength(0);
	}

	private String caminho(HttpServletRequest request) {
		String contexto = request.getContextPath() == null ? "" : request.getContextPath();
		String uri = request.getRequestURI();
		return (uri == null || uri.length() <= contexto.length()) ? "/" : uri.substring(contexto.length());
	}

}

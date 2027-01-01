package com.socialcoisa.rede.traducao.adapters.in.web;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.feed.domain.UserId;
import com.socialcoisa.rede.shared.security.ClientIpResolver;
import com.socialcoisa.rede.shared.security.IpRateLimiter;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;
import com.socialcoisa.rede.traducao.application.PostTranslation;
import com.socialcoisa.rede.traducao.application.TranslatePostService;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Tradução sob demanda de um post.
 *
 * Rota pública (um visitante lê um post sem sessão), então a autorização é a própria leitura do
 * post (post de canal privado responde 404) e o custo é limitado por IP. O texto nunca sai do
 * backend para o navegador de terceiro: o motor é o LibreTranslate da rede interna.
 */
@RestController
class TranslationController {

	private final TranslatePostService service;
	private final CurrentUserResolver currentUserResolver;
	private final IpRateLimiter rateLimiter;
	private final ClientIpResolver ipResolver;

	TranslationController(TranslatePostService service, CurrentUserResolver currentUserResolver,
			IpRateLimiter rateLimiter, ClientIpResolver ipResolver) {
		this.service = service;
		this.currentUserResolver = currentUserResolver;
		this.rateLimiter = rateLimiter;
		this.ipResolver = ipResolver;
	}

	record TranslateRequest(String targetLanguage) {
	}

	@PostMapping("/feed/posts/{postId}/translations")
	PostTranslation translate(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String postId, @RequestBody(required = false) TranslateRequest request,
			HttpServletRequest http) {
		if (!rateLimiter.tryAcquire(IpRateLimiter.TRANSLATION, ipResolver.resolve(http))) {
			throw new ApiException(429, "RATE_LIMITED", "Muitas traduções em sequência. Espere alguns minutos.");
		}
		UserId viewerId = viewerIdOrNull(sessionToken);
		return service.translatePost(postId, request == null ? null : request.targetLanguage(), viewerId);
	}

	private UserId viewerIdOrNull(String sessionToken) {
		try {
			return currentUserResolver.resolve(sessionToken).id();
		}
		catch (RuntimeException anonymous) {
			return null;
		}
	}
}

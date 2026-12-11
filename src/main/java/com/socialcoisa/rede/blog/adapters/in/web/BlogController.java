package com.socialcoisa.rede.blog.adapters.in.web;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.blog.application.BlogPostView;
import com.socialcoisa.rede.blog.application.BlogService;
import com.socialcoisa.rede.blog.application.BlogSummaryView;
import com.socialcoisa.rede.blog.application.BlogView;
import com.socialcoisa.rede.blog.domain.BlogPostFormat;
import com.socialcoisa.rede.idempotency.application.CommandResponse;
import com.socialcoisa.rede.idempotency.application.IdempotencyApplicationService;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;
import com.socialcoisa.rede.shared.web.StatusResponse;

/**
 * Blogs: a vitrine (aba Blogs) e a pagina publica do cantinho de cada pessoa.
 *
 * Leitura e publica de proposito — `/blog/{username}` e o link que a pessoa compartilha, e exigir
 * sessao ali derrubaria quem recebeu o link no login (mesma regra do post e do perfil). A sessao,
 * quando existe, so acrescenta o estado do visitante (se ele ja segue o blog / se o blog e dele).
 */
@RestController
@RequestMapping("/blogs")
class BlogController {

	private static final int MAX_LIMIT = 100;

	private final BlogService blogService;
	private final com.socialcoisa.rede.blog.application.BlogNewsletterService newsletter;
	private final com.socialcoisa.rede.feed.application.ScheduledPostService scheduling;
	private final CurrentUserResolver currentUserResolver;
	private final IdempotencyApplicationService idempotency;
	private final String frontendUrl;
	private final Clock clock;

	BlogController(BlogService blogService, com.socialcoisa.rede.blog.application.BlogNewsletterService newsletter,
			com.socialcoisa.rede.feed.application.ScheduledPostService scheduling,
			CurrentUserResolver currentUserResolver, IdempotencyApplicationService idempotency,
			@Value("${rede.frontend.url}") String frontendUrl, Clock clock) {
		this.blogService = blogService;
		this.scheduling = scheduling;
		this.newsletter = newsletter;
		this.currentUserResolver = currentUserResolver;
		this.idempotency = idempotency;
		this.frontendUrl = frontendUrl.endsWith("/") ? frontendUrl.substring(0, frontendUrl.length() - 1) : frontendUrl;
		this.clock = clock;
	}

	@GetMapping
	List<BlogSummaryView> directory(@RequestParam(defaultValue = "50") int limit,
			@RequestParam(required = false) String query) {
		return blogService.directory(query, Math.clamp(limit, 1, MAX_LIMIT));
	}

	@GetMapping("/{slug}")
	BlogView blog(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String slug) {
		CurrentUser user = resolveSafely(sessionToken);
		return blogService.blogOf(slug, user == null ? null : user.id().value())
			.orElseThrow(() -> new ApiException(404, "BLOG_NOT_FOUND", "Blog nao encontrado."));
	}

	/**
	 * Feed Atom do blog, para quem acompanha por um leitor de RSS. Publico e sem sessao (o leitor nao
	 * tem), com as mesmas regras de visibilidade da pagina do blog: conta banida ou titulo suspeito = 404.
	 */
	@GetMapping("/{slug}/feed.xml")
	ResponseEntity<String> feed(@PathVariable String slug) {
		BlogView blog = blogService.blogOf(slug, null)
			.orElseThrow(() -> new ApiException(404, "BLOG_NOT_FOUND", "Blog nao encontrado."));
		return ResponseEntity.ok()
			.header(HttpHeaders.CONTENT_TYPE, BlogAtomFeed.CONTENT_TYPE)
			.header(HttpHeaders.CACHE_CONTROL, "public, max-age=300")
			.body(BlogAtomFeed.render(blog, frontendUrl, Instant.now(clock)));
	}

	/** O meu blog, para o editor. `null` = ainda nao existe (a tela oferece criar). */
	@GetMapping("/me")
	BlogView mine(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return blogService.mine(user.id().value()).orElse(null);
	}

	@PutMapping("/me")
	ResponseEntity<String> save(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@RequestBody BlogRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(request);
		return idempotency.execute(user.id(), "PUT", "/api/blogs/me", idempotencyKey, hash,
			() -> new CommandResponse(200, blogService
				.saveMine(user.id().value(), request.title(), request.description(), request.themeHtml())
				.withoutItems()));
	}

	@PostMapping("/me/posts")
	ResponseEntity<String> publish(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@RequestBody BlogPostRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(request);
		return idempotency.execute(user.id(), "POST", "/api/blogs/me/posts", idempotencyKey, hash,
			() -> new CommandResponse(201, blogService.publish(user.id().value(), request.title(), request.body(),
				request.format(), request.notifySubscribers() == null || request.notifySubscribers(),
				request.mediaIds())));
	}

	/**
	 * O post entra no blog na hora marcada, pelo mesmo caminho do botão "Publicar" (ponteiro no
	 * feed, aviso e e-mail a quem segue). Antes disso ele só aparece aqui, na fila do autor.
	 */
	@PostMapping("/me/posts/scheduled")
	ResponseEntity<String> schedule(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@RequestBody ScheduledBlogPostRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(request);
		return idempotency.execute(user.id(), "POST", "/api/blogs/me/posts/scheduled", idempotencyKey, hash,
			() -> new CommandResponse(201, scheduling.scheduleBlog(user.id().value(),
				new com.socialcoisa.rede.feed.application.ScheduledPostService.BlogScheduleCommand(request.title(),
					request.body(), request.format(), request.notifySubscribers() == null
						|| request.notifySubscribers(), instante(request.scheduledAt())),
				blogService)));
	}

	@GetMapping("/me/posts/scheduled")
	List<com.socialcoisa.rede.feed.application.ScheduledPostService.ScheduledBlogPost> scheduled(
			@RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		return scheduling.listBlog(user.id().value());
	}

	@PatchMapping("/me/posts/{postId}")
	ResponseEntity<String> edit(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@PathVariable String postId, @RequestBody BlogPostRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		String hash = idempotency.hash(request);
		return idempotency.execute(user.id(), "PATCH", "/api/blogs/me/posts/" + postId, idempotencyKey, hash,
			() -> new CommandResponse(200, blogService.edit(user.id().value(), postId, request.title(),
				request.body(), request.format(), request.mediaIds())));
	}

	@DeleteMapping("/me/posts/{postId}")
	StatusResponse delete(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String postId) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		blogService.delete(user.id().value(), postId);
		return new StatusResponse(postId, "DELETED");
	}

	@PostMapping("/{slug}/subscription")
	StatusResponse subscribe(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String slug) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		blogService.subscribe(user.id().value(), slug);
		return new StatusResponse(slug, "SUBSCRIBED");
	}

	@DeleteMapping("/{slug}/subscription")
	StatusResponse unsubscribe(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String slug) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		blogService.unsubscribe(user.id().value(), slug);
		return new StatusResponse(slug, "NOT_SUBSCRIBED");
	}

	/** Sessao opcional: sem sessao (ou com sessao invalida) a leitura publica continua. */
	private CurrentUser resolveSafely(String sessionToken) {
		try {
			return currentUserResolver.resolve(sessionToken);
		}
		catch (Exception ignored) {
			return null;
		}
	}

	record BlogRequest(String title, String description, String themeHtml) {
	}

	/**
	 * Descadastro num clique do e-mail da newsletter (sem sessao): o token cifrado carrega
	 * blog+assinante. Responde uma pagina HTML simples — quem clica vem de um cliente de e-mail,
	 * nao do app.
	 */
	@GetMapping(value = "/descadastrar", produces = org.springframework.http.MediaType.TEXT_HTML_VALUE)
	ResponseEntity<String> descadastrar(@RequestParam(required = false) String token) {
		boolean ok = newsletter.unsubscribeByToken(token);
		String titulo = ok ? "Inscrição cancelada" : "Link inválido";
		String mensagem = ok
			? "Pronto: você não vai mais receber os e-mails deste blog. A inscrição no Énóis segue, e você pode voltar quando quiser."
			: "Este link de descadastro não é válido (ou já foi usado). Abra o blog no Énóis e cancele por lá.";
		return com.socialcoisa.rede.shared.web.ConfirmationPage.of(ok, titulo, mensagem);
	}

	/** RFC 8058: o cliente de e-mail faz POST "List-Unsubscribe=One-Click" na URL do List-Unsubscribe. */
	@org.springframework.web.bind.annotation.PostMapping("/descadastrar")
	ResponseEntity<Void> descadastrarUmClique(@RequestParam(required = false) String token) {
		return ResponseEntity.status(newsletter.unsubscribeByToken(token) ? 200 : 400).build();
	}

	record BlogPostRequest(String title, String body, BlogPostFormat format, Boolean notifySubscribers,
			java.util.List<String> mediaIds) {
	}

	record ScheduledBlogPostRequest(String title, String body, BlogPostFormat format, Boolean notifySubscribers,
			String scheduledAt) {
	}

	private static java.time.Instant instante(String valor) {
		if (valor == null || valor.isBlank()) {
			return null;
		}
		try {
			return java.time.Instant.parse(valor.trim());
		}
		catch (java.time.format.DateTimeParseException error) {
			throw new ApiException(400, "DATA_INVALIDA", "Data do agendamento inválida (use ISO 8601).");
		}
	}
}

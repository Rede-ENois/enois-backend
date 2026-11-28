package com.socialcoisa.replica;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Map;
import java.util.Set;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.shared.web.ErrorResponse;
import com.socialcoisa.rede.shared.web.SessionCookies;

@RestController
class ApiReplicaController {

	private static final int CORPO_MAXIMO = 1024 * 1024;
	private static final String CONVERSA = "/conversations/{conversationId:conversation_[A-Za-z0-9_.-]+}";
	private static final Set<Integer> STATUS_PUBLICOS = Set.of(200, 201, 202, 204, 400, 401, 403, 404, 409, 410, 413, 429);
	private static final int CORPO_SESSAO_MAXIMO = 16 * 1024;
	private final ClienteDados dados;

	ApiReplicaController(ClienteDados dados) {
		this.dados = dados;
	}

	@PostMapping(value = "/feed/posts", consumes = MediaType.APPLICATION_JSON_VALUE)
	ResponseEntity<?> publicar(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestHeader(value = "Idempotency-Key", required = false) String chave,
			@RequestHeader(value = "X-CSRF-Protection", required = false) String csrf,
			@CookieValue(value = SessionCookies.SESSION, required = false) String cookie,
			@CookieValue(value = SessionCookies.REFRESH, required = false) String refresh,
			HttpServletRequest requisicao) {
		if (csrfRecusado(token, cookie, refresh, csrf)) {
			return erroCsrf();
		}
		try {
			byte[] corpo = requisicao.getInputStream().readNBytes(CORPO_MAXIMO + 1);
			if (corpo.length > CORPO_MAXIMO) {
				return ResponseEntity.status(413).cacheControl(CacheControl.noStore())
					.body(new ErrorResponse("PAYLOAD_TOO_LARGE", "Publicação excede o limite de tamanho.", Instant.now()));
			}
			return respostaPublica(dados.publicar(corpo, StringUtils.hasText(token) ? token : cookie, chave));
		} catch (InterruptedException falha) {
			Thread.currentThread().interrupt();
		} catch (IOException | IllegalArgumentException ignored) {
			// A fronteira é indisponível quando o agente perde a atribuição.
		}
		return indisponivel();
	}

	@PostMapping({"/auth/login", "/auth/refresh", "/auth/logout", "/auth/2fa/verify",
		"/auth/signup", "/auth/email/verify", "/auth/email/resend"})
	ResponseEntity<?> operarSessao(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestHeader(value = "Idempotency-Key", required = false) String chave,
			@RequestHeader(value = "X-CSRF-Protection", required = false) String csrf,
			@RequestHeader(value = "X-Device-Fingerprint", required = false) String dispositivo,
			@RequestHeader(value = "X-Enois-Client-IP", required = false) String ip,
			@RequestHeader(value = "X-Enois-Ingress-Proof", required = false) String prova,
			@CookieValue(value = SessionCookies.SESSION, required = false) String cookie,
			@CookieValue(value = SessionCookies.REFRESH, required = false) String refresh,
			HttpServletRequest requisicao) {
		if (csrfRecusado(token, cookie, refresh, csrf)) {
			return erroCsrf();
		}
		try {
			byte[] corpo = requisicao.getInputStream().readNBytes(CORPO_SESSAO_MAXIMO + 1);
			if (corpo.length > CORPO_SESSAO_MAXIMO) {
				return ResponseEntity.status(413).cacheControl(CacheControl.noStore())
					.body(new ErrorResponse("PAYLOAD_TOO_LARGE", "Requisição de sessão excede o limite.", Instant.now()));
			}
			String caminho = requisicao.getServletPath();
			String operacao = caminho.startsWith("/auth/email/") ? caminho.substring("/auth/".length())
				: caminho.substring(caminho.lastIndexOf('/') + 1);
			return respostaPublica(dados.operarSessao(operacao, corpo, StringUtils.hasText(token) ? token : cookie,
				refresh, chave, dispositivo, ip, prova), true);
		} catch (InterruptedException falha) {
			Thread.currentThread().interrupt();
		} catch (IOException | IllegalArgumentException ignored) {
			// O ingresso e o serviço de dados precisam estar disponíveis para operar uma sessão.
		}
		return indisponivel();
	}

	@GetMapping({"/auth/config", "/auth/signup-challenge"})
	ResponseEntity<?> consultarCadastro(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestHeader(value = "X-Device-Fingerprint", required = false) String dispositivo,
			@RequestHeader(value = "X-Enois-Client-IP", required = false) String ip,
			@RequestHeader(value = "X-Enois-Ingress-Proof", required = false) String prova,
			@CookieValue(value = SessionCookies.SESSION, required = false) String cookie,
			HttpServletRequest requisicao) {
		try {
			String operacao = requisicao.getServletPath().substring("/auth/".length());
			return respostaPublica(dados.consultarNavegador(operacao, StringUtils.hasText(token) ? token : cookie,
				dispositivo, ip, prova));
		} catch (InterruptedException falha) {
			Thread.currentThread().interrupt();
		} catch (IOException | IllegalArgumentException ignored) {
			// A configuração e o desafio dependem da autoridade de dados.
		}
		return indisponivel();
	}

	@GetMapping("/feed/posts/{postId}")
	ResponseEntity<?> post(@PathVariable String postId,
			@RequestHeader(value = "X-Session-Token", required = false) String token,
			@CookieValue(value = SessionCookies.SESSION, required = false) String cookie) {
		try {
			var resposta = dados.post(postId, StringUtils.hasText(token) ? token : cookie);
			return respostaPublica(resposta);
		} catch (InterruptedException failure) {
			Thread.currentThread().interrupt();
		} catch (IOException | IllegalArgumentException ignored) {
			// Erros da fronteira de dados têm a mesma resposta pública que falta de atribuição.
		}
		return indisponivel();
	}

	@GetMapping("/auth/me")
	ResponseEntity<?> sessao(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@CookieValue(value = SessionCookies.SESSION, required = false) String cookie) {
		try {
			return respostaPublica(dados.sessao(StringUtils.hasText(token) ? token : cookie));
		} catch (InterruptedException failure) {
			Thread.currentThread().interrupt();
		} catch (IOException | IllegalArgumentException ignored) {
			// Um erro na autenticação do workload é indisponibilidade dos dados para o usuário.
		}
		return indisponivel();
	}

	@GetMapping({"/feed", "/notifications", "/notifications/unread-summary", "/conversations",
		"/conversations/archived", "/conversations/search", "/conversations/unread-count", CONVERSA, CONVERSA + "/messages"})
	ResponseEntity<?> consultarColecao(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@CookieValue(value = SessionCookies.SESSION, required = false) String cookie,
			HttpServletRequest requisicao) {
		try {
			return respostaPublica(dados.consultarColecao(requisicao.getServletPath(), requisicao.getQueryString(),
				StringUtils.hasText(token) ? token : cookie));
		} catch (InterruptedException falha) {
			Thread.currentThread().interrupt();
		} catch (IOException | IllegalArgumentException ignored) {
			// A sessão e a leitura da coleção pertencem à autoridade de dados.
		}
		return indisponivel();
	}

	@PostMapping({"/notifications/{notificationId}/read", "/notifications/read-all"})
	ResponseEntity<?> lerNotificacao(@PathVariable(required = false) String notificationId,
			@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestHeader(value = "Idempotency-Key", required = false) String chave,
			@RequestHeader(value = "X-CSRF-Protection", required = false) String csrf,
			@CookieValue(value = SessionCookies.SESSION, required = false) String cookie,
			@CookieValue(value = SessionCookies.REFRESH, required = false) String refresh) {
		if (csrfRecusado(token, cookie, refresh, csrf)) {
			return erroCsrf();
		}
		try {
			return respostaPublica(dados.lerNotificacao(notificationId, StringUtils.hasText(token) ? token : cookie, chave));
		} catch (InterruptedException falha) {
			Thread.currentThread().interrupt();
		} catch (IOException | IllegalArgumentException ignored) {
			// A autoridade de dados verifica o destinatário e a chave de repetição.
		}
		return indisponivel();
	}

	@PostMapping({"/feed/seen", "/conversations/hide", "/conversations/unhide"})
	ResponseEntity<?> comandarColecao(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestHeader(value = "Idempotency-Key", required = false) String chave,
			@RequestHeader(value = "X-CSRF-Protection", required = false) String csrf,
			@CookieValue(value = SessionCookies.SESSION, required = false) String cookie,
			@CookieValue(value = SessionCookies.REFRESH, required = false) String refresh,
			HttpServletRequest requisicao) {
		if (csrfRecusado(token, cookie, refresh, csrf)) {
			return erroCsrf();
		}
		try {
			String caminho = requisicao.getServletPath();
			boolean marcador = caminho.equals("/feed/seen");
			int limite = marcador ? CORPO_SESSAO_MAXIMO : CORPO_MAXIMO;
			byte[] corpo = requisicao.getInputStream().readNBytes(limite + 1);
			if (corpo.length > limite) {
				String mensagem = marcador ? "Marcador do feed excede o limite de tamanho." : "Comando excede o limite de tamanho.";
				return ResponseEntity.status(413).cacheControl(CacheControl.noStore())
					.body(new ErrorResponse("PAYLOAD_TOO_LARGE", mensagem, Instant.now()));
			}
			return respostaPublica(dados.comandarColecao(caminho, corpo, StringUtils.hasText(token) ? token : cookie, chave));
		} catch (InterruptedException falha) {
			Thread.currentThread().interrupt();
		} catch (IOException | IllegalArgumentException ignorada) {
			// O comando depende da autoridade de dados.
		}
		return indisponivel();
	}

	private static ResponseEntity<?> respostaPublica(HttpResponse<byte[]> resposta) {
		return respostaPublica(resposta, false);
	}

	private static ResponseEntity<?> respostaPublica(HttpResponse<byte[]> resposta, boolean sessao) {
		int codigo = resposta.statusCode();
		if (STATUS_PUBLICOS.contains(codigo)
				&& resposta.headers().firstValue("X-Enois-Data-Protocol").filter("1"::equals).isPresent()) {
			var publica = ResponseEntity.status(codigo).cacheControl(CacheControl.noStore());
			resposta.headers().firstValue(HttpHeaders.RETRY_AFTER)
				.ifPresent(valor -> publica.header(HttpHeaders.RETRY_AFTER, valor));
			if (sessao) {
				resposta.headers().allValues(HttpHeaders.SET_COOKIE)
					.forEach(valor -> publica.header(HttpHeaders.SET_COOKIE, valor));
			}
			return codigo == 204 ? publica.build() : publica.contentType(MediaType.APPLICATION_JSON).body(resposta.body());
		}
		return indisponivel();
	}

	private static boolean csrfRecusado(String token, String cookie, String refresh, String csrf) {
		return !StringUtils.hasText(token) && (StringUtils.hasText(cookie) || StringUtils.hasText(refresh))
			&& !"1".equals(csrf);
	}

	private static ResponseEntity<?> erroCsrf() {
		return ResponseEntity.status(403).cacheControl(CacheControl.noStore()).body(Map.of(
			"code", "CSRF_REQUIRED", "message", "Requisicao recusada. Recarregue a pagina e tente de novo."));
	}

	private static ResponseEntity<ErrorResponse> indisponivel() {
		return ResponseEntity.status(503).cacheControl(CacheControl.noStore())
			.body(new ErrorResponse("DATA_UNAVAILABLE", "Serviço de dados indisponível.", Instant.now()));
	}
}

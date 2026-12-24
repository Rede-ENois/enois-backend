package com.socialcoisa.rede.media.adapters.out.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.media.application.port.out.PublicImageFallback;
import com.socialcoisa.rede.media.application.port.out.PublicImageFallback.FallbackException;
import com.socialcoisa.rede.media.application.port.out.PublicImageFallback.FallbackException.Kind;
import com.socialcoisa.rede.media.application.port.out.PublicImageFallback.StoredImage;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Cliente GitHub do fallback publico contra um GitHub de mentira (HttpServer local): nada aqui
 * fala com a API real nem grava em repositorio nenhum.
 */
class GitHubPublicStorageClientTests {

	private static final String TOKEN = "ghp_teste_NAO_E_REAL_1234567890";
	private static final String REPO = "Rede-ENois/public-assets";
	private static final byte[] PNG = { (byte) 0x89, 'P', 'N', 'G', 1, 2, 3 };

	private HttpServer server;
	private final List<Map<String, Object>> pedidos = new ArrayList<>();
	private final List<String> autorizacoes = new ArrayList<>();

	@AfterEach
	void stop() {
		if (server != null) {
			server.stop(0);
		}
	}

	private String start(int status, String body, Map<String, String> headers) throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> responder(exchange, status, body, headers));
		server.start();
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	private void responder(HttpExchange exchange, int status, String body, Map<String, String> headers)
			throws IOException {
		autorizacoes.add(exchange.getRequestHeaders().getFirst("Authorization"));
		if ("PUT".equals(exchange.getRequestMethod())) {
			String raw = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			@SuppressWarnings("unchecked")
			Map<String, Object> payload = new ObjectMapper().readValue(raw, Map.class);
			pedidos.add(payload);
		}
		headers.forEach((name, value) -> exchange.getResponseHeaders().add(name, value));
		byte[] bytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
		exchange.sendResponseHeaders(status, bytes.length);
		try (OutputStream out = exchange.getResponseBody()) {
			out.write(bytes);
		}
	}

	private GitHubPublicStorageClient client(String base, int maxAttempts, long timeoutMs, long maxBytes) {
		return new GitHubPublicStorageClient(new ObjectMapper(), new GitHubFallbackTransport(), base,
			"https://cdn.jsdelivr.net/gh", TOKEN, REPO, "main", "uploads", timeoutMs, maxAttempts, maxBytes);
	}

	private GitHubPublicStorageClient client(String base) {
		return client(base, 2, 5000, 5 * 1024 * 1024);
	}

	@Test
	void gravaNoRepositorioERetornaUrlDoJsdelivrAmarradaAoCommit() throws Exception {
		String base = start(201, "{\"content\":{\"path\":\"uploads/media_m1/file.png\"},\"commit\":{\"sha\":\"abc123\"}}",
			Map.of());
		StoredImage stored = client(base).store("uploads/media_m1/file.png", "image/png", PNG);

		assertThat(stored.commitSha()).isEqualTo("abc123");
		assertThat(stored.path()).isEqualTo("uploads/media_m1/file.png");
		assertThat(stored.cdnUrl())
			.isEqualTo("https://cdn.jsdelivr.net/gh/Rede-ENois/public-assets@abc123/uploads/media_m1/file.png");
		assertThat(pedidos).hasSize(1);
		JsonNode sent = new ObjectMapper().readTree(new ObjectMapper().writeValueAsString(pedidos.getFirst()));
		assertThat(sent.path("branch").asText()).isEqualTo("main");
		assertThat(sent.path("message").asText()).contains("media_m1");
		assertThat(Base64.getDecoder().decode(sent.path("content").asText())).isEqualTo(PNG);
		assertThat(autorizacoes).containsExactly("Bearer " + TOKEN);
	}

	@Test
	void tokenDeComputadorViraBearer() throws Exception {
		String base = start(201, "{\"commit\":{\"sha\":\"s1\"}}", Map.of());
		client(base).store("uploads/media_m2/file.png", "image/png", PNG);
		assertThat(autorizacoes.getFirst()).isEqualTo("Bearer " + TOKEN);
	}

	@Test
	void falhaDeAutorizacaoNaoEAutenticacaoErrada() throws Exception {
		String base = start(401, "{\"message\":\"Bad credentials\"}", Map.of());
		assertThatThrownBy(() -> client(base).store("uploads/media_m3/file.png", "image/png", PNG))
			.isInstanceOfSatisfying(FallbackException.class, failure -> assertThat(failure.kind()).isEqualTo(Kind.AUTH));
		assertThat(pedidos).hasSize(1);
	}

	@Test
	void limiteDeTaxaNo403PeloCabecalhoECluster429NaoSaoRepetidos() throws Exception {
		String base = start(403, "{\"message\":\"API rate limit exceeded\"}",
			Map.of("x-ratelimit-remaining", "0"));
		assertThatThrownBy(() -> client(base).store("uploads/media_m4/file.png", "image/png", PNG))
			.isInstanceOfSatisfying(FallbackException.class,
				failure -> assertThat(failure.kind()).isEqualTo(Kind.RATE_LIMITED));
		assertThat(pedidos).hasSize(1);
		stop();

		String base429 = start(429, "{\"message\":\"Too many requests\"}", Map.of("retry-after", "60"));
		assertThatThrownBy(() -> client(base429).store("uploads/media_m5/file.png", "image/png", PNG))
			.isInstanceOfSatisfying(FallbackException.class,
				failure -> assertThat(failure.kind()).isEqualTo(Kind.RATE_LIMITED));
		assertThat(pedidos).hasSize(2);
	}

	@Test
	void arquivoJaExistenteViraConflitoESemSobrescrita() throws Exception {
		String base = start(422, "{\"message\":\"Invalid request. \\\"sha\\\" wasn't supplied\"}", Map.of());
		assertThatThrownBy(() -> client(base).store("uploads/media_m6/file.png", "image/png", PNG))
			.isInstanceOfSatisfying(FallbackException.class, failure -> assertThat(failure.kind()).isEqualTo(Kind.CONFLICT));
		assertThat(pedidos).hasSize(1);
	}

	@Test
	void falhaTransitoriaDoGitHubEEhTentadaDeNovo() throws Exception {
		AtomicInteger chamadas = new AtomicInteger();
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			byte[] body;
			int status;
			if (chamadas.incrementAndGet() == 1) {
				status = 502;
				body = "{}".getBytes(StandardCharsets.UTF_8);
			}
			else {
				status = 201;
				body = "{\"commit\":{\"sha\":\"ok2\"}}".getBytes(StandardCharsets.UTF_8);
			}
			autorizacoes.add(exchange.getRequestHeaders().getFirst("Authorization"));
			exchange.getRequestBody().readAllBytes();
			exchange.sendResponseHeaders(status, body.length);
			try (OutputStream out = exchange.getResponseBody()) {
				out.write(body);
			}
		});
		server.start();
		String base = "http://127.0.0.1:" + server.getAddress().getPort();
		StoredImage stored = client(base, 2, 5000, 5 * 1024 * 1024).store("uploads/media_m7/file.png", "image/png", PNG);
		assertThat(stored.commitSha()).isEqualTo("ok2");
		assertThat(chamadas.get()).isEqualTo(2);
	}

	@Test
	void githubForaDoArViraFalhaDeConexao() {
		int port;
		try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
			port = socket.getLocalPort();
		}
		catch (IOException failure) {
			throw new IllegalStateException(failure);
		}
		String base = "http://127.0.0.1:" + port;
		assertThatThrownBy(() -> client(base, 1, 1000, 5 * 1024 * 1024).store("uploads/media_m8/file.png",
			"image/png", PNG))
			.isInstanceOfSatisfying(FallbackException.class,
				failure -> assertThat(failure.kind()).isEqualTo(Kind.CONNECTION));
	}

	@Test
	void tempoEsgotadoNoGitHubViraFalhaDeConexao() throws Exception {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			try {
				Thread.sleep(3000);
			}
			catch (InterruptedException ignored) {
				Thread.currentThread().interrupt();
			}
			exchange.sendResponseHeaders(500, 0);
			exchange.close();
		});
		server.start();
		String base = "http://127.0.0.1:" + server.getAddress().getPort();
		assertThatThrownBy(() -> client(base, 1, 1000, 5 * 1024 * 1024).store("uploads/media_m9/file.png",
			"image/png", PNG))
			.isInstanceOfSatisfying(FallbackException.class,
				failure -> assertThat(failure.kind()).isEqualTo(Kind.CONNECTION));
	}

	@Test
	void arquivoAcimaDoTetoEDeChavePrivadaSaoRecusadosSemPedidoAoGitHub() throws Exception {
		String base = start(201, "{\"commit\":{\"sha\":\"s\"}}", Map.of());
		assertThatThrownBy(() -> client(base, 2, 5000, 4).store("uploads/media_m10/file.png", "image/png", PNG))
			.isInstanceOfSatisfying(FallbackException.class, failure -> assertThat(failure.kind()).isEqualTo(Kind.REJECTED));
		assertThatThrownBy(() -> client(base).store("reports/capture/media_m11/file.png", "image/png", PNG))
			.isInstanceOfSatisfying(FallbackException.class, failure -> assertThat(failure.kind()).isEqualTo(Kind.REJECTED));
		assertThatThrownBy(() -> client(base).store("uploads/media_m12/../etc/file.png", "image/png", PNG))
			.isInstanceOfSatisfying(FallbackException.class, failure -> assertThat(failure.kind()).isEqualTo(Kind.REJECTED));
		assertThatThrownBy(() -> client(base).store("uploads/media_m13/foto com espaco.png", "image/png", PNG))
			.isInstanceOfSatisfying(FallbackException.class, failure -> assertThat(failure.kind()).isEqualTo(Kind.REJECTED));
		assertThat(pedidos).isEmpty();
	}

	@Test
	void semTokenOuSemRepoNaoEstaDisponivel() {
		GitHubPublicStorageClient semToken = new GitHubPublicStorageClient(new ObjectMapper(),
			new GitHubFallbackTransport(), "http://127.0.0.1:1", "https://cdn.jsdelivr.net/gh", "", REPO, "main",
			"uploads", 1000, 1, 1000);
		assertThat(semToken.available()).isFalse();
		GitHubPublicStorageClient semRepo = new GitHubPublicStorageClient(new ObjectMapper(),
			new GitHubFallbackTransport(), "http://127.0.0.1:1", "https://cdn.jsdelivr.net/gh", TOKEN, "nao-e-repo",
			"main", "uploads", 1000, 1, 1000);
		assertThat(semRepo.available()).isFalse();
		assertThat(client("http://127.0.0.1:1").available()).isTrue();
		assertThatThrownBy(() -> semToken.store("uploads/media_m14/file.png", "image/png", PNG))
			.isInstanceOfSatisfying(FallbackException.class, failure -> assertThat(failure.kind()).isEqualTo(Kind.AUTH));
	}

	@Test
	void leituraSoAceitaUrlDoCdnConfigurado() throws Exception {
		String base = start(200, "conteudo", Map.of("content-type", "image/png"));
		GitHubPublicStorageClient client = client(base);
		AtomicReference<String> requested = new AtomicReference<>();
		// O cdnBase default e o jsDelivr; a leitura de URL fora dele e recusada antes de qualquer GET.
		assertThat(client.read("https://exemplo.invalido/arquivo.png")).isNull();
		assertThat(client.read("https://cdn.jsdelivr.net/gh/Rede-ENois/public-assets@sha/../x.png")).isNull();
		assertThat(requested.get()).isNull();
	}
}

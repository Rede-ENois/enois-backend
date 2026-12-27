package com.socialcoisa.rede.releasenotes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * O passo "Publicar Novidades" do deploy de produção roda depois do health check e não pode
 * derrubar o deploy.
 *
 * <p>Antes, a chamada ia sem {@code X-Client-Origin} e batia no portão de origem do backend
 * ({@code 403 ORIGIN_REQUIRED}); o {@code curl -sf} escondia o corpo, o Python recebia vazio e
 * imprimia um traceback de JSON, logo engolido pelo {@code || true}. O resultado era anunciado
 * como "Estreia" mesmo quando nada tinha a ver com primeiro deploy, e o POST também não levaria
 * a origem para chegar ao controller. Além disso, um JSON 200 inválido ou uma falha na API do
 * GitHub viravam traceback/erro de passo em vez de aviso.
 *
 * <p>O teste extrai o bloco {@code run} real do workflow e o executa contra servidores HTTP
 * locais que imitam o portão de origem, o controller interno e a API do GitHub — a prova é sobre
 * o texto que o GitHub Actions roda, não sobre uma cópia.
 */
@Tag("critico")
class ReleaseNoteDeployWorkflowTests {

	private static final Path WORKFLOW = Path.of(".github/workflows/build-and-push.yml");
	private static final String STEP_NAME = "📣 Publicar \"Novidades\" do deploy";
	private static final String REPO = "Rede-ENois/enois-backend";
	private static final String REPO_PATH = "/repos/" + REPO;
	private static final String HEAD_SHA = "9".repeat(40);
	private static final String BASE_SHA = "1".repeat(40);
	private static final String PARENT_SHA = "a".repeat(40);
	private static final String TOKEN = "token-deploy-de-teste";
	private static final String ORIGIN = "https://enois.ia.br";
	private static final String GITHUB_TOKEN = "token-github-de-teste";

	@Test
	void deployNormalEnviaOrigemETokenECriaOsItensFeatFix() throws Exception {
		try (Backend backend = new Backend(); GitHub github = new GitHub()) {
			String saida = runStep(backend.baseUrl(), github.baseUrl(), TOKEN, HEAD_SHA);

			assertThat(saida).doesNotContain("Traceback").doesNotContain("JSONDecodeError")
				.doesNotContain("Estreia").doesNotContain("::warning::")
				.contains("Changelog " + BASE_SHA.substring(0, 7) + ".." + HEAD_SHA.substring(0, 7))
				.contains("Publicando 2 novidade(s)")
				.contains("Novidades publicadas");

			assertThat(backend.requests).hasSize(2);
			BackendReq get = backend.requests.get(0);
			assertThat(get.method()).isEqualTo("GET");
			assertThat(get.path()).isEqualTo("/api/internal/novidades-deploy/ultimo");
			assertThat(get.origin()).isEqualTo(ORIGIN);
			assertThat(get.token()).isEqualTo(TOKEN);

			BackendReq post = backend.requests.get(1);
			assertThat(post.method()).isEqualTo("POST");
			assertThat(post.path()).isEqualTo("/api/internal/novidades-deploy");
			assertThat(post.origin()).isEqualTo(ORIGIN);
			assertThat(post.token()).isEqualTo(TOKEN);
			assertThat(post.body()).contains("\"commitSha\": \"" + HEAD_SHA + "\"")
				.contains("Novidade: enquetes no feed (feed)")
				.contains("Correcao: corrige feed (blog)")
				.doesNotContain("limpeza");

			assertThat(github.requests).hasSize(1);
			GitHubReq compare = github.requests.get(0);
			assertThat(compare.path()).isEqualTo(REPO_PATH + "/compare/" + BASE_SHA + "..." + HEAD_SHA);
			assertThat(compare.authorization()).isEqualTo("Bearer " + GITHUB_TOKEN);
		}
	}

	@Test
	void consultaFinalRecusada403ViraAvisoClaroSemTracebackNemEstreia() throws Exception {
		try (Backend backend = new Backend(); GitHub github = new GitHub()) {
			backend.getStatus = 403;
			backend.getBody = "{\"code\":\"ORIGIN_REQUIRED\",\"message\":\"sem origem\"}";
			String saida = runStep(backend.baseUrl(), github.baseUrl(), TOKEN, HEAD_SHA);

			assertThat(saida).doesNotContain("Traceback").doesNotContain("JSONDecodeError")
				.doesNotContain("Estreia").contains("HTTP 403").contains("origem");
			assertThat(backend.requests).hasSize(1);
			assertThat(github.requests).isEmpty();
		}
	}

	@Test
	void tokenRecusado401ViraAvisoClaroSemTracebackNemEstreia() throws Exception {
		try (Backend backend = new Backend(); GitHub github = new GitHub()) {
			backend.getStatus = 401;
			backend.getBody = "{\"code\":\"INVALID_DEPLOY_TOKEN\",\"message\":\"invalido\"}";
			String saida = runStep(backend.baseUrl(), github.baseUrl(), TOKEN, HEAD_SHA);

			assertThat(saida).doesNotContain("Traceback").doesNotContain("JSONDecodeError")
				.doesNotContain("Estreia").contains("HTTP 401").contains("token");
			assertThat(backend.requests).hasSize(1);
			assertThat(github.requests).isEmpty();
		}
	}

	@Test
	void rotaDesligada503ViraAvisoClaroSemTracebackNemEstreia() throws Exception {
		try (Backend backend = new Backend(); GitHub github = new GitHub()) {
			backend.getStatus = 503;
			backend.getBody = "{\"code\":\"DEPLOY_PUBLISH_NOT_CONFIGURED\"}";
			String saida = runStep(backend.baseUrl(), github.baseUrl(), TOKEN, HEAD_SHA);

			assertThat(saida).doesNotContain("Traceback").doesNotContain("JSONDecodeError")
				.doesNotContain("Estreia").contains("HTTP 503").contains("desligada");
			assertThat(backend.requests).hasSize(1);
			assertThat(github.requests).isEmpty();
		}
	}

	@Test
	void apiInalcancavelViraAvisoDeRedeSemTracebackNemEstreia() throws Exception {
		String saida = runStep("http://127.0.0.1:1/api", "http://127.0.0.1:1", TOKEN, HEAD_SHA);

		assertThat(saida).doesNotContain("Traceback").doesNotContain("JSONDecodeError")
			.doesNotContain("Estreia").contains("rede/timeout");
	}

	@Test
	void resposta200VaziaOuForaDoJsonNaoViraEstreiaNemTraceback() throws Exception {
		try (Backend backend = new Backend(); GitHub github = new GitHub()) {
			for (String body : List.of("", "<html>erro</html>", "{\"outro\":1}", "{\"commitSha\":12}")) {
				backend.getBody = body;
				String saida = runStep(backend.baseUrl(), github.baseUrl(), TOKEN, HEAD_SHA);

				assertThat(saida).as("corpo=%s", body).doesNotContain("Traceback")
					.doesNotContain("JSONDecodeError").doesNotContain("Estreia")
					.contains("JSON valido");
			}
			assertThat(backend.requests).allMatch(r -> r.method().equals("GET"));
			assertThat(github.requests).isEmpty();
		}
	}

	@Test
	void primeiroDeploySemShaUsaOCommitPaiEPublica() throws Exception {
		try (Backend backend = new Backend(); GitHub github = new GitHub()) {
			backend.getBody = "{\"commitSha\":null}";
			String saida = runStep(backend.baseUrl(), github.baseUrl(), TOKEN, HEAD_SHA);

			assertThat(saida).doesNotContain("Traceback").doesNotContain("JSONDecodeError")
				.contains("Estreia").contains("base inicial = " + PARENT_SHA.substring(0, 7))
				.contains("Novidades publicadas");

			assertThat(github.requests).hasSize(2);
			assertThat(github.requests.get(0).path()).isEqualTo(REPO_PATH + "/commits/" + HEAD_SHA);
			assertThat(github.requests.get(1).path())
				.isEqualTo(REPO_PATH + "/compare/" + PARENT_SHA + "..." + HEAD_SHA);

			List<BackendReq> posts = backend.requests.stream().filter(r -> r.method().equals("POST")).toList();
			assertThat(posts).hasSize(1);
			assertThat(posts.get(0).origin()).isEqualTo(ORIGIN);
			assertThat(posts.get(0).token()).isEqualTo(TOKEN);
			assertThat(posts.get(0).body()).contains("\"commitSha\": \"" + HEAD_SHA + "\"")
				.contains("Novidade: enquetes no feed (feed)");
		}
	}

	@Test
	void estreiaSemCommitPaiAvisaENaoPublica() throws Exception {
		try (Backend backend = new Backend(); GitHub github = new GitHub()) {
			backend.getBody = "{\"commitSha\":null}";
			github.commitBody = "{\"sha\":\"" + HEAD_SHA + "\",\"parents\":[]}";
			String saida = runStep(backend.baseUrl(), github.baseUrl(), TOKEN, HEAD_SHA);

			assertThat(saida).doesNotContain("Traceback").doesNotContain("JSONDecodeError")
				.contains("Estreia").contains("nao foi possivel determinar o commit pai");
			assertThat(github.requests).hasSize(1);
			assertThat(github.requests.get(0).path()).isEqualTo(REPO_PATH + "/commits/" + HEAD_SHA);
			assertThat(backend.requests).noneMatch(r -> r.method().equals("POST"));
		}
	}

	@Test
	void falhaNoGithubDuranteAEstreiaNaoDerrubaNemPublica() throws Exception {
		try (Backend backend = new Backend(); GitHub github = new GitHub()) {
			backend.getBody = "{\"commitSha\":null}";
			github.commitStatus = 500;
			github.commitBody = "{\"message\":\"erro\"}";
			String saida = runStep(backend.baseUrl(), github.baseUrl(), TOKEN, HEAD_SHA);

			assertThat(saida).doesNotContain("Traceback").doesNotContain("JSONDecodeError")
				.contains("Estreia").contains("nao foi possivel determinar o commit pai");
			assertThat(backend.requests).noneMatch(r -> r.method().equals("POST"));
		}
	}

	@Test
	void deployDoMesmoShaEncerraSemChamarOGithub() throws Exception {
		try (Backend backend = new Backend(); GitHub github = new GitHub()) {
			backend.getBody = "{\"commitSha\":\"" + HEAD_SHA + "\"}";
			String saida = runStep(backend.baseUrl(), github.baseUrl(), TOKEN, HEAD_SHA);

			assertThat(saida).doesNotContain("Traceback").doesNotContain("JSONDecodeError")
				.doesNotContain("Estreia").contains("ja e a ultima versao publicada");
			assertThat(github.requests).isEmpty();
			assertThat(backend.requests).hasSize(1);
		}
	}

	@Test
	void tokenNaoConfiguradoAvisaSemTentarAChamada() throws Exception {
		String saida = runStep("http://127.0.0.1:1/api", "http://127.0.0.1:1", "", HEAD_SHA);

		assertThat(saida).doesNotContain("Traceback").doesNotContain("Estreia")
			.contains("nao configurado");
	}

	@Test
	void post409DeReexecucaoNaoEFalha() throws Exception {
		try (Backend backend = new Backend(); GitHub github = new GitHub()) {
			backend.postStatus = 409;
			backend.postBody = "{\"code\":\"DEPLOY_ALREADY_PUBLISHED\"}";
			String saida = runStep(backend.baseUrl(), github.baseUrl(), TOKEN, HEAD_SHA);

			assertThat(saida).doesNotContain("Traceback").doesNotContain("JSONDecodeError")
				.contains("409").contains("nada reaberto");
			assertThat(backend.requests).hasSize(2);
			BackendReq post = backend.requests.get(1);
			assertThat(post.origin()).isEqualTo(ORIGIN);
			assertThat(post.token()).isEqualTo(TOKEN);
		}
	}

	@Test
	void postRecusado403ViraAvisoComOrigemSemTraceback() throws Exception {
		try (Backend backend = new Backend(); GitHub github = new GitHub()) {
			backend.postStatus = 403;
			backend.postBody = "{\"code\":\"ORIGIN_REQUIRED\"}";
			String saida = runStep(backend.baseUrl(), github.baseUrl(), TOKEN, HEAD_SHA);

			assertThat(saida).doesNotContain("Traceback").doesNotContain("JSONDecodeError")
				.contains("HTTP 403").contains("origem");
			assertThat(backend.requests).hasSize(2);
			assertThat(backend.requests.get(1).origin()).isEqualTo(ORIGIN);
		}
	}

	@Test
	void falhaNaComparacaoDoGithubViraAvisoSemTracebackNemPost() throws Exception {
		try (Backend backend = new Backend(); GitHub github = new GitHub()) {
			github.compareStatus = 500;
			github.compareBody = "{\"message\":\"erro\"}";
			String saida = runStep(backend.baseUrl(), github.baseUrl(), TOKEN, HEAD_SHA);

			assertThat(saida).doesNotContain("Traceback").doesNotContain("JSONDecodeError")
				.contains("Nao foi possivel montar o changelog");
			assertThat(backend.requests).hasSize(1);
			assertThat(github.requests).hasSize(1);
		}
	}

	@Test
	void semFeatFixNaoPublica() throws Exception {
		try (Backend backend = new Backend(); GitHub github = new GitHub()) {
			github.compareBody = "{\"commits\":[{\"commit\":{\"message\":\"chore: limpeza\"}}]}";
			String saida = runStep(backend.baseUrl(), github.baseUrl(), TOKEN, HEAD_SHA);

			assertThat(saida).doesNotContain("Traceback").doesNotContain("JSONDecodeError")
				.contains("Nenhum commit feat/fix");
			assertThat(backend.requests).hasSize(1);
		}
	}

	private static String runStep(String apiBase, String githubApiBase, String deployToken, String headSha)
			throws Exception {
		Path temp = Files.createTempDirectory("novidades-step-");
		try {
			Path script = temp.resolve("step.sh");
			Files.writeString(script, extractPublishStep(), StandardCharsets.UTF_8);

			ProcessBuilder builder = new ProcessBuilder("bash", script.toString()).redirectErrorStream(true);
			Map<String, String> env = builder.environment();
			env.put("DEPLOY_TOKEN", deployToken);
			env.put("HEAD_SHA", headSha);
			env.put("GITHUB_TOKEN", GITHUB_TOKEN);
			env.put("REPO", REPO);
			env.put("API_BASE", apiBase);
			env.put("GITHUB_API_URL", githubApiBase);

			Process process = builder.start();
			if (!process.waitFor(30, TimeUnit.SECONDS)) {
				process.destroyForcibly();
				fail("o passo de novidades nao terminou em 30s");
			}
			String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
			assertThat(process.exitValue()).as("o passo de novidades nunca derruba o deploy; saida:\n%s", output)
				.isZero();
			return output;
		}
		finally {
			deleteRecursively(temp);
		}
	}

	private static void deleteRecursively(Path root) throws IOException {
		if (!Files.exists(root)) {
			return;
		}
		try (var paths = Files.walk(root)) {
			for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
				Files.deleteIfExists(path);
			}
		}
	}

	/** Copia o `run: |` do passo no workflow, removendo a indentação YAML comum. */
	private static String extractPublishStep() throws IOException {
		List<String> lines = Files.readAllLines(WORKFLOW, StandardCharsets.UTF_8);
		int nameLine = -1;
		for (int i = 0; i < lines.size(); i++) {
			if (lines.get(i).startsWith("      - ") && lines.get(i).contains("name: " + STEP_NAME)) {
				nameLine = i;
				break;
			}
		}
		assertThat(nameLine).as("passo %s no workflow", STEP_NAME).isGreaterThanOrEqualTo(0);
		int runLine = -1;
		for (int i = nameLine + 1; i < lines.size(); i++) {
			String line = lines.get(i);
			if (line.startsWith("      - ")) {
				break;
			}
			if (line.matches("^\\s+run: \\|\\s*$")) {
				runLine = i;
				break;
			}
		}
		assertThat(runLine).as("bloco run do passo").isGreaterThan(nameLine);
		String runIndent = lines.get(runLine).substring(0, lines.get(runLine).indexOf("run:"));
		String blockIndent = runIndent + "  ";
		StringBuilder script = new StringBuilder();
		for (int i = runLine + 1; i < lines.size(); i++) {
			String line = lines.get(i);
			if (line.isBlank()) {
				script.append('\n');
				continue;
			}
			if (!line.startsWith(blockIndent)) {
				break;
			}
			script.append(line.substring(blockIndent.length())).append('\n');
		}
		return script.toString();
	}

	private record BackendReq(String method, String path, String origin, String token, String body) {
	}

	private record GitHubReq(String method, String path, String authorization) {
	}

	private static final class Backend implements AutoCloseable {
		final List<BackendReq> requests = new CopyOnWriteArrayList<>();
		volatile int getStatus = 200;
		volatile String getBody = "{\"commitSha\":\"" + BASE_SHA + "\"}";
		volatile int postStatus = 200;
		volatile String postBody = "{\"published\":true,\"publishedAt\":\"2026-12-27T00:00:00Z\"}";
		final HttpServer server;

		Backend() throws IOException {
			server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
			server.createContext("/", this::handle);
			server.start();
		}

		String baseUrl() {
			return "http://127.0.0.1:" + server.getAddress().getPort() + "/api";
		}

		private void handle(HttpExchange exchange) throws IOException {
			String method = exchange.getRequestMethod();
			String path = exchange.getRequestURI().getPath();
			String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			String origin = exchange.getRequestHeaders().getFirst("X-Client-Origin");
			String token = exchange.getRequestHeaders().getFirst("X-Deploy-Token");
			requests.add(new BackendReq(method, path, origin, token, body));
			if (!path.startsWith("/api/internal/novidades-deploy")) {
				send(exchange, 404, "{}");
				return;
			}
			// Imita o portao de origem e o controller de producao: sem origem valida a
			// requisicao morre em 403 antes de qualquer conferencia de token.
			if (!ORIGIN.equals(origin)) {
				send(exchange, 403, "{\"code\":\"ORIGIN_REQUIRED\"}");
				return;
			}
			if (!TOKEN.equals(token)) {
				send(exchange, 401, "{\"code\":\"INVALID_DEPLOY_TOKEN\"}");
				return;
			}
			if (method.equals("GET") && path.equals("/api/internal/novidades-deploy/ultimo")) {
				send(exchange, getStatus, getBody);
			}
			else if (method.equals("POST") && path.equals("/api/internal/novidades-deploy")) {
				send(exchange, postStatus, postBody);
			}
			else {
				send(exchange, 404, "{}");
			}
		}

		@Override
		public void close() {
			server.stop(0);
		}
	}

	private static final class GitHub implements AutoCloseable {
		final List<GitHubReq> requests = new CopyOnWriteArrayList<>();
		volatile int commitStatus = 200;
		volatile String commitBody = "{\"sha\":\"" + HEAD_SHA + "\",\"parents\":[{\"sha\":\"" + PARENT_SHA + "\"}]}";
		volatile int compareStatus = 200;
		volatile String compareBody = "{\"commits\":["
			+ "{\"commit\":{\"message\":\"feat(feed): enquetes no feed\\n\\ndetalhe\"}},"
			+ "{\"commit\":{\"message\":\"fix(blog): corrige feed\"}},"
			+ "{\"commit\":{\"message\":\"chore: limpeza\"}}" + "]}";
		final HttpServer server;

		GitHub() throws IOException {
			server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
			server.createContext("/", this::handle);
			server.start();
		}

		String baseUrl() {
			return "http://127.0.0.1:" + server.getAddress().getPort();
		}

		private void handle(HttpExchange exchange) throws IOException {
			String method = exchange.getRequestMethod();
			String path = exchange.getRequestURI().getPath();
			String authorization = exchange.getRequestHeaders().getFirst("Authorization");
			exchange.getRequestBody().readAllBytes();
			requests.add(new GitHubReq(method, path, authorization));
			if (path.startsWith(REPO_PATH + "/commits/")) {
				send(exchange, commitStatus, commitBody);
			}
			else if (path.startsWith(REPO_PATH + "/compare/")) {
				send(exchange, compareStatus, compareBody);
			}
			else {
				send(exchange, 404, "{\"message\":\"not found\"}");
			}
		}

		@Override
		public void close() {
			server.stop(0);
		}
	}

	private static void send(HttpExchange exchange, int status, String body) throws IOException {
		byte[] bytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", "application/json");
		if (bytes.length == 0) {
			exchange.sendResponseHeaders(status, -1);
			exchange.close();
			return;
		}
		exchange.sendResponseHeaders(status, bytes.length);
		try (OutputStream out = exchange.getResponseBody()) {
			out.write(bytes);
		}
	}
}

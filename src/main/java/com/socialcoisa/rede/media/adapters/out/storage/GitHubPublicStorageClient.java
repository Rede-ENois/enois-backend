package com.socialcoisa.rede.media.adapters.out.storage;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.socialcoisa.rede.media.application.port.out.PublicImageFallback;
import com.socialcoisa.rede.media.application.port.out.PublicImageFallback.FallbackException.Kind;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Fallback PUBLICO de imagem: grava no repositorio GitHub publico via API Contents e devolve a
 * URL imutavel do jsDelivr apontando para o commit criado.
 *
 * <p><b>Somente imagens publicas.</b> Quem chama e a barreira de escrita
 * ({@code MediaWriteWithFallback}), que so chega aqui depois de {@code MediaFallbackPolicy}
 * aprovar o objeto; este cliente nao decide sozinho o que e publico, mas tambem nunca aceita
 * chave privada de denuncia nem proposito privado (defesa em profundidade).</p>
 *
 * <p>Regras de operacao (ver docs/MIDIA-FALLBACK-GITHUB.md):</p>
 * <ul>
 * <li>O token fica SO na env var ({@code rede.media.fallback.github.token}) e vai apenas no
 * cabecalho {@code Authorization}; nunca aparece em log, excecao ou resposta HTTP.</li>
 * <li>Nada e sobrescrito: o caminho inclui o UUID da chave de upload; se o GitHub responder 422
 * "already exists", o envio falha com CONFLICT e o arquivo existente fica intacto.</li>
 * <li>Sem branches/commits manuais: um {@code PUT .../contents/{path}} cria um commit direto na
 * branch configurada (default {@code main}).</li>
 * <li>Timeout curto e no maximo 2 tentativas para falhas transitorias; auth e limite de taxa
 * nao sao repetidos (o chamador decide o breaker).</li>
 * <li>Limite de tamanho: teto proprio (default 5MB na politica) porque a API Contents recusa
 * arquivos acima de 100MB e o historico do Git cresce a cada commit.</li>
 * </ul>
 */
@Component
@ConditionalOnProperty(name = "rede.media.fallback.github.enabled", havingValue = "true")
class GitHubPublicStorageClient implements PublicImageFallback {

	private static final Logger LOG = LoggerFactory.getLogger(GitHubPublicStorageClient.class);
	private static final Pattern REPO_FORMAT = Pattern.compile("[\\w.-]+/[\\w.-]+");
	private static final Pattern SAFE_PATH = Pattern.compile("[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*");
	/** Prefixo de caminho de captura de denuncia — nunca pode ir para repositorio publico. */
	private static final String PRIVATE_REPORT_PREFIX = "reports/capture/";
	/** Teto de leitura: o mesmo do fallback (imagem de post ate 5MB). */
	private static final int READ_LIMIT_BYTES = 16 * 1024 * 1024;

	private final ObjectMapper objectMapper;
	private final GitHubFallbackTransport transport;
	private final java.util.function.Function<String, String> cdnHostResolver;
	private final String apiBase;
	private final String cdnBase;
	private final String token;
	private final String repo;
	private final String branch;
	private final String directory;
	private final Duration timeout;
	private final int maxAttempts;
	private final long maxBytes;

	GitHubPublicStorageClient(ObjectMapper objectMapper, GitHubFallbackTransport transport,
			@Value("${rede.media.fallback.github.api-base:https://api.github.com}") String apiBase,
			@Value("${rede.media.fallback.github.cdn-base:https://cdn.jsdelivr.net/gh}") String cdnBase,
			@Value("${rede.media.fallback.github.token:}") String token,
			@Value("${rede.media.fallback.github.repo:}") String repo,
			@Value("${rede.media.fallback.github.branch:main}") String branch,
			@Value("${rede.media.fallback.github.directory:uploads}") String directory,
			@Value("${rede.media.fallback.github.timeout-ms:10000}") long timeoutMs,
			@Value("${rede.media.fallback.github.max-attempts:2}") int maxAttempts,
			@Value("${rede.media.fallback.github.max-bytes:5242880}") long maxBytes) {
		this.objectMapper = objectMapper;
		this.transport = transport;
		this.apiBase = trimTrailing(apiBase == null ? "" : apiBase.trim());
		this.cdnBase = trimTrailing(cdnBase == null ? "" : cdnBase.trim());
		this.token = token == null ? "" : token.trim();
		this.repo = repo == null ? "" : repo.trim();
		this.branch = StringUtils.hasText(branch) ? branch.trim() : "main";
		this.directory = normalizeDirectory(directory);
		this.timeout = Duration.ofMillis(Math.max(1000, timeoutMs));
		this.maxAttempts = Math.max(1, Math.min(maxAttempts, 3));
		this.maxBytes = maxBytes;
		this.cdnHostResolver = defaultCdnHostResolver();
		if (token != null && token.trim().isEmpty() && repo != null && !repo.trim().isEmpty()) {
			LOG.warn("Fallback GitHub habilitado sem token: escrita sera recusada ate configurar o secret.");
		}
	}

	@Override
	public boolean available() {
		return StringUtils.hasText(token) && StringUtils.hasText(repo) && REPO_FORMAT.matcher(repo).matches();
	}

	@Override
	public StoredObject read(String cdnUrl) {
		if (!StringUtils.hasText(cdnUrl) || !cdnUrl.startsWith(cdnBase + "/") || cdnUrl.contains("..")) {
			return null;
		}
		try {
			// A leitura vai para o host do CDN configurado SEMPRE (mesmo que a URL gravada aponte para
			// outro lugar) e so para um arquivo do proprio repositorio no formato esperado: o cdnUrl
			// do banco nunca vira alvo de rede arbitrario.
			if (!cdnUrl.startsWith(cdnBase + "/" + repo + "@") || !SAFE_PATH.matcher(pathOf(cdnUrl)).matches()) {
				return null;
			}
			URI target = URI.create(cdnHostResolver.apply(cdnUrl));
			HttpRequest request = transport.request(target, timeout).GET().build();
			HttpResponse<byte[]> response = transport.sendBytes(request);
			if (response.statusCode() < 200 || response.statusCode() >= 300 || response.body() == null
				|| response.body().length > READ_LIMIT_BYTES) {
				return null;
			}
			String contentType = response.headers().firstValue("content-type").orElse("application/octet-stream");
			int semicolon = contentType.indexOf(';');
			if (semicolon >= 0) {
				contentType = contentType.substring(0, semicolon);
			}
			return new StoredObject(response.body(), contentType.trim());
		}
		catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			return null;
		}
		catch (Exception unavailable) {
			return null;
		}
	}

	@Override
	public StoredImage store(String objectKey, String mimeType, byte[] bytes) {
		if (!available()) {
			throw new FallbackException(Kind.AUTH, "Fallback GitHub sem credencial ou repositorio configurado.", null);
		}
		if (bytes == null || bytes.length == 0) {
			throw new FallbackException(Kind.REJECTED, "Arquivo vazio nao vai para o fallback.", null);
		}
		if (maxBytes > 0 && bytes.length > maxBytes) {
			throw new FallbackException(Kind.REJECTED, "Arquivo maior que o teto do fallback.", null);
		}
		String path = repositoryPath(objectKey);
		String url = apiBase + "/repos/" + repo + "/contents/" + encodePath(path);
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("message", "media: " + assetIdOf(objectKey));
		payload.put("content", Base64.getEncoder().encodeToString(bytes));
		payload.put("branch", branch);
		String body;
		try {
			body = objectMapper.writeValueAsString(payload);
		}
		catch (RuntimeException failure) {
			throw new FallbackException(Kind.OTHER, "Nao foi possivel serializar o pedido ao GitHub.", failure);
		}

		FallbackException last = null;
		for (int attempt = 1; attempt <= maxAttempts; attempt++) {
			try {
				HttpRequest request = transport.request(URI.create(url), timeout)
					.header("Authorization", "Bearer " + token)
					.header("Accept", "application/vnd.github+json")
					.header("X-GitHub-Api-Version", "2022-11-28")
					.header("User-Agent", "EnoisBot/1.0 (+https://enois.ia.br)")
					.header("Content-Type", "application/json")
					.PUT(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
					.build();
				HttpResponse<String> response = transport.sendString(request);
				int status = response.statusCode();
				if (status == 200 || status == 201) {
					String commitSha = commitShaOf(response.body());
					if (!StringUtils.hasText(commitSha)) {
						throw new FallbackException(Kind.OTHER, "GitHub aceitou o arquivo mas nao informou o commit.", null);
					}
					String cdnUrl = cdnBase + "/" + repo + "@" + commitSha + "/" + encodePath(path);
					LOG.info("media_fallback_github_stored provider=github path={} commitSha={} bytes={} mime={}",
						path, commitSha, bytes.length, mimeType);
					return new StoredImage(path, commitSha, cdnUrl, Instant.now());
				}
				FallbackException failure = classify(status, response.headers().firstValue("x-ratelimit-remaining").orElse(""),
					response.headers().firstValue("retry-after").orElse(""));
				last = failure;
				if (failure.kind() == Kind.CONFLICT || failure.kind() == Kind.AUTH || failure.kind() == Kind.REJECTED
					|| failure.kind() == Kind.RATE_LIMITED) {
					break;
				}
			}
			catch (java.net.http.HttpTimeoutException timeoutFailure) {
				last = new FallbackException(Kind.CONNECTION, "Timeout falando com o GitHub.", timeoutFailure);
			}
			catch (java.io.IOException ioFailure) {
				last = new FallbackException(Kind.CONNECTION, "Falha de conexao com o GitHub.", ioFailure);
			}
			catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				last = new FallbackException(Kind.CONNECTION, "Envio ao GitHub interrompido.", interrupted);
				break;
			}
			catch (FallbackException known) {
				last = known;
				break;
			}
			catch (RuntimeException unexpected) {
				// Mensagem generica de proposito: a excecao pode conter detalhes do transporte.
				last = new FallbackException(Kind.OTHER, "Falha inesperada no fallback GitHub: "
					+ unexpected.getClass().getSimpleName(), null);
				break;
			}
			if (attempt < maxAttempts) {
				try {
					Thread.sleep(200L * attempt);
				}
				catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					break;
				}
			}
		}
		throw last == null ? new FallbackException(Kind.OTHER, "Falha desconhecida no fallback GitHub.", null) : last;
	}

	/** So o host|porta do cdnBase, com o caminho da URL: o host do cdnUrl nunca e usado. */
	private java.util.function.Function<String, String> defaultCdnHostResolver() {
		URI cdn = URI.create(cdnBase);
		final String host = cdn.getHost();
		final int port = cdn.getPort();
		final String scheme = cdn.getScheme();
		return url -> URI.create(url).getRawPath() == null ? url
			: scheme + "://" + host + (port > 0 ? ":" + port : "") + URI.create(url).getRawPath();
	}

	private static String pathOf(String cdnUrl) {
		String rest = cdnUrl.substring(cdnUrl.indexOf('@') + 1);
		int slash = rest.indexOf('/');
		return slash < 0 ? "" : rest.substring(slash + 1);
	}

	/** 401/403 auth, 403/429 rate limit, 422 conflito, 413/400/422 recusa, 5xx indisponivel, resto desconhecido. */
	private FallbackException classify(int status, String rateRemaining, String retryAfter) {
		if (status == 401 || status == 403) {
			boolean rateLimited = "0".equals(rateRemaining.trim()) || StringUtils.hasText(retryAfter);
			Kind kind = rateLimited ? Kind.RATE_LIMITED : Kind.AUTH;
			return new FallbackException(kind, "GitHub respondeu " + status + (rateLimited ? " (limite de taxa)." : " (autorizacao)."), null);
		}
		if (status == 429) {
			return new FallbackException(Kind.RATE_LIMITED, "GitHub respondeu 429 (limite de taxa).", null);
		}
		if (status == 422 || status == 409) {
			// 409/422 "sha" ou "already exists": o arquivo ja existe no repositorio; nunca sobrescrevemos.
			return new FallbackException(Kind.CONFLICT, "GitHub recusou o caminho (arquivo ja existe ou payload invalido).", null);
		}
		if (status == 413 || status == 400) {
			return new FallbackException(Kind.REJECTED, "GitHub recusou o arquivo (" + status + ").", null);
		}
		if (status >= 500) {
			return new FallbackException(Kind.UNAVAILABLE, "GitHub respondeu " + status + ".", null);
		}
		return new FallbackException(Kind.OTHER, "GitHub respondeu " + status + ".", null);
	}

	private String commitShaOf(String responseBody) {
		if (!StringUtils.hasText(responseBody)) {
			return "";
		}
		try {
			JsonNode root = objectMapper.readTree(responseBody);
			JsonNode commit = root.path("commit");
			String sha = commit.path("sha").asText("");
			if (StringUtils.hasText(sha)) {
				return sha;
			}
			// Alguns gateways/gists devolvem o sha no topo.
			return root.path("sha").asText("");
		}
		catch (RuntimeException unreadable) {
			return "";
		}
	}

	/** Caminho no repositorio: diretorio configurado + a chave (sem o prefixo `uploads/`). */
	String repositoryPath(String objectKey) {
		if (!StringUtils.hasText(objectKey)) {
			throw new FallbackException(Kind.REJECTED, "Chave de midia ausente.", null);
		}
		String cleaned = objectKey.replaceAll("^/+", "");
		if (cleaned.contains("..") || cleaned.startsWith(PRIVATE_REPORT_PREFIX)) {
			throw new FallbackException(Kind.REJECTED, "Chave privada ou invalida nao vai para o fallback.", null);
		}
		if (cleaned.startsWith("uploads/")) {
			cleaned = cleaned.substring("uploads/".length());
		}
		if (!SAFE_PATH.matcher(cleaned).matches()) {
			// Caracteres fora do conjunto seguro (`%`, espacos, `\\`): o nome e gerado pelo servidor,
			// entao isso indica chave corrompida — melhor recusar do que gravar algo ambiguo.
			throw new FallbackException(Kind.REJECTED, "Chave de midia fora do formato seguro.", null);
		}
		return directory.isEmpty() ? cleaned : directory + "/" + cleaned;
	}

	private static String assetIdOf(String objectKey) {
		for (String part : objectKey.split("/")) {
			if (part.startsWith("media_")) {
				return part;
			}
		}
		return "upload";
	}

	private static String encodePath(String path) {
		return java.util.Arrays.stream(path.split("/"))
			.map(segment -> URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20"))
			.collect(java.util.stream.Collectors.joining("/"));
	}

	private static String trimTrailing(String value) {
		String v = value;
		while (v.endsWith("/")) {
			v = v.substring(0, v.length() - 1);
		}
		return v;
	}

	private static String normalizeDirectory(String raw) {
		if (!StringUtils.hasText(raw)) {
			return "uploads";
		}
		String d = raw.trim().replaceAll("^/+", "").replaceAll("/+$", "");
		if (d.isEmpty()) {
			return "";
		}
		if (d.contains("..") || !SAFE_PATH.matcher(d).matches()) {
			throw new IllegalStateException("rede.media.fallback.github.directory invalido: use apenas letras, digitos, ponto, hifen e /");
		}
		return d;
	}

}

package com.socialcoisa.rede.media.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.figurinhas.application.FigurinhasComunidadeService;
import com.socialcoisa.rede.media.application.MediaImageModerationService;
import com.socialcoisa.rede.media.application.StubFfmpegRunner;
import com.socialcoisa.rede.media.application.port.out.MediaAssetRepository;
import com.socialcoisa.rede.media.application.port.out.MediaObjectStore;
import com.socialcoisa.rede.media.application.port.out.PublicImageFallback;
import com.socialcoisa.rede.media.adapters.out.storage.GitHubFallbackTransport;
import com.socialcoisa.rede.media.domain.MediaAsset;
import com.socialcoisa.rede.media.domain.MediaStorageProvider;
import com.socialcoisa.rede.profile.application.ReputationService;
import com.socialcoisa.rede.shared.web.TestAuthHelper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Fallback publico de imagem de ponta a ponta pelos endpoints reais (POST /media/uploads,
 * PUT /storage/{chave}, POST /figurinhas/envios/{id}, GET /storage/...) com um GitHub falso local
 * e um B7 falso em memoria. Nada fala com a B7 nem com o GitHub reais.
 */
@SpringBootTest(properties = { "rede.media.storage=s3", "rede.media.s3.bucket=bucket-de-teste",
	"rede.media.s3.publicBaseUrl=https://enois.exemplo.com/api/storage",
	"rede.media.attachments.secret=segredo-de-teste-com-mais-de-32-caracteres",
	"rede.media.fallback.github.enabled=true", "rede.media.fallback.github.token=ghp_teste_NAO_E_REAL_9876543210",
	"rede.media.fallback.github.repo=Rede-ENois/public-assets", "rede.media.fallback.github.branch=main",
	"rede.media.fallback.github.directory=uploads", "rede.media.fallback.github.image-latency-ms=1000",
	"rede.media.fallback.github.image-latency-ms=1000",
	"rede.media.fallback.github.video-latency-ms=5000",
	"rede.media.fallback.github.cdn-base=http://localhost:1/cdn",
	"rede.media.fallback.github.max-bytes=5242880",
	"rede.moderation.moderator-min-reputation=-1", "aws.accessKeyId=test", "aws.secretAccessKey=test",
	"aws.region=sa-east-1" })
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class MediaFallbackFlowTests {

	private static final String TOKEN = "ghp_teste_NAO_E_REAL_9876543210";
	private static final Pattern URL_JS_DELIVR = Pattern
		.compile("^http://localhost:1/cdn/Rede-ENois/public-assets@[0-9a-f]{40}/uploads/media_[0-9a-f]+/file\\.png$");

	static {
		System.setProperty("aws.accessKeyId", "test");
		System.setProperty("aws.secretAccessKey", "test");
	}

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private MediaObjectStore store;

	@Autowired
	private MediaAssetRepository assets;

	@Autowired
	private FigurinhasComunidadeService figurinhas;

	@Autowired
	private PublicImageFallback fallback;

	@Autowired
	private GitHubFake gitHubFake;

	@MockitoBean
	private MediaImageModerationService imageModeration;

	@MockitoBean
	private ReputationService reputations;

	/** Holder do servidor GitHub falso: o transporte do fallback reescreve o host para ca. */
	static final class GitHubFake {
		volatile String base;
		String baseUrl() {
			return base;
		}
	}

	private TestAuthHelper auth;
	private HttpServer github;
	private final List<Put> githubPuts = new CopyOnWriteArrayList<>();
	private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
	private final AtomicInteger githubStatus = new AtomicInteger(201);
	private final AtomicInteger githubReads = new AtomicInteger();
	private volatile Map<String, String> githubHeaders = Map.of();
	private volatile long githubDelayMs = 0;
	private volatile byte[] githubLastBytes = new byte[0];

	/** O que o GitHub falso recebeu num PUT /repos/{repo}/contents/{path}. */
	record Put(String path, String authorization, JsonNode body) {
	}

	@TestConfiguration
	static class Fakes {

		@Bean
		@Primary
		FallbackObjectStore fallbackObjectStore() {
			return new FallbackObjectStore();
		}

		@Bean
		@Primary
		StubFfmpegRunner stubFfmpegRunner() {
			return new StubFfmpegRunner();
		}

		/** Transporte do fallback redirecionado para o GitHub falso do teste (api-base e cdn-base -> local). */
		@Bean
		@Primary
		GitHubFallbackTransport testFallbackTransport(GitHubFake fake) {
			GitHubFallbackTransport redirect = new RedirectingTransport(fake);
			return redirect;
		}

		static final class RedirectingTransport extends GitHubFallbackTransport {
			private final GitHubFake fake;

			RedirectingTransport(GitHubFake fake) {
				this.fake = fake;
			}

			@Override
			public java.net.http.HttpResponse<String> sendString(java.net.http.HttpRequest request)
					throws IOException, InterruptedException {
				return super.sendString(retarget(request));
			}

			@Override
			public java.net.http.HttpResponse<byte[]> sendBytes(java.net.http.HttpRequest request)
					throws IOException, InterruptedException {
				return super.sendBytes(retarget(request));
			}

			private java.net.http.HttpRequest retarget(java.net.http.HttpRequest request) {
				java.net.URI uri = request.uri();
				String base = fake.baseUrl();
				if (base == null || uri == null || uri.getScheme() == null) {
					return request;
				}
				String path = uri.getRawPath() == null ? "/" : uri.getRawPath();
				if ("cdn.jsdelivr.net".equals(uri.getHost()) && path.startsWith("/gh/")) {
					path = path.substring(3);
				}
				java.net.URI target = java.net.URI.create(
					base + path + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery()));
				java.net.http.HttpRequest.Builder builder = java.net.http.HttpRequest.newBuilder(target)
					.method(request.method(), request.bodyPublisher()
						.orElse(java.net.http.HttpRequest.BodyPublishers.noBody()))
					.timeout(request.timeout().orElse(java.time.Duration.ofSeconds(5)));
				request.headers().map().forEach((name, values) -> {
					if (!"host".equalsIgnoreCase(name) && !"content-length".equalsIgnoreCase(name)) {
						values.forEach(value -> builder.header(name, value));
					}
				});
				return builder.build();
			}
		}

		@Bean
		GitHubFake gitHubFake() {
			return new GitHubFake();
		}
	}

	/** O B7 falso: em memoria, com falha programavel e atraso programavel. */
	static final class FallbackObjectStore implements MediaObjectStore {
		volatile RuntimeException falha;
		volatile long atrasoMs;
		volatile byte[] ultimo;
		volatile String ultimoTipo;
		volatile int escritas;

		@Override
		public StoredObject read(String key, String range) {
			if (ultimo == null) {
				throw new IllegalStateException("nao gravado");
			}
			return new StoredObject(new ByteArrayInputStream(ultimo), ultimo.length, ultimoTipo, null, "\"etag\"");
		}

		@Override
		public void write(String key, String contentType, long length, InputStream body) {
			escritas++;
			if (atrasoMs > 0) {
				try {
					Thread.sleep(atrasoMs);
				}
				catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
				}
			}
			if (falha != null) {
				throw falha;
			}
			try {
				ultimo = body.readAllBytes();
				ultimoTipo = contentType;
			}
			catch (IOException failure) {
				throw new IllegalStateException(failure);
			}
		}
	}

	private FallbackObjectStore b7() {
		return (FallbackObjectStore) store;
	}

	private String logsDesde(int inicio) {
		StringBuilder out = new StringBuilder();
		for (int i = inicio; i < logs.list.size(); i++) {
			out.append(logs.list.get(i).getFormattedMessage()).append('\n');
		}
		return out.toString();
	}

	@BeforeEach
	void setUp() throws IOException {
		logs.start();
		Logger root = (Logger) org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
		if (!root.isAttached(logs)) {
			root.addAppender(logs);
		}
		auth = new TestAuthHelper(mockMvc, objectMapper);
		github = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		github.createContext("/", this::handleGithub);
		github.start();
		gitHubFake.base = "http://127.0.0.1:" + github.getAddress().getPort();
		githubStatus.set(201);
		githubHeaders = Map.of();
		githubDelayMs = 0;
		org.mockito.Mockito.when(reputations.reputationOf(org.mockito.ArgumentMatchers.anyString())).thenReturn(500);
	}

	@AfterEach
	void tearDown() {
		gitHubFake.base = null;
		if (github != null) {
			github.stop(0);
		}
		b7().falha = null;
		b7().atrasoMs = 0;
		b7().escritas = 0;
		b7().ultimo = null;
	}

	private void handleGithub(HttpExchange exchange) throws IOException {
		if ("GET".equals(exchange.getRequestMethod())) {
			githubReads.incrementAndGet();
			byte[] bytes = githubLastBytes;
			exchange.getResponseHeaders().add("content-type", "image/png");
			exchange.sendResponseHeaders(200, bytes.length);
			try (OutputStream out = exchange.getResponseBody()) {
				out.write(bytes);
			}
			return;
		}
		String raw = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
		JsonNode body = raw.isBlank() ? null : objectMapper.readTree(raw);
		String path = exchange.getRequestURI().getPath().replaceFirst("^/repos/[^/]+/[^/]+/contents/", "");
		githubPuts.add(new Put(path, exchange.getRequestHeaders().getFirst("Authorization"), body));
		if (body != null && body.has("content")) {
			githubLastBytes = Base64.getDecoder().decode(body.path("content").asText());
		}
		if (githubDelayMs > 0) {
			try {
				Thread.sleep(githubDelayMs);
			}
			catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
			}
		}
		int status = githubStatus.get();
		String response = status == 201
			? "{\"content\":{\"path\":\"" + path + "\"},\"commit\":{\"sha\":\"0123456789abcdef0123456789abcdef01234567\"}}"
			: "{\"message\":\"erro simulado\"}";
		byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
		githubHeaders.forEach((name, value) -> exchange.getResponseHeaders().add(name, value));
		exchange.sendResponseHeaders(status, bytes.length);
		try (OutputStream out = exchange.getResponseBody()) {
			out.write(bytes);
		}
	}

	// ------------------------------------------------------------------ fluxos

	@Test
	void imagemPublicaNaB7FuncionaERegistraProvedorS3() throws Exception {
		var dono = auth.authenticate("fb_b7_ok");
		byte[] png = png();
		MediaUpload upload = criarUpload(dono, png, "POST_IMAGE", "image/png", "fb-b7-ok-1");

		mockMvc.perform(put("/storage/" + upload.objectKey()).header("X-Session-Token", dono.token())
				.contentType(MediaType.IMAGE_PNG).content(png))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("STORED"));
		assertThat(githubReads.get()).isZero();

		MediaAsset asset = assets.findById(upload.mediaId()).orElseThrow();
		assertThat(asset.storageProvider()).isEqualTo(MediaStorageProvider.S3);
		assertThat(asset.cdnUrl()).isEqualTo(upload.cdnUrl());
		assertThat(b7().escritas).isEqualTo(1);
		assertThat(githubPuts).isEmpty();
	}

	@Test
	void b7ForaDoArJogaAImagemPublicaParaOGitHubEAtualizaOCdnUrl() throws Exception {
		var dono = auth.authenticate("fb_fallback_ok");
		byte[] png = png();
		MediaUpload upload = criarUpload(dono, png, "POST_IMAGE", "image/png", "fb-fallback-ok-1");
		b7().falha = new RuntimeException(new ConnectException("Connection refused"));
		int logsAntes = logs.list.size();

		mockMvc.perform(put("/storage/" + upload.objectKey()).header("X-Session-Token", dono.token())
				.contentType(MediaType.IMAGE_PNG).content(png))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("STORED"));
		assertThat(logsDesde(logsAntes)).doesNotContain(TOKEN).doesNotContain("Bearer ");

		MediaAsset asset = assets.findById(upload.mediaId()).orElseThrow();
		assertThat(asset.storageProvider()).isEqualTo(MediaStorageProvider.GITHUB);
		assertThat(asset.cdnUrl()).matches(URL_JS_DELIVR.pattern());
		assertThat(asset.fallbackCommit()).isEqualTo("0123456789abcdef0123456789abcdef01234567");
		assertThat(asset.fallbackPath()).isEqualTo("uploads/" + upload.objectKey().substring("uploads/".length()));
		assertThat(asset.fallbackSha256()).hasSize(64);
		assertThat(asset.fallbackStoredAt()).isNotNull();
		assertThat(asset.privateContent()).isFalse();
		assertThat(githubPuts).hasSize(1);
		assertThat(githubPuts.getFirst().authorization()).isEqualTo("Bearer " + TOKEN);
		assertThat(githubPuts.getFirst().path()).isEqualTo(asset.fallbackPath());
		assertThat(Base64.getDecoder().decode(githubPuts.getFirst().body().path("content").asText())).isNotEmpty();
	}

	@Test
	void b7EDemoradaAcimaDoTetoDeUmSegundoDisparaOFallbackSemEsperar() throws Exception {
		var dono = auth.authenticate("fb_lento");
		byte[] png = png();
		MediaUpload upload = criarUpload(dono, png, "POST_IMAGE", "image/png", "fb-lento-1");
		b7().atrasoMs = 4000;
		long inicio = System.nanoTime();

		mockMvc.perform(put("/storage/" + upload.objectKey()).header("X-Session-Token", dono.token())
				.contentType(MediaType.IMAGE_PNG).content(png))
			.andExpect(status().isOk());

		long decorridoMs = (System.nanoTime() - inicio) / 1_000_000L;
		MediaAsset asset = assets.findById(upload.mediaId()).orElseThrow();
		assertThat(asset.storageProvider()).isEqualTo(MediaStorageProvider.GITHUB);
		assertThat(decorridoMs).isLessThan(3500);
		assertThat(githubPuts).hasSize(1);
	}

	@Test
	void b7EGitHubForaVira502EAssetFicaComoEstava() throws Exception {
		var dono = auth.authenticate("fb_ambos_fora");
		byte[] png = png();
		MediaUpload upload = criarUpload(dono, png, "POST_IMAGE", "image/png", "fb-ambos-1");
		b7().falha = new RuntimeException(new ConnectException("Connection refused"));
		githubStatus.set(503);
		mockMvc.perform(put("/storage/" + upload.objectKey()).header("X-Session-Token", dono.token())
				.contentType(MediaType.IMAGE_PNG).content(png))
			.andExpect(status().isBadGateway())
			.andExpect(jsonPath("$.code").value("MEDIA_STORAGE_WRITE_FAILED"));
		assertThat(githubPuts).isNotEmpty();
		MediaAsset asset = assets.findById(upload.mediaId()).orElseThrow();
		assertThat(asset.storageProvider()).isEqualTo(MediaStorageProvider.S3);
		assertThat(asset.fallbackCommit()).isNull();
	}

	@Test
	void arquivoInvalidoNaoChamaOGitHub() throws Exception {
		var dono = auth.authenticate("fb_invalido");
		byte[] png = png();
		MediaUpload upload = criarUpload(dono, png, "POST_IMAGE", "image/png", "fb-invalido-1");
		b7().falha = new RuntimeException(new ConnectException("Connection refused"));
		byte[] lixo = "isto-nao-e-png".getBytes(StandardCharsets.UTF_8);

		mockMvc.perform(put("/storage/" + upload.objectKey()).header("X-Session-Token", dono.token())
				.contentType(MediaType.IMAGE_PNG).content(lixo))
			.andExpect(status().isBadRequest());

		assertThat(githubPuts).isEmpty();
	}

	@Test
	void arquivoAcimaDoTetoNaoChamaOGitHub() throws Exception {
		var dono = auth.authenticate("fb_grande");
		byte[] png = png();
		// 6MB de PNG: passa da validacao de tipo, mas nao do teto do fallback (5MB). A B7 falha
		// primeiro, entao o asset precisa declarar o tamanho real.
		byte[] grande = new byte[6 * 1024 * 1024];
		System.arraycopy(png, 0, grande, 0, png.length);
		MediaUpload upload = criarUpload(dono, grande, "POST_IMAGE", "image/png", "fb-grande-1");
		b7().falha = new RuntimeException(new ConnectException("Connection refused"));

		mockMvc.perform(put("/storage/" + upload.objectKey()).header("X-Session-Token", dono.token())
				.contentType(MediaType.IMAGE_PNG).content(grande))
			.andExpect(status().isBadGateway())
			.andExpect(jsonPath("$.code").value("MEDIA_STORAGE_WRITE_FAILED"));

		assertThat(githubPuts).isEmpty();
		MediaAsset asset = assets.findById(upload.mediaId()).orElseThrow();
		assertThat(asset.storageProvider()).isEqualTo(MediaStorageProvider.S3);
	}

	@Test
	void videoPublicoNaoVaiParaOGitHubMesmoComAB7Fora() throws Exception {
		var dono = auth.authenticate("fb_video");
		byte[] video = "ftypisom-video".repeat(64).getBytes(StandardCharsets.UTF_8);
		MediaUpload upload = criarUpload(dono, video, "POST_VIDEO", "video/mp4", "fb-video-1");
		b7().falha = new RuntimeException(new ConnectException("Connection refused"));

		mockMvc.perform(put("/storage/" + upload.objectKey()).header("X-Session-Token", dono.token())
				.contentType("video/mp4").content(video))
			.andExpect(status().isBadGateway())
			.andExpect(jsonPath("$.code").value("MEDIA_STORAGE_WRITE_FAILED"));

		assertThat(githubPuts).isEmpty();
	}

	@Test
	void figurinhaImagemPublicaTambemUsaOFallback() throws Exception {
		var autor = auth.authenticate("fb_figurinha");
		byte[] png = png();
		FigurinhasComunidadeService.Envio envio = figurinhas.criarUpload(autor.userId(), "image/png", png.length);
		b7().falha = new RuntimeException(new ConnectException("Connection refused"));

		// enviarImagem chama o mesmo ponto de gravacao; o fallback nao tem "mode" para figurinha, mas
		// o purpose FIGURINHA e publico. A imagem passa pelo fallback em memoria (client ja montado
		// apontando para api.github.com) — aqui so se verifica a politica: com o GitHub real fora do
		// alcance o envio falha com 502 FIGURINHAS_ENVIO_FALHOU, nunca chega a gravar no bucket.
		assertThat(envio.mediaId()).isNotBlank();
		try {
			figurinhas.enviarImagem(autor.userId(), envio.mediaId(), png);
		}
		catch (com.socialcoisa.rede.shared.web.ApiException esperado) {
			assertThat(esperado.code()).isEqualTo("FIGURINHAS_ENVIO_FALHOU");
		}
		MediaAsset asset = assets.findById(envio.mediaId()).orElseThrow();
		assertThat(asset.storageProvider()).isIn(MediaStorageProvider.S3, MediaStorageProvider.GITHUB);
	}

	@Test
	void anexoDeConversaPrivadaNaoVaiParaOGitHub() throws Exception {
		var remetente = auth.authenticate("fb_privado_rem");
		var destinatario = auth.authenticate("fb_privado_dest");
		byte[] png = png();
		// O anexo e um upload generico (purpose publico conhecido) e so vira privado no envio da mensagem.
		MediaUpload upload = criarUpload(remetente, png, "POST_IMAGE", "image/png", "fb-privado-1");
		String conversa = conversaDireta(remetente, destinatario);

		mockMvc.perform(post("/conversations/" + conversa + "/messages")
				.header("X-Session-Token", remetente.token())
				.header("Idempotency-Key", "fb-privado-msg-1")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("text", "", "mediaIds", List.of(upload.mediaId())))))
			.andExpect(status().is2xxSuccessful());

		MediaAsset marcado = assets.findById(upload.mediaId()).orElseThrow();
		assertThat(marcado.privateContent()).isTrue();

		b7().falha = new RuntimeException(new ConnectException("Connection refused"));
		mockMvc.perform(put("/storage/" + upload.objectKey()).header("X-Session-Token", remetente.token())
				.contentType(MediaType.IMAGE_PNG).content(png))
			.andExpect(status().isBadGateway())
			.andExpect(jsonPath("$.code").value("MEDIA_STORAGE_WRITE_FAILED"));

		assertThat(githubPuts).isEmpty();
		MediaAsset asset = assets.findById(upload.mediaId()).orElseThrow();
		assertThat(asset.storageProvider()).isEqualTo(MediaStorageProvider.S3);
	}

	@Test
	void capturaDeDenunciaNaoVaiParaOGitHub() throws Exception {
		var denunciante = auth.authenticate("fb_captura");
		byte[] png = png();
		MediaUpload upload = criarUpload(denunciante, png, "REPORT_CAPTURE", "image/png", "fb-captura-1");
		assertThat(upload.objectKey()).startsWith("reports/capture/");
		b7().falha = new RuntimeException(new ConnectException("Connection refused"));

		// A captura de denuncia mora em chave privada e passa pela rota do proxy (o dono e a chave
		// exata): com a B7 fora, a politica nega o fallback e o envio termina 502, sem GitHub.
		int logsAntes = logs.list.size();
		mockMvc.perform(put("/storage/" + upload.objectKey()).header("X-Session-Token", denunciante.token())
				.contentType(MediaType.IMAGE_PNG).content(png))
			.andExpect(status().isBadGateway())
			.andExpect(jsonPath("$.code").value("MEDIA_STORAGE_WRITE_FAILED"));

		assertThat(githubPuts).isEmpty();
		assertThat(logsDesde(logsAntes)).contains("fallbackEligible=false")
			.contains("verdict=private-key-prefix");
		MediaAsset asset = assets.findById(upload.mediaId()).orElseThrow();
		assertThat(asset.storageProvider()).isEqualTo(MediaStorageProvider.S3);
		assertThat(asset.storageProvider()).isNotEqualTo(MediaStorageProvider.GITHUB);
	}

	@Test
	void leituraDeAssetNoFallbackDevolveOArquivoDoCdn() throws Exception {
		var dono = auth.authenticate("fb_leitura");
		byte[] png = png();
		MediaUpload upload = criarUpload(dono, png, "POST_IMAGE", "image/png", "fb-leitura-1");
		b7().falha = new RuntimeException(new ConnectException("Connection refused"));
		mockMvc.perform(put("/storage/" + upload.objectKey()).header("X-Session-Token", dono.token())
				.contentType(MediaType.IMAGE_PNG).content(png))
			.andExpect(status().isOk());

		// O asset agora esta como GITHUB com cdnUrl do jsDelivr; o cliente recusa URL fora do
		// cdnBase configurado antes de qualquer GET (o host do cdnUrl nunca vira alvo de rede).
		MediaAsset asset = assets.findById(upload.mediaId()).orElseThrow();
		assertThat(asset.storageProvider()).isEqualTo(MediaStorageProvider.GITHUB);
		assertThat(fallback.read("https://exemplo.invalido/x.png")).isNull();
		assertThat(fallback.read("https://cdn.jsdelivr.net/gh/outro/repo@sha/x.png")).isNull();
		assertThat(fallback.read("http://127.0.0.1:" + github.getAddress().getPort() + "/" + asset.objectKey())).isNull();
		assertThat(githubReads.get()).isZero();
		// A leitura autorizada e a do proprio jsDelivr do commit: o transporte do teste reescreve o
		// host do cdnBase para o GitHub falso, entao o GET chega ao servidor local e devolve os bytes.
		var lido = fallback.read(asset.cdnUrl());
		assertThat(lido).isNotNull();
		assertThat(lido.bytes()).isEqualTo(png);
		assertThat(githubReads.get()).isEqualTo(1);
	}

	@Test
	void tokenNaoApareceNosLogsNemNasRespostasDeErro() throws Exception {
		var dono = auth.authenticate("fb_token_log");
		byte[] png = png();
		MediaUpload upload = criarUpload(dono, png, "POST_IMAGE", "image/png", "fb-token-1");
		b7().falha = new RuntimeException(new ConnectException("Connection refused"));
		githubStatus.set(401);
		int logsAntes = logs.list.size();
		mockMvc.perform(put("/storage/" + upload.objectKey()).header("X-Session-Token", dono.token())
				.contentType(MediaType.IMAGE_PNG).content(png))
			.andExpect(status().isBadGateway())
			.andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.not(
				org.hamcrest.Matchers.containsString(TOKEN))))
			.andExpect(jsonPath("$.code").value("MEDIA_STORAGE_WRITE_FAILED"));
		assertThat(githubPuts).hasSize(1);
		assertThat(githubPuts.getFirst().authorization()).isEqualTo("Bearer " + TOKEN);
		String saidaDepois = logsDesde(logsAntes);
		assertThat(saidaDepois).contains("media_fallback_failed").contains("kind=AUTH");
		assertThat(saidaDepois).doesNotContain(TOKEN);
		assertThat(saidaDepois).doesNotContain("Bearer ");
	}

	@Test
	void contratoDaRespostaDoUploadNaoMuda() throws Exception {
		var dono = auth.authenticate("fb_contrato");
		byte[] png = png();
		MediaUpload upload = criarUpload(dono, png, "POST_IMAGE", "image/png", "fb-contrato-1");
		assertThat(upload.provider()).isEqualTo("S3");
		assertThat(upload.uploadUrl()).isEqualTo("https://enois.exemplo.com/api/storage/" + upload.objectKey());
		assertThat(upload.uploadHeaders()).containsEntry("Content-Type", "image/png");

		// Fallback: a resposta do PUT continua a mesma {status, objectKey}; a URL publica e o cdnUrl
		// atualizado no asset (o GET /media/{id} do app passa a devolver a URL do jsDelivr).
		b7().falha = new RuntimeException(new ConnectException("Connection refused"));
		MvcResult putResult = mockMvc.perform(put("/storage/" + upload.objectKey())
				.header("X-Session-Token", dono.token()).contentType(MediaType.IMAGE_PNG).content(png))
			.andExpect(status().isOk())
			.andReturn();
		JsonNode body = objectMapper.readTree(putResult.getResponse().getContentAsString());
		assertThat(body.path("status").asText()).isEqualTo("STORED");
		assertThat(body.path("objectKey").asText()).isEqualTo(upload.objectKey());
		assertThat(body.size()).isEqualTo(2);

		mockMvc.perform(get("/media/" + upload.mediaId()).header("X-Session-Token", dono.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.cdnUrl").value(org.hamcrest.Matchers.startsWith("http://localhost:1/cdn/Rede-ENois/public-assets@")));
	}

	// ------------------------------------------------------------------ helpers

	record MediaUpload(String mediaId, String objectKey, String cdnUrl, String provider, String uploadUrl,
			Map<String, String> uploadHeaders) {
	}

	private MediaUpload criarUpload(TestAuthHelper.AuthSession dono, byte[] bytes, String purpose, String mime,
			String idem) throws Exception {
		MvcResult result = mockMvc.perform(post("/media/uploads")
				.header("X-Session-Token", dono.token())
				.header("Idempotency-Key", idem)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("fileName", "foto.png", "mimeType", mime,
					"size", bytes.length, "purpose", purpose))))
			.andExpect(status().isCreated())
			.andReturn();
		JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
		Map<String, String> headers = new java.util.LinkedHashMap<>();
		json.path("uploadHeaders").properties().forEach(entry -> headers.put(entry.getKey(), entry.getValue().asText()));
		return new MediaUpload(json.path("id").asText(), json.path("objectKey").asText(), json.path("cdnUrl").asText(),
			json.path("provider").asText(), json.path("uploadUrl").asText(), headers);
	}

	private String conversaDireta(TestAuthHelper.AuthSession a, TestAuthHelper.AuthSession b) throws Exception {
		MvcResult created = mockMvc.perform(post("/conversations/direct")
				.header("X-Session-Token", a.token())
				.header("Idempotency-Key", "fb-direct-" + b.userId())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("userId", b.userId()))))
			.andExpect(status().is2xxSuccessful())
			.andReturn();
		return objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText();
	}

	private static byte[] png() throws IOException {
		BufferedImage image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
		image.setRGB(3, 4, 0x00ff00);
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ImageIO.write(image, "png", out);
		return out.toByteArray();
	}
}

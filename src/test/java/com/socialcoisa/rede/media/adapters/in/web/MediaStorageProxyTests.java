package com.socialcoisa.rede.media.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpRange;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import tools.jackson.databind.ObjectMapper;
import com.socialcoisa.rede.media.application.StubFfmpegRunner;
import com.socialcoisa.rede.media.application.port.out.MediaObjectStore;
import com.socialcoisa.rede.shared.web.TestAuthHelper;

/**
 * Proxy `/api/storage`: o navegador fala so com o nosso host.
 *
 * O gateway S3 do b7cloud nao responde CORS, entao a midia nao pode ser servida nem recebida
 * direto do bucket. Estes testes cobrem o caminho que substitui aquilo: leitura publica (com
 * Range, para o player) e escrita autorizada pelo dono do asset e pela chave exata.
 */
@SpringBootTest(properties = { "rede.media.storage=s3", "rede.media.s3.bucket=bucket-de-teste",
		"rede.media.s3.publicBaseUrl=https://enois.exemplo.com/api/storage",
		"rede.media.attachments.secret=segredo-de-teste-com-mais-de-32-caracteres" })
@AutoConfigureMockMvc
class MediaStorageProxyTests {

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
	private com.socialcoisa.rede.media.application.MediaMetadataSanitizer sanitizer;

	@Autowired
	private StubFfmpegRunner ffmpeg;

	@Autowired
	private com.socialcoisa.rede.media.application.port.out.MediaPageSets analise;

	@Autowired
	private com.socialcoisa.rede.media.application.port.out.MediaAssetRepository assets;

	private TestAuthHelper auth;

	@BeforeEach
	void setUp() {
		auth = new TestAuthHelper(mockMvc, objectMapper);
	}

	@TestConfiguration
	static class FakeStore {

		@Bean
		@Primary
		FakeObjectStore fakeObjectStore() {
			return new FakeObjectStore();
		}

		@Bean
		@Primary
		StubFfmpegRunner stubFfmpegRunner() {
			return new StubFfmpegRunner();
		}
	}

	static class FakeObjectStore implements MediaObjectStore {

		byte[] conteudo = "conteudo-da-midia".getBytes(StandardCharsets.UTF_8);
		String tipo = "image/jpeg";
		String ultimoRange;
		String chaveEscrita;
		byte[] escrito;
		/** Quando preenchido, a escrita falha como um gateway S3 fora do ar. */
		RuntimeException falhaNaEscrita;

		@Override
		public StoredObject read(String key, String range) {
			this.ultimoRange = range;
			if (range == null) {
				return new StoredObject(new ByteArrayInputStream(conteudo), conteudo.length, tipo, null,
					"\"etag-teste\"");
			}
			HttpRange intervalo = HttpRange.parseRanges(range).getFirst();
			int inicio = (int) intervalo.getRangeStart(conteudo.length);
			int fim = (int) intervalo.getRangeEnd(conteudo.length);
			byte[] trecho = Arrays.copyOfRange(conteudo, inicio, fim + 1);
			return new StoredObject(new ByteArrayInputStream(trecho), trecho.length, tipo,
				"bytes " + inicio + "-" + fim + "/" + conteudo.length, "\"etag-teste\"");
		}

		@Override
		public void write(String key, String contentType, long length, InputStream body) {
			if (falhaNaEscrita != null) {
				throw falhaNaEscrita;
			}
			try {
				this.chaveEscrita = key;
				this.escrito = body.readAllBytes();
			}
			catch (java.io.IOException failure) {
				throw new IllegalStateException(failure);
			}
		}
	}

	private FakeObjectStore store() {
		return (FakeObjectStore) store;
	}

	/**
	 * O corpo da leitura é escrito na thread de streaming (`StreamingResponseBody`), então o
	 * `perform` pode voltar antes de o buffer estar completo — na suíte inteira isso aparecia
	 * como falha intermitente de corpo vazio. Esperar o buffer encher mantém a asserção exata.
	 */
	private void assertCorpoEmStreaming(MvcResult resultado, byte[] esperado) throws InterruptedException {
		long limite = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
		byte[] corpo;
		do {
			corpo = resultado.getResponse().getContentAsByteArray();
			if (corpo.length == esperado.length || System.nanoTime() > limite) {
				break;
			}
			Thread.sleep(10);
		}
		while (true);
		assertThat(corpo).isEqualTo(esperado);
	}

	@Test
	void leituraFuncionaSemSessaoEComCacheLongo() throws Exception {
		var resultado = mockMvc.perform(get("/storage/uploads/media_abc/media/x/foto.jpg"))
			.andExpect(status().isOk())
			.andExpect(header().string("Content-Type", "image/jpeg"))
			.andExpect(header().string("Accept-Ranges", "bytes"))
			.andExpect(header().longValue("Content-Length", store().conteudo.length))
			.andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("immutable")))
			.andReturn();

		assertCorpoEmStreaming(resultado, store().conteudo);
	}

	@Test
	void allowedTypeIsServedInlineAndUnknownTypeAsDownload() throws Exception {
		mockMvc.perform(get("/storage/uploads/media_inline/file.jpg"))
			.andExpect(status().isOk())
			.andExpect(header().string("Content-Disposition", "inline"))
			.andExpect(header().string("X-Content-Type-Options", "nosniff"));

		store().tipo = "text/html";
		try {
			mockMvc.perform(get("/storage/uploads/media_legacy/page.html"))
				.andExpect(status().isOk())
				.andExpect(header().string("Content-Type", "application/octet-stream"))
				.andExpect(header().string("Content-Disposition", "attachment"));
		}
		finally {
			store().tipo = "image/jpeg";
		}
	}

	@Test
	void objectKeyIsGeneratedByTheServerAndIgnoresTheClientFileName() throws Exception {
		var dono = auth.authenticate("media_proxy_key");
		var criado = mockMvc.perform(post("/media/uploads")
				.header("X-Session-Token", dono.token())
				.header("Idempotency-Key", "media-proxy-key-1")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("fileName", "../../x/evil name.html",
					"mimeType", "image/PNG; charset=binary", "size", 1024, "purpose", "POST_IMAGE"))))
			.andExpect(status().isCreated())
			.andReturn();

		var body = objectMapper.readTree(criado.getResponse().getContentAsString());
		String objectKey = body.path("objectKey").asText();
		assertThat(objectKey).matches("uploads/media_[0-9a-f]+/file\\.png");
		assertThat(body.path("cdnUrl").asText()).doesNotContain("evil").doesNotContain("..");
		assertThat(body.path("uploadHeaders").path("Content-Type").asText()).isEqualTo("image/png");
	}

	@Test
	void uploadKindRestrictsTheAcceptedTypes() throws Exception {
		var dono = auth.authenticate("media_proxy_kind");
		mockMvc.perform(post("/media/uploads")
				.header("X-Session-Token", dono.token())
				.header("Idempotency-Key", "media-proxy-kind-1")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("fileName", "avatar.pdf",
					"mimeType", "application/pdf", "size", 1024, "purpose", "AVATAR"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MEDIA_TYPE_NOT_ALLOWED"));

		mockMvc.perform(post("/media/uploads")
				.header("X-Session-Token", dono.token())
				.header("Idempotency-Key", "media-proxy-kind-2")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("fileName", "cv.png",
					"mimeType", "image/png", "size", 1024, "purpose", "RESUME"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MEDIA_TYPE_NOT_ALLOWED"));
	}

	@Test
	void pedidoParcialDevolve206ComContentRange() throws Exception {
		var resultado = mockMvc.perform(get("/storage/uploads/media_abc/media/x/video.mp4")
				.header("Range", "bytes=0-4"))
			.andExpect(status().isPartialContent())
			.andExpect(header().string("Content-Range", "bytes 0-4/" + store().conteudo.length))
			.andExpect(header().longValue("Content-Length", 5))
			.andReturn();

		assertThat(store().ultimoRange).isEqualTo("bytes=0-4");
		assertCorpoEmStreaming(resultado, Arrays.copyOfRange(store().conteudo, 0, 5));
	}

	@Test
	void sondagemInicialDoSafariRecebeSomenteDoisBytes() throws Exception {
		var resultado = mockMvc.perform(get("/storage/uploads/media_abc/media/x/video.mp4")
				.header("Range", "bytes=0-1"))
			.andExpect(status().isPartialContent())
			.andExpect(header().string("Accept-Ranges", "bytes"))
			.andExpect(header().string("Content-Range", "bytes 0-1/" + store().conteudo.length))
			.andExpect(header().longValue("Content-Length", 2))
			.andReturn();

		assertThat(store().ultimoRange).isEqualTo("bytes=0-1");
		assertCorpoEmStreaming(resultado, Arrays.copyOfRange(store().conteudo, 0, 2));
	}

	@Test
	void intervaloFinalPreservaTamanhoDoTrecho() throws Exception {
		int tamanho = store().conteudo.length;
		var resultado = mockMvc.perform(get("/storage/uploads/media_abc/media/x/video.mp4")
				.header("Range", "bytes=-4"))
			.andExpect(status().isPartialContent())
			.andExpect(header().string("Content-Range",
				"bytes " + (tamanho - 4) + "-" + (tamanho - 1) + "/" + tamanho))
			.andExpect(header().longValue("Content-Length", 4))
			.andReturn();

		assertThat(store().ultimoRange).isEqualTo("bytes=-4");
		assertCorpoEmStreaming(resultado, Arrays.copyOfRange(store().conteudo, tamanho - 4, tamanho));
	}

	@Test
	void objetoVazioInformaComprimentoZero() throws Exception {
		byte[] original = store().conteudo;
		try {
			store().conteudo = new byte[0];
			var resultado = mockMvc.perform(get("/storage/uploads/media_abc/media/x/vazio.mp4"))
				.andExpect(status().isOk())
				.andExpect(header().longValue("Content-Length", 0))
				.andReturn();

			assertCorpoEmStreaming(resultado, new byte[0]);
		}
		finally {
			store().conteudo = original;
		}
	}

	@Test
	void chaveComTravessiaDeCaminhoERecusada() throws Exception {
		mockMvc.perform(get("/storage/uploads/../../etc/passwd")).andExpect(status().isBadRequest());
	}

	@Test
	void envioSemSessaoEhRecusado() throws Exception {
		mockMvc.perform(put("/storage/uploads/media_abc/media/x/foto.jpg")
				.contentType(MediaType.IMAGE_JPEG)
				.content("bytes".getBytes(StandardCharsets.UTF_8)))
			.andExpect(status().isUnauthorized());
	}

	@Test
	void donoEnviaParaAChaveDoProprioAssetEOutraPessoaNao() throws Exception {
		var dono = auth.authenticate("media_proxy_dono");
		var outro = auth.authenticate("media_proxy_outro");

		byte[] foto = imagem("jpg");
		var criado = mockMvc.perform(post("/media/uploads")
				.header("X-Session-Token", dono.token())
				.header("Idempotency-Key", "media-proxy-1")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("fileName", "media/xyz/foto.jpg",
					"mimeType", "image/jpeg", "size", foto.length, "purpose", "POST_IMAGE"))))
			.andExpect(status().isCreated())
			.andReturn();

		String objectKey = objectMapper.readTree(criado.getResponse().getContentAsString())
			.path("objectKey").asText();
		assertThat(objectKey).startsWith("uploads/media_");

		mockMvc.perform(put("/storage/" + objectKey)
				.header("X-Session-Token", outro.token())
				.contentType(MediaType.IMAGE_JPEG)
				.content("intruso".getBytes(StandardCharsets.UTF_8)))
			.andExpect(status().isForbidden());

		mockMvc.perform(put("/storage/" + objectKey)
				.header("X-Session-Token", dono.token())
				.contentType(MediaType.IMAGE_JPEG)
				.content(foto))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("STORED"));

		assertThat(store().chaveEscrita).isEqualTo(objectKey);
		assertThat(store().escrito).isEqualTo(sanitizer.sanitize(foto, "image/jpeg", "foto.jpg"));
	}

	@Test
	void donoEnviaVideoMp4PeloProxyEOArquivoChegaAoBucket() throws Exception {
		var dono = auth.authenticate("media_proxy_video");
		// O tamanho declarado no upload e o contrato: o PUT precisa mandar exatamente esse tanto.
		byte[] video = "ftypisom-corpo-de-video-de-teste".repeat(64).getBytes(StandardCharsets.UTF_8);
		var criado = mockMvc.perform(post("/media/uploads")
				.header("X-Session-Token", dono.token())
				.header("Idempotency-Key", "media-proxy-video-1")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("fileName", "clipe.mp4",
					"mimeType", "video/mp4", "size", video.length, "purpose", "POST_VIDEO"))))
			.andExpect(status().isCreated())
			.andReturn();
		String objectKey = objectMapper.readTree(criado.getResponse().getContentAsString())
			.path("objectKey").asText();
		assertThat(objectKey).endsWith("/file.mp4");

		mockMvc.perform(put("/storage/" + objectKey)
				.header("X-Session-Token", dono.token())
				.contentType("video/mp4")
				.content(video))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("STORED"));

		assertThat(store().chaveEscrita).isEqualTo(objectKey);
		assertThat(store().escrito).isEqualTo(video);
	}

	@Test
	void videoQueOFfmpegNaoLimpaERecusadoENaoChegaAoBucket() throws Exception {
		var dono = auth.authenticate("media_proxy_video_sujo");
		byte[] video = "ftypisom-video-com-metadados".repeat(16).getBytes(StandardCharsets.UTF_8);
		var criado = mockMvc.perform(post("/media/uploads")
				.header("X-Session-Token", dono.token())
				.header("Idempotency-Key", "media-proxy-video-sujo-1")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("fileName", "clipe.mp4",
					"mimeType", "video/mp4", "size", video.length, "purpose", "POST_VIDEO"))))
			.andExpect(status().isCreated())
			.andReturn();
		String objectKey = objectMapper.readTree(criado.getResponse().getContentAsString())
			.path("objectKey").asText();

		ffmpeg.failWith(StubFfmpegRunner.processingFailed());
		try {
			mockMvc.perform(put("/storage/" + objectKey)
					.header("X-Session-Token", dono.token())
					.contentType("video/mp4")
					.content(video))
				.andExpect(status().isUnprocessableEntity())
				.andExpect(jsonPath("$.code").value("MEDIA_PROCESSING_FAILED"));
		}
		finally {
			ffmpeg.failWith(null);
		}
		assertThat(store().chaveEscrita).isNotEqualTo(objectKey);
	}

	@Test
	void falhaDoBucketNaEscritaVira502ComCodigoProprioEnaoErroGenerico() throws Exception {
		var dono = auth.authenticate("media_proxy_bucket_fora");
		byte[] video = "ftypisom-video".repeat(32).getBytes(StandardCharsets.UTF_8);
		var criado = mockMvc.perform(post("/media/uploads")
				.header("X-Session-Token", dono.token())
				.header("Idempotency-Key", "media-proxy-bucket-1")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("fileName", "clipe.mp4",
					"mimeType", "video/mp4", "size", video.length, "purpose", "POST_VIDEO"))))
			.andExpect(status().isCreated())
			.andReturn();
		String objectKey = objectMapper.readTree(criado.getResponse().getContentAsString())
			.path("objectKey").asText();

		store().falhaNaEscrita = new IllegalStateException("gateway recusou a gravacao");
		try {
			mockMvc.perform(put("/storage/" + objectKey)
					.header("X-Session-Token", dono.token())
					.contentType("video/mp4")
					.content(video))
				.andExpect(status().isBadGateway())
				.andExpect(jsonPath("$.code").value("MEDIA_STORAGE_WRITE_FAILED"))
				.andExpect(jsonPath("$.message").value(
					org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("gateway"))));
		}
		finally {
			store().falhaNaEscrita = null;
		}
	}

	@Test
	void arquivoGrandeAcimaDoLimiteEmMemoriaTambemChegaAoBucket() throws Exception {
		// Acima de MAX_IN_MEMORY o proxy usa arquivo temporário + ffmpeg (sanitizeToFile). Áudio,
		// não vídeo: vídeo tem o teto próprio de 10MB (issue #656), abaixo de MAX_IN_MEMORY, então
		// o caminho de arquivo temporário de vídeo ficou inalcançável de propósito; o caminho é por
		// TAMANHO e continua coberto por áudio (que não tem teto por tipo).
		byte[] audio = new byte[41 * 1024 * 1024];
		var criado = mockMvc.perform(post("/media/uploads")
				.header("X-Session-Token", auth.authenticate("media_proxy_video_grande").token())
				.header("Idempotency-Key", "media-proxy-video-2")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("fileName", "aula.mp3",
					"mimeType", "audio/mpeg", "size", (long) audio.length, "purpose", "POST_IMAGE"))))
			.andExpect(status().isCreated())
			.andReturn();
		String objectKey = objectMapper.readTree(criado.getResponse().getContentAsString())
			.path("objectKey").asText();

		mockMvc.perform(put("/storage/" + objectKey)
				.header("X-Session-Token", auth.authenticate("media_proxy_video_grande").token())
				.contentType("audio/mpeg")
				.content(audio))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("STORED"));

		assertThat(store().chaveEscrita).isEqualTo(objectKey);
		assertThat(store().escrito).hasSize(audio.length);
	}

	/**
	 * Arquivo do Enois num campo de imagem: a checagem de conteúdo recusa `video/mp4` com erro do
	 * classificador e virava 500. Quem tentava trocar a foto por um vídeo lia "erro interno" em
	 * vez do motivo — a resposta agora é 422 dizendo que o arquivo não pôde ser verificado.
	 *
	 * <p>No perfil de teste a checagem está desligada e não há classificador carregado, então o
	 * teste roda num contexto com `rede.media.nsfw.enabled=true` e um classificador que se recusa a
	 * ler o arquivo, que é o que o ONNX faz com bytes de vídeo.</p>
	 */
	/** Cadastra a mídia de vídeo grande e devolve a chave, sem repetir o mesmo POST em cada teste. */
	private String assetDeVideoGrande(String dono, String idempotencia, int tamanho) throws Exception {
		var criado = mockMvc.perform(post("/media/uploads")
				.header("X-Session-Token", auth.authenticate(dono).token())
				.header("Idempotency-Key", idempotencia)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("fileName", "aula.mp4",
					"mimeType", "video/mp4", "size", (long) tamanho, "purpose", "POST_VIDEO"))))
			.andExpect(status().isCreated())
			.andReturn();
		return objectMapper.readTree(criado.getResponse().getContentAsString()).path("objectKey").asText();
	}

	/**
	 * A captura de denúncia é a prova da violação: a checagem de imagem pública recusaria o
	 * arquivo, e ela não é publicada. A cópia vai para chave privada (fora do prefixo público) e a
	 * rota pública de mídia não a devolve — nem para quem sabe o id do asset.
	 */
	@Test
	void aCapturaDeDenunciaVaiParaChavePrivadaENaoSaiPelaRotaPublica() throws Exception {
		var dono = auth.authenticate("media_proxy_captura");
		var admin = auth.authenticate("group-admin");
		byte[] captura = imagem("jpg");

		var criado = mockMvc.perform(post("/media/uploads")
				.header("X-Session-Token", dono.token())
				.header("Idempotency-Key", "media-proxy-captura-1")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("fileName", "captura.jpg",
					"mimeType", "image/jpeg", "size", captura.length, "purpose", "REPORT_CAPTURE"))))
			.andExpect(status().isCreated())
			.andReturn();
		var corpo = objectMapper.readTree(criado.getResponse().getContentAsString());
		String uploadUrl = corpo.path("uploadUrl").asText();
		// O navegador sobe pela MESMA chave privada que o asset declara, e o endereço público do
		// asset também é a chave privada (é de lá que a cópia é lida depois).
		String submitida = uploadUrl.substring(uploadUrl.indexOf("/storage/") + "/storage/".length());
		String objectKey = corpo.path("objectKey").asText();
		assertThat(objectKey).startsWith("reports/capture/");
		// O proxy encerra a subida no endereço do asset (é o objeto que fica no bucket); o endereço
		// público só acrescenta o caminho do bucket na frente da MESMA chave.
		assertThat(corpo.path("cdnUrl").asText())
			.endsWith("/api/storage/reports/capture/" + submitida);
		assertThat(corpo.path("cdnUrl").asText()).contains("/reports/capture/");

		mockMvc.perform(put("/storage/" + objectKey)
				.header("X-Session-Token", dono.token())
				.contentType(MediaType.IMAGE_JPEG)
				.content(captura))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("STORED"));
		assertThat(store().chaveEscrita).isEqualTo(objectKey);

		// A rota pública de mídia (servida sem sessão e sem origem) não devolve a prova.
		mockMvc.perform(get("/storage/" + objectKey)).andExpect(status().isNotFound());
		mockMvc.perform(get("/storage/" + objectKey).header("X-Session-Token", admin.token()))
			.andExpect(status().isNotFound());
		// A subida continua sendo só do dono do asset.
		mockMvc.perform(put("/storage/" + objectKey)
				.header("X-Session-Token", admin.token())
				.contentType(MediaType.IMAGE_JPEG)
				.content(captura))
			.andExpect(status().isForbidden());
	}

	/**
	 * A prévia do post abre o PDF pela URL do storage. Se a pessoa só entrou depois de o PDF subir,
	 * nenhuma leva de análise foi pedida para ele, e o endereço respondia 404 para todo mundo — o
	 * próprio dono não conseguia ler o documento que acabou de anexar.
	 */
	@Test
	void pdfDoProprioPostAbreAntesDaAnalise() throws Exception {
		var dono = auth.authenticate("media_proxy_pdf_dono");
		var outra = auth.authenticate("media_proxy_pdf_outra");
		// PDF de verdade: a limpeza de metadados confere o arquivo antes de gravar.
		byte[] pdf = com.socialcoisa.rede.media.adapters.out.render.PdfBoxPageRendererTests.pdfCom(1, false);

		var criado = mockMvc.perform(post("/media/uploads")
				.header("X-Session-Token", dono.token())
				.header("Idempotency-Key", "media-proxy-pdf-dono-1")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("fileName", "anexo.pdf",
					"mimeType", "application/pdf", "size", pdf.length, "purpose", "POST_FILE"))))
			.andExpect(status().isCreated())
			.andReturn();
		var corpo = objectMapper.readTree(criado.getResponse().getContentAsString());
		String objectKey = corpo.path("objectKey").asText();
		var asset = assets.findById(corpo.path("id").asText()).orElseThrow();
		mockMvc.perform(put("/storage/" + objectKey)
				.header("X-Session-Token", dono.token())
				.contentType(MediaType.APPLICATION_PDF)
				.content(pdf))
			.andExpect(status().isOk());
		// O que o PDF vira no bucket não interessa aqui: a regra da leitura consulta a análise.
		store().tipo = "application/pdf";
		try {
			// Sem leva de análise pedida o documento fica com todas as páginas por decidir.
			assertThat(analise.uncheckedOf(asset.id())).isNotEmpty();

			var leitura = mockMvc.perform(get("/storage/" + objectKey)
					.header("X-Session-Token", dono.token()))
				.andExpect(status().isOk())
				.andExpect(header().string("Content-Type", "application/pdf"))
				.andReturn();
			assertCorpoEmStreaming(leitura, store().conteudo);
			// Quem não enviou continua sem o documento antes do veredito das páginas.
			mockMvc.perform(get("/storage/" + objectKey).header("X-Session-Token", outra.token()))
				.andExpect(status().isNotFound());
			mockMvc.perform(get("/storage/" + objectKey)).andExpect(status().isNotFound());

			// Decidido o pedido, o dono continua abrindo o próprio arquivo — o 404 é só para os outros.
			analise.analyseQueued(java.time.Instant.now().minusSeconds(60));
			assertThat(analise.uncheckedOf(asset.id())).isNotEmpty();
			mockMvc.perform(get("/storage/" + objectKey).header("X-Session-Token", dono.token()))
				.andExpect(status().isOk());
			mockMvc.perform(get("/storage/" + objectKey)).andExpect(status().isNotFound());
		}
		finally {
			store().tipo = "image/jpeg";
		}
	}

	@Test
	void capturaDeDenunciaSoAceitaImagem() throws Exception {
		var dono = auth.authenticate("media_proxy_captura_tipo");
		mockMvc.perform(post("/media/uploads")
				.header("X-Session-Token", dono.token())
				.header("Idempotency-Key", "media-proxy-captura-2")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("fileName", "captura.mp4",
					"mimeType", "video/mp4", "size", 1024, "purpose", "REPORT_CAPTURE"))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MEDIA_TYPE_NOT_ALLOWED"));
	}

	static byte[] imagemJpeg() throws IOException {
		return imagem("jpg");
	}

	private static byte[] imagem(String formato) throws IOException {
		BufferedImage image = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
		image.setRGB(2, 3, 0x336699);
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ImageIO.write(image, formato, out);
		return out.toByteArray();
	}
}

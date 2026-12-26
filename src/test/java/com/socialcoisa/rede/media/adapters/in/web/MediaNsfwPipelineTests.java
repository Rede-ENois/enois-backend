package com.socialcoisa.rede.media.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpRange;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import tools.jackson.databind.ObjectMapper;
import com.socialcoisa.rede.media.application.ImageDecoding;
import com.socialcoisa.rede.media.application.StubFfmpegRunner;
import com.socialcoisa.rede.media.application.port.out.ImageContentClassifier;
import com.socialcoisa.rede.media.application.port.out.ImageContentReviewer;
import com.socialcoisa.rede.media.application.port.out.ImageContentReviewer.Result;
import com.socialcoisa.rede.media.application.port.out.MediaObjectStore;
import com.socialcoisa.rede.media.domain.MediaAsset;
import com.socialcoisa.rede.media.application.port.out.MediaAssetRepository;
import com.socialcoisa.rede.shared.web.TestAuthHelper;

/**
 * Prova do pipeline de moderação da imagem final: a classificação NSFW não roda no pedido de
 * upload (antes da edição), roda uma única vez sobre os bytes finais que chegam ao proxy de
 * armazenamento e decide antes de qualquer gravação. Falha do serviço nunca aprova, e nada que o
 * cliente envie (headers/campos extras) pode forjar a aprovação.
 */
@SpringBootTest(properties = { "rede.media.storage=s3", "rede.media.s3.bucket=bucket-de-teste",
		"rede.media.s3.publicBaseUrl=https://enois.exemplo.com/api/storage",
		"rede.media.attachments.secret=segredo-de-teste-com-mais-de-32-caracteres",
		"rede.media.nsfw.enabled=true", "rede.media.nsfw.threshold=0.70" })
@AutoConfigureMockMvc
class MediaNsfwPipelineTests {

	static {
		System.setProperty("aws.accessKeyId", "test");
		System.setProperty("aws.secretAccessKey", "test");
	}

	@MockitoBean
	ImageContentClassifier classifier;

	@MockitoBean
	ImageContentReviewer reviewer;

	@Autowired
	MockMvc mockMvc;

	@Autowired
	ObjectMapper objectMapper;

	@Autowired
	MediaObjectStore store;

	@Autowired
	MediaAssetRepository assets;

	private TestAuthHelper auth;

	@TestConfiguration
	static class Config {

		@Bean
		@Primary
		RecordingStore recordingStore() {
			return new RecordingStore();
		}

		@Bean
		@Primary
		StubFfmpegRunner stubFfmpegRunner() {
			return new StubFfmpegRunner();
		}
	}

	static class RecordingStore implements MediaObjectStore {

		final List<Write> writes = new CopyOnWriteArrayList<>();

		record Write(String key, String contentType, byte[] body) {
		}

		@Override
		public StoredObject read(String key, String range) {
			Write last = writes.stream().filter(w -> w.key().equals(key)).reduce((a, b) -> b).orElse(null);
			byte[] body = last != null ? last.body() : new byte[0];
			if (range == null) {
				return new StoredObject(new ByteArrayInputStream(body), body.length, last != null ? last.contentType() : "image/jpeg",
					null, "\"etag\"");
			}
			HttpRange parsed = HttpRange.parseRanges(range).getFirst();
			int start = (int) parsed.getRangeStart(body.length);
			int end = (int) parsed.getRangeEnd(body.length);
			byte[] slice = java.util.Arrays.copyOfRange(body, start, end + 1);
			return new StoredObject(new ByteArrayInputStream(slice), slice.length,
				last != null ? last.contentType() : "image/jpeg",
				"bytes " + start + "-" + end + "/" + body.length, "\"etag\"");
		}

		@Override
		public void write(String key, String contentType, long length, InputStream body) {
			try {
				byte[] data = body.readAllBytes();
				assertThat(data.length).isEqualTo((int) length);
				writes.add(new Write(key, contentType, data));
			}
			catch (IOException failure) {
				throw new IllegalStateException(failure);
			}
		}

		Write lastWrite() {
			return writes.isEmpty() ? null : writes.get(writes.size() - 1);
		}
	}

	private RecordingStore recordingStore() {
		return (RecordingStore) store;
	}

	@BeforeEach
	void setUp() throws Exception {
		auth = new TestAuthHelper(mockMvc, objectMapper);
		recordingStore().writes.clear();
		reset(classifier, reviewer);
		when(classifier.assess(any(), anyString())).thenReturn(new ImageContentClassifier.Assessment(0.10, null));
		when(reviewer.review(any())).thenReturn(Optional.of(Result.SAFE));
	}

	private record Asset(String id, String token, String objectKey, int size) {
	}

	private Asset create(String user, byte[] image, String mime, String purpose) throws Exception {
		var dono = auth.authenticate(user);
		var response = mockMvc.perform(post("/media/uploads")
				.header("X-Session-Token", dono.token())
				.header("Idempotency-Key", user + "-" + System.nanoTime())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("fileName", "final." + (mime.endsWith("png") ? "png" : "jpg"),
					"mimeType", mime, "size", image.length, "purpose", purpose))))
			.andExpect(status().isCreated())
			.andReturn();
		var json = objectMapper.readTree(response.getResponse().getContentAsString());
		return new Asset(json.path("id").asText(), dono.token(), json.path("objectKey").asText(), image.length);
	}

	private org.springframework.test.web.servlet.RequestBuilder putImage(Asset asset, byte[] bytes, String mime) {
		return put("/storage/" + asset.objectKey())
			.header("X-Session-Token", asset.token())
			.contentType(mime)
			.content(bytes);
	}

	@Test
	void requestUploadDoesNotClassifyTheOriginalImage() throws Exception {
		byte[] image = image("png", 12, 12);
		create("nsfw_only_after_edit", image, "image/png", "POST_IMAGE");

		// O POST /media/uploads só assina a subida: nenhuma classificação antes de o arquivo final
		// editado chegar ao proxy de armazenamento.
		verifyNoInteractions(classifier, reviewer);
		assertThat(recordingStore().writes).isEmpty();
	}

	@Test
	void approvedFinalBytesAreClassifiedAndStoredExactlyAsAnalyzed() throws Exception {
		byte[] image = image("png", 14, 10);
		Asset asset = create("nsfw_approved", image, "image/png", "POST_IMAGE");

		mockMvc.perform(putImage(asset, image, "image/png"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("STORED"));

		ArgumentCaptor<byte[]> analyzed = ArgumentCaptor.forClass(byte[].class);
		verify(classifier).assess(analyzed.capture(), org.mockito.ArgumentMatchers.eq("image/png"));
		assertThat(analyzed.getValue()).isNotEmpty();
		assertThat(recordingStore().lastWrite()).isNotNull();
		assertThat(recordingStore().lastWrite().key()).isEqualTo(asset.objectKey());
		// O conteudo analisado e exatamente o conteudo gravado (apos a limpeza de metadados).
		assertThat(recordingStore().lastWrite().body()).isEqualTo(analyzed.getValue());
	}

	@Test
	void rejectedImageIsBlockedAndNeverReachesStorage() throws Exception {
		byte[] image = image("jpg", 16, 16);
		Asset asset = create("nsfw_rejected", image, "image/jpeg", "POST_IMAGE");
		when(classifier.assess(any(), anyString())).thenReturn(new ImageContentClassifier.Assessment(0.96, null));
		when(reviewer.review(any())).thenReturn(Optional.of(Result.PROHIBITED));

		mockMvc.perform(putImage(asset, image, "image/jpeg"))
			.andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.code").value("IMAGE_CONTENT_NOT_ALLOWED"));

		assertThat(recordingStore().writes).isEmpty();
	}

	@Test
	void moderationServiceFailureNeverApprovesAndNeverStores() throws Exception {
		byte[] image = image("png", 10, 10);
		Asset asset = create("nsfw_unavailable", image, "image/png", "POST_IMAGE");
		when(classifier.assess(any(), anyString())).thenThrow(new IllegalStateException("onnx indisponivel"));

		mockMvc.perform(putImage(asset, image, "image/png"))
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.code").value("IMAGE_MODERATION_UNAVAILABLE"));

		assertThat(recordingStore().writes).isEmpty();
	}

	@Test
	void inconclusiveReviewerNeverApprovesAndNeverStores() throws Exception {
		byte[] image = image("png", 11, 11);
		Asset asset = create("nsfw_unsure", image, "image/png", "POST_IMAGE");
		when(classifier.assess(any(), anyString())).thenReturn(new ImageContentClassifier.Assessment(0.91, null));
		when(reviewer.review(any())).thenReturn(Optional.of(Result.UNSURE));

		mockMvc.perform(putImage(asset, image, "image/png"))
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.code").value("IMAGE_MODERATION_UNAVAILABLE"));

		assertThat(recordingStore().writes).isEmpty();
	}

	@Test
	void clientCannotForgeApprovalThroughHeadersOrExtraFields() throws Exception {
		byte[] image = image("png", 13, 13);
		var dono = auth.authenticate("nsfw_forger");
		var response = mockMvc.perform(post("/media/uploads")
				.header("X-Session-Token", dono.token())
				.header("Idempotency-Key", "nsfw-forger-1")
				.header("X-NSFW-Approved", "true")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of(
					"fileName", "forged.png", "mimeType", "image/png", "size", image.length,
					"purpose", "POST_IMAGE", "nsfwApproved", true, "moderationStatus", "APPROVED"))))
			.andExpect(status().isCreated())
			.andReturn();
		var json = objectMapper.readTree(response.getResponse().getContentAsString());
		Asset asset = new Asset(json.path("id").asText(), dono.token(), json.path("objectKey").asText(), image.length);
		when(classifier.assess(any(), anyString())).thenReturn(new ImageContentClassifier.Assessment(0.99, null));
		when(reviewer.review(any())).thenReturn(Optional.of(Result.PROHIBITED));

		mockMvc.perform(put("/storage/" + asset.objectKey())
				.header("X-Session-Token", asset.token())
				.header("X-NSFW-Approved", "true")
				.header("X-Moderation-Result", "APPROVED")
				.contentType(MediaType.IMAGE_PNG)
				.content(image))
			.andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.code").value("IMAGE_CONTENT_NOT_ALLOWED"));

		assertThat(recordingStore().writes).isEmpty();
		MediaAsset stored = assets.findById(asset.id()).orElseThrow();
		assertThat(stored.objectKey()).isEqualTo(asset.objectKey());
	}

	@Test
	void spoofedOrBombImageIsRejectedBeforeModeration() throws Exception {
		byte[] html = "<html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8);
		Asset spoofed = create("nsfw_spoofed", html, "image/png", "POST_IMAGE");

		mockMvc.perform(putImage(spoofed, html, "image/png"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MEDIA_CONTENT_INVALID"));

		byte[] bomb = pngHeader(20_000, 20_000);
		Asset decompression = create("nsfw_bomb", bomb, "image/png", "POST_IMAGE");
		mockMvc.perform(putImage(decompression, bomb, "image/png"))
			.andExpect(status().isPayloadTooLarge())
			.andExpect(jsonPath("$.code").value("MEDIA_DIMENSIONS_TOO_LARGE"));

		verifyNoInteractions(classifier, reviewer);
		assertThat(recordingStore().writes).isEmpty();
	}

	@Test
	void concurrentUploadsKeepEachDecisionIsolated() throws Exception {
		byte[] safe = image("png", 4, 4);
		byte[] forbidden = image("png", 6, 6);
		Asset safeAsset = create("nsfw_concurrent_safe", safe, "image/png", "POST_IMAGE");
		Asset forbiddenAsset = create("nsfw_concurrent_bad", forbidden, "image/png", "POST_IMAGE");
		// A decisão depende do conteúdo de cada arquivo, não da ordem das chamadas.
		when(classifier.assess(any(), anyString())).thenAnswer(invocation -> {
			byte[] bytes = invocation.getArgument(0);
			ImageDecoding.Dimensions dims = ImageDecoding.displayDimensions(bytes);
			return new ImageContentClassifier.Assessment(dims != null && dims.width() == 6 ? 0.95 : 0.05, null);
		});
		when(reviewer.review(any())).thenReturn(Optional.of(Result.PROHIBITED));

		var pool = Executors.newFixedThreadPool(2);
		try {
			Callable<MvcResult> safeCall = () -> mockMvc.perform(putImage(safeAsset, safe, "image/png")).andReturn();
			Callable<MvcResult> forbiddenCall =
				() -> mockMvc.perform(putImage(forbiddenAsset, forbidden, "image/png")).andReturn();
			Future<MvcResult> safeResult = pool.submit(safeCall);
			Future<MvcResult> forbiddenResult = pool.submit(forbiddenCall);

			assertThat(safeResult.get().getResponse().getStatus()).isEqualTo(200);
			assertThat(forbiddenResult.get().getResponse().getStatus()).isEqualTo(422);
		}
		finally {
			pool.shutdownNow();
		}

		assertThat(recordingStore().writes).hasSize(1);
		assertThat(recordingStore().writes.getFirst().key()).isEqualTo(safeAsset.objectKey());
	}

	private static byte[] image(String format, int width, int height) throws IOException {
		BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		for (int x = 0; x < width; x++) {
			for (int y = 0; y < height; y++) {
				image.setRGB(x, y, (x * 17 + y * 31) & 0xFFFFFF);
			}
		}
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ImageIO.write(image, format, out);
		return out.toByteArray();
	}

	private static byte[] pngHeader(int width, int height) {
		return new byte[] { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n',
			0, 0, 0, 13, 'I', 'H', 'D', 'R',
			(byte) (width >>> 24), (byte) (width >>> 16), (byte) (width >>> 8), (byte) width,
			(byte) (height >>> 24), (byte) (height >>> 16), (byte) (height >>> 8), (byte) height,
			8, 2, 0, 0, 0, 0, 0, 0, 0 };
	}
}

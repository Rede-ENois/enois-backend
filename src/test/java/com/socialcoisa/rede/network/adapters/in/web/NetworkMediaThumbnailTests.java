package com.socialcoisa.rede.network.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.media.application.port.out.MediaObjectStore;
import com.socialcoisa.rede.network.application.MediaThumbnailService;
import com.socialcoisa.rede.network.application.NetworkTaskService;
import com.socialcoisa.rede.network.domain.MediaThumbnailSpec;
import com.socialcoisa.rede.network.domain.TaskType;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.TestAuthHelper;
import com.socialcoisa.rede.shared.web.TestDatabase;

import tools.jackson.databind.ObjectMapper;

/**
 * Rede cooperativa, fase 3: a miniatura de mídia roda no nó {@code NODE_MEDIA} e o resultado é
 * conferido por hash e tamanho, com o mesmo critério do transcode ({@link NetworkMediaTests}).
 */
@SpringBootTest(properties = { "rede.media.storage=s3", "rede.media.s3.bucket=bucket-de-teste",
		"rede.media.s3.publicBaseUrl=https://enois.exemplo.com/api/storage" })
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NetworkMediaThumbnailTests {

	static {
		System.setProperty("aws.accessKeyId", "test");
		System.setProperty("aws.secretAccessKey", "test");
	}

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private NetworkTaskService tasks;

	@Autowired
	private MediaThumbnailService thumbnails;

	@Autowired
	private MediaObjectStore store;

	private TestAuthHelper auth;

	@BeforeEach
	void setUp() {
		auth = new TestAuthHelper(mockMvc, objectMapper);
		jdbc.update("delete from network_media_thumbnails");
		jdbc.update("delete from network_tasks");
		jdbc.update("delete from network_state");
		jdbc.update("delete from network_node_keys");
		jdbc.update("delete from network_provision_tokens");
		jdbc.update("delete from network_nodes");
	}

	@TestConfiguration
	static class FakeStore {

		@Bean
		@Primary
		Clock relogioDaFixture() {
			return Clock.fixed(Instant.now().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
		}

		@Bean
		@Primary
		FakeObjectStore fakeObjectStore() {
			return new FakeObjectStore();
		}
	}

	static class FakeObjectStore implements MediaObjectStore {

		final Map<String, byte[]> objetos = new ConcurrentHashMap<>();

		@Override
		public StoredObject read(String key, String range) {
			byte[] conteudo = objetos.get(key);
			if (conteudo == null) {
				throw new IllegalStateException("objeto ausente: " + key);
			}
			return new StoredObject(new ByteArrayInputStream(conteudo), conteudo.length, "application/octet-stream",
				null, "\"etag\"");
		}

		@Override
		public void write(String key, String contentType, long length, InputStream body) {
			try {
				byte[] bytes = body.readAllBytes();
				if (length >= 0 && bytes.length != length) {
					throw new IllegalStateException("tamanho declarado " + length + " != lido " + bytes.length);
				}
				objetos.put(key, bytes);
			}
			catch (IOException failure) {
				throw new IllegalStateException(failure);
			}
		}
	}

	@Test
	void noExecutaAMiniaturaEOResultadoEhAceitoPeloQueFoiMedido() throws Exception {
		String admin = adminToken();
		Node node = activeNode(admin, "no-thumb", List.of("NODE_MEDIA"));
		byte[] origem = "origem-da-imagem".getBytes(StandardCharsets.UTF_8);
		byte[] resultado = "jpeg-miniatura".getBytes(StandardCharsets.UTF_8);
		String mediaId = asset("image/png", origem);

		var job = thumbnails.request(mediaId);
		assertThat(job.status().name()).isEqualTo("PENDING");
		assertThat(tasks.dispatchPending()).isEqualTo(1);
		assertThat(jdbc.queryForObject("select task_type from network_tasks where id = ?", String.class,
				job.taskId())).isEqualTo(TaskType.MEDIA_THUMBNAIL.name());

		var lido = mockMvc
			.perform(get("/network/media/" + mediaId + "/thumbnail/source").header("X-Node-Id", node.id())
				.header("X-Node-Key", node.key()))
			.andExpect(status().isOk()).andReturn();
		assertCorpoEmStreaming(lido, origem);

		var entregue = mockMvc
			.perform(put("/network/media/" + mediaId + "/thumbnail/result").header("X-Node-Id", node.id())
				.header("X-Node-Key", node.key()).contentType(MediaType.IMAGE_JPEG).content(resultado))
			.andExpect(status().isOk()).andExpect(jsonPath("$.status").value("STORED")).andReturn();
		var medido = objectMapper.readTree(entregue.getResponse().getContentAsString());
		assertThat(medido.get("resultBytes").asLong()).isEqualTo(resultado.length);
		assertThat(medido.get("resultSha256").asString()).isEqualTo(sha256(resultado));

		String taskId = job.taskId();
		mockMvc
			.perform(post("/network/tasks/" + taskId + "/result").header("X-Node-Id", node.id())
				.header("X-Node-Key", node.key()).contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("taskId", taskId, "attempt", 1, "status", "DONE",
					"output", objectMapper.writeValueAsString(Map.of("resultKey", medido.get("resultKey").asString(),
						"resultBytes", resultado.length, "resultSha256", sha256(resultado)))))))
			.andExpect(status().isOk()).andExpect(jsonPath("$.applied").value(true));

		assertThat(statusOf(taskId)).isEqualTo("DONE");
		assertThat(jdbc.queryForObject("select status from network_media_thumbnails where media_id = ?", String.class,
				mediaId)).isEqualTo("VERIFIED");
		assertThat(medido.get("resultKey").asString()).isEqualTo(mediaId + "/file.thumb.jpg");
	}

	@Test
	void declaracaoQueNaoBateComOArquivoNaoConcluiATarefa() throws Exception {
		String admin = adminToken();
		Node node = activeNode(admin, "no-thumb", List.of("NODE_MEDIA"));
		String mediaId = asset("image/jpeg", "origem".getBytes(StandardCharsets.UTF_8));
		var job = thumbnails.request(mediaId);
		tasks.dispatchPending();

		mockMvc
			.perform(put("/network/media/" + mediaId + "/thumbnail/result").header("X-Node-Id", node.id())
				.header("X-Node-Key", node.key()).contentType(MediaType.IMAGE_JPEG)
				.content("resultado-real".getBytes(StandardCharsets.UTF_8)))
			.andExpect(status().isOk());

		mockMvc
			.perform(post("/network/tasks/" + job.taskId() + "/result").header("X-Node-Id", node.id())
				.header("X-Node-Key", node.key()).contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("taskId", job.taskId(), "attempt", 1, "status", "DONE",
					"output", objectMapper.writeValueAsString(Map.of("resultKey", mediaId + "/file.thumb.jpg",
						"resultBytes", 13, "resultSha256", "0".repeat(64)))))))
			.andExpect(status().isOk()).andExpect(jsonPath("$.applied").value(false))
			.andExpect(jsonPath("$.reason").value("MEDIA_THUMBNAIL_MISMATCH"));

		assertThat(statusOf(job.taskId())).isEqualTo("FAILED");
		assertThat(jdbc.queryForObject("select status from network_media_thumbnails where media_id = ?", String.class,
				mediaId)).isEqualTo("REJECTED");
	}

	@Test
	void resultadoIdenticoAOrigemEhRecusado() throws Exception {
		String admin = adminToken();
		Node node = activeNode(admin, "no-thumb", List.of("NODE_MEDIA"));
		byte[] origem = "mesmo-arquivo".getBytes(StandardCharsets.UTF_8);
		String mediaId = asset("image/png", origem);
		var job = thumbnails.request(mediaId);
		tasks.dispatchPending();

		mockMvc
			.perform(put("/network/media/" + mediaId + "/thumbnail/result").header("X-Node-Id", node.id())
				.header("X-Node-Key", node.key()).contentType(MediaType.IMAGE_PNG).content(origem))
			.andExpect(status().isOk());

		mockMvc
			.perform(post("/network/tasks/" + job.taskId() + "/result").header("X-Node-Id", node.id())
				.header("X-Node-Key", node.key()).contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("taskId", job.taskId(), "attempt", 1, "status", "DONE",
					"output", objectMapper.writeValueAsString(Map.of("resultKey", mediaId + "/file.thumb.jpg",
						"resultBytes", origem.length, "resultSha256", sha256(origem)))))))
			.andExpect(status().isOk()).andExpect(jsonPath("$.applied").value(false))
			.andExpect(jsonPath("$.reason").value("MEDIA_NOT_THUMBNAILED"));
	}

	@Test
	void noSemPerfilDeMidiaNaoLeNemEscreve() throws Exception {
		String admin = adminToken();
		Node worker = activeNode(admin, "no-worker", List.of("NODE_WORKER"));
		String mediaId = asset("image/png", "origem".getBytes(StandardCharsets.UTF_8));
		thumbnails.request(mediaId);

		mockMvc.perform(get("/network/media/" + mediaId + "/thumbnail/source").header("X-Node-Id", worker.id())
			.header("X-Node-Key", worker.key())).andExpect(status().isForbidden());
		mockMvc
			.perform(put("/network/media/" + mediaId + "/thumbnail/result").header("X-Node-Id", worker.id())
				.header("X-Node-Key", worker.key()).contentType(MediaType.IMAGE_JPEG).content("x".getBytes()))
			.andExpect(status().isForbidden());
	}

	@Test
	void noDeMidiaNaoAcessaMiniaturaDesignadaAOutroNo() throws Exception {
		String admin = adminToken();
		Node first = activeNode(admin, "no-thumb-a", List.of("NODE_MEDIA"));
		Node second = activeNode(admin, "no-thumb-b", List.of("NODE_MEDIA"));
		String mediaId = asset("image/jpeg", "origem".getBytes(StandardCharsets.UTF_8));
		thumbnails.request(mediaId);
		tasks.dispatchPending();

		String assigned = jdbc.queryForObject("select assigned_node_id from network_tasks where task_type = ?",
			String.class, TaskType.MEDIA_THUMBNAIL.name());
		Node owner = assigned.equals(first.id()) ? first : second;
		Node other = assigned.equals(first.id()) ? second : first;

		mockMvc.perform(get("/network/media/" + mediaId + "/thumbnail/source").header("X-Node-Id", owner.id())
			.header("X-Node-Key", owner.key())).andExpect(status().isOk());
		mockMvc.perform(get("/network/media/" + mediaId + "/thumbnail/source").header("X-Node-Id", other.id())
			.header("X-Node-Key", other.key())).andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("MEDIA_NOT_ASSIGNED"));
	}

	@Test
	void rotaDeMiniaturaSemCredencialDeNoEh401() throws Exception {
		mockMvc.perform(get("/network/media/media_x/thumbnail/source")).andExpect(status().isUnauthorized());
		mockMvc
			.perform(put("/network/media/media_x/thumbnail/result").contentType(MediaType.IMAGE_JPEG)
				.content("x".getBytes()))
			.andExpect(status().isUnauthorized());
	}

	@Test
	void pedidoRecusaTipoSemMiniaturaEMidiaInexistente() throws Exception {
		String admin = adminToken();
		String audioId = asset("audio/mpeg", "som".getBytes(StandardCharsets.UTF_8));
		mockMvc.perform(post("/admin/network/media/" + audioId + "/thumbnail").header("X-Session-Token", admin))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MEDIA_NOT_THUMBNAILABLE"));
		mockMvc.perform(post("/admin/network/media/media_nao_existe/thumbnail").header("X-Session-Token", admin))
			.andExpect(status().isNotFound());
	}

	@Test
	void pedidoEhIdempotenteEPainelListaAsMiniaturas() throws Exception {
		String admin = adminToken();
		activeNode(admin, "no-thumb", List.of("NODE_MEDIA"));
		String mediaId = asset("video/mp4", "video".getBytes(StandardCharsets.UTF_8));

		mockMvc.perform(post("/admin/network/media/" + mediaId + "/thumbnail").header("X-Session-Token", admin))
			.andExpect(status().isOk()).andExpect(jsonPath("$.mediaId").value(mediaId))
			.andExpect(jsonPath("$.status").value("PENDING"));
		mockMvc.perform(post("/admin/network/media/" + mediaId + "/thumbnail").header("X-Session-Token", admin))
			.andExpect(status().isOk()).andExpect(jsonPath("$.mediaId").value(mediaId));
		assertThat(jdbc.queryForObject("select count(*) from network_media_thumbnails where media_id = ?",
			Integer.class, mediaId)).isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from network_tasks where task_type = ?", Integer.class,
			TaskType.MEDIA_THUMBNAIL.name())).isEqualTo(1);

		mockMvc.perform(get("/admin/network/media/thumbnails").header("X-Session-Token", admin))
			.andExpect(status().isOk()).andExpect(jsonPath("$[0].mediaId").value(mediaId))
			.andExpect(jsonPath("$[0].status").value("PENDING"));
		mockMvc.perform(get("/admin/network/media/thumbnails/overview").header("X-Session-Token", admin))
			.andExpect(status().isOk()).andExpect(jsonPath("$.pending").value(1));

		var member = auth.authenticate("net_thumb_member");
		mockMvc.perform(get("/admin/network/media/thumbnails").header("X-Session-Token", member.token()))
			.andExpect(status().isForbidden());
	}

	@Test
	void falhaDoNoGuardaOMotivoNoJobSemMudarOEstado() throws Exception {
		String admin = adminToken();
		Node node = activeNode(admin, "no-thumb", List.of("NODE_MEDIA"));
		String mediaId = asset("image/png", "origem".getBytes(StandardCharsets.UTF_8));
		var job = thumbnails.request(mediaId);
		tasks.dispatchPending();

		mockMvc
			.perform(post("/network/tasks/" + job.taskId() + "/result").header("X-Node-Id", node.id())
				.header("X-Node-Key", node.key()).contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("taskId", job.taskId(), "attempt", 1, "status",
					"FAILED", "error", Map.of("code", "THUMBNAIL_FAILED", "message", "ffmpeg falhou",
						"retryable", false)))))
			.andExpect(status().isOk()).andExpect(jsonPath("$.applied").value(true));

		assertThat(statusOf(job.taskId())).isEqualTo("FAILED");
		assertThat(jdbc.queryForObject("select last_error from network_media_thumbnails where media_id = ?",
			String.class, mediaId)).isEqualTo("ffmpeg falhou");
	}

	@Test
	void receitaDaMiniaturaEhFixaPorTipoEDestinoNaoSeAdultera() {
		MediaThumbnailSpec imagem = new MediaThumbnailSpec("media_1", "media_1/file.png", "image/png", 10,
			"a".repeat(64), MediaThumbnailSpec.resultKeyFor("media_1"), 1024);
		List<String> args = imagem.thumbnailArgs("/usr/bin/ffmpeg", "/tmp/in", "/tmp/out");
		assertThat(args).containsSubsequence("-f", "png_pipe", "-i", "file:/tmp/in", "-frames:v", "1", "-vf",
			"scale=w='if(gt(iw,ih),min(320,iw),-2)':h='if(gt(iw,ih),-2,min(320,ih))'");
		assertThat(args).containsSubsequence("-c:v", "mjpeg", "-q:v", "5", "-f", "mjpeg", "file:/tmp/out");
		assertThat(args).containsSubsequence("-protocol_whitelist", "file");
		MediaThumbnailSpec video = new MediaThumbnailSpec("media_2", "media_2/file.mp4", "video/mp4", 10,
			"a".repeat(64), MediaThumbnailSpec.resultKeyFor("media_2"), 1024);
		assertThat(video.thumbnailArgs("/usr/bin/ffmpeg", "/tmp/in", "/tmp/out")).containsSubsequence("-f", "mov",
			"-i", "file:/tmp/in");

		String payload = "{\"mediaId\":\"media_1\",\"sourceKey\":\"media_1/file.png\",\"mimeType\":\"image/png\","
			+ "\"sourceBytes\":10,\"sourceSha256\":\"" + "a".repeat(64)
			+ "\",\"resultKey\":\"media_1/file.thumb.jpg\",\"resultBudgetBytes\":1024}";
		assertThat(MediaThumbnailSpec.parse(payload, objectMapper).mediaId()).isEqualTo("media_1");
		assertThatThrownBy(() -> MediaThumbnailSpec.parse(payload.replace("file.thumb.jpg", "outro.jpg"),
				objectMapper)).isInstanceOf(ApiException.class).hasMessageContaining("Payload");
	}

	private record Node(String id, String key) {
	}

	private String adminToken() throws Exception {
		var session = auth.authenticate("net_thumb_admin");
		TestDatabase.setAdmin(session.userId());
		return session.token();
	}

	private String asset(String mimeType, byte[] conteudo) {
		String mediaId = "media_" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		String objectKey = mediaId + "/file.bin";
		jdbc.update("""
			insert into media_assets (id, owner_id, file_name, mime_type, size_bytes, purpose, object_key,
				cdn_url, status, delete_status, created_at, expires_at)
			values (?, 'owner-media', ?, ?, ?, 'POST_VIDEO', ?, ?, 'READY', 'NONE', ?, ?)
			""", mediaId, objectKey, mimeType, conteudo.length, objectKey, "https://cdn.test/" + objectKey,
			Instant.now(), Instant.now().plusSeconds(3600));
		((FakeObjectStore) store).objetos.put(objectKey, conteudo);
		return mediaId;
	}

	private String statusOf(String taskId) {
		return jdbc.queryForObject("select status from network_tasks where id = ?", String.class, taskId);
	}

	private Node activeNode(String admin, String name, List<String> profiles) throws Exception {
		var tokenResult = mockMvc
			.perform(post("/admin/network/nodes/provision-token").header("X-Session-Token", admin)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(
					Map.of("displayName", name, "ownerUserId", "owner-" + name, "profiles", profiles))))
			.andExpect(status().isOk()).andReturn();
		String provisionToken = objectMapper.readTree(tokenResult.getResponse().getContentAsString())
			.get("token")
			.asString();

		var enrollResult = mockMvc
			.perform(post("/network/nodes/enroll").contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("provisionToken", provisionToken, "declared",
					Map.of("cpuCores", 4, "memoryMb", 8192, "diskMb", 51200, "bandwidthMbps", 100)))))
			.andExpect(status().isOk()).andReturn();
		String nodeId = objectMapper.readTree(enrollResult.getResponse().getContentAsString()).get("nodeId")
			.asString();

		mockMvc.perform(post("/admin/network/nodes/" + nodeId + "/approve").header("X-Session-Token", admin))
			.andExpect(status().isOk());

		var keyResult = mockMvc
			.perform(post("/admin/network/nodes/" + nodeId + "/keys").header("X-Session-Token", admin))
			.andExpect(status().isOk()).andReturn();
		String key = objectMapper.readTree(keyResult.getResponse().getContentAsString()).get("apiKey").asString();

		Node node = new Node(nodeId, key);
		mockMvc
			.perform(post("/network/nodes/heartbeat").header("X-Node-Id", node.id())
				.header("X-Node-Key", node.key()).contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("runtimeVersion", "0.1.0", "observed",
					Map.of("cpuPercent", 5.0, "memoryMb", 1024, "runningTasks", 0)))))
			.andExpect(status().isOk());
		return node;
	}

	private static void assertCorpoEmStreaming(MvcResult resultado, byte[] esperado) throws InterruptedException {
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

	private static String sha256(byte[] bytes) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		}
		catch (java.security.NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
	}
}

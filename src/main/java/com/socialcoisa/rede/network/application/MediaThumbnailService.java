package com.socialcoisa.rede.network.application;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.media.application.MediaTemporaryFiles;
import com.socialcoisa.rede.media.application.port.out.MediaAssetRepository;
import com.socialcoisa.rede.media.application.port.out.MediaObjectStore;
import com.socialcoisa.rede.media.domain.MediaAsset;
import com.socialcoisa.rede.network.application.port.out.MediaThumbnailRepository;
import com.socialcoisa.rede.network.application.port.out.NetworkTaskRepository;
import com.socialcoisa.rede.network.domain.DataClass;
import com.socialcoisa.rede.network.domain.MediaJobStatus;
import com.socialcoisa.rede.network.domain.MediaThumbnailJob;
import com.socialcoisa.rede.network.domain.MediaThumbnailSpec;
import com.socialcoisa.rede.network.domain.NetworkNode;
import com.socialcoisa.rede.network.domain.NetworkTask;
import com.socialcoisa.rede.network.domain.NodeProfile;
import com.socialcoisa.rede.network.domain.TaskStatus;
import com.socialcoisa.rede.network.domain.TaskType;
import com.socialcoisa.rede.shared.audit.AuditTrail;
import com.socialcoisa.rede.shared.web.ApiException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Miniatura de mídia executada num nó {@code NODE_MEDIA} (fase 3).
 *
 * <p>Mesmo critério do transcode ({@link MediaTranscodeService}): o nó recebe a origem em
 * {@code GET /network/media/{id}/thumbnail/source} (só enquanto a tarefa estiver designada a ele),
 * roda a receita fixa de {@link MediaThumbnailSpec} e envia o JPEG em
 * {@code PUT /network/media/{id}/thumbnail/result}. O Control Plane mede tamanho e sha-256
 * <em>enquanto</em> grava no staging; a declaração do nó só é aceita se for idêntica ao medido.</p>
 *
 * <p>O artefato fica no staging, fora do caminho público do asset: verificá-lo não o publica.</p>
 */
@Service
public class MediaThumbnailService implements MediaThumbnailVerifier {

	private static final Logger LOG = LoggerFactory.getLogger(MediaThumbnailService.class);

	/** Teto da origem: o mesmo teto do upload/transcode. */
	public static final long MAX_SOURCE_BYTES = 150L * 1024L * 1024L;

	/** Teto do resultado: um JPEG de 320 px não chega perto, e o limite corta abuso. */
	public static final long RESULT_BUDGET_BYTES = 2L * 1024L * 1024L;

	private static final int COPY_BUFFER = 64 * 1024;
	private static final int MAX_LIST = 200;

	private final MediaThumbnailRepository jobs;
	private final MediaAssetRepository assets;
	/* Vazio quando o storage e o ImageKit: nao ha objeto proprio para servir nem gravar. */
	private final org.springframework.beans.factory.ObjectProvider<MediaObjectStore> storeProvider;
	private final MediaTemporaryFiles temporaryFiles;
	private final NetworkTaskService tasks;
	private final NetworkTaskRepository taskRepository;
	private final ObjectMapper objectMapper;
	private final AuditTrail audit;
	private final Clock clock;

	MediaThumbnailService(MediaThumbnailRepository jobs, MediaAssetRepository assets,
			org.springframework.beans.factory.ObjectProvider<MediaObjectStore> storeProvider,
			MediaTemporaryFiles temporaryFiles, NetworkTaskService tasks, NetworkTaskRepository taskRepository,
			ObjectMapper objectMapper, AuditTrail audit, Clock clock) {
		this.jobs = jobs;
		this.assets = assets;
		this.storeProvider = storeProvider;
		this.temporaryFiles = temporaryFiles;
		this.tasks = tasks;
		this.taskRepository = taskRepository;
		this.objectMapper = objectMapper;
		this.audit = audit;
		this.clock = clock;
	}

	/**
	 * Pede a miniatura de uma mídia já armazenada. A origem é lida e fixada aqui (tamanho e hash).
	 * Idempotente pela origem: a chave de idempotência inclui o hash do arquivo.
	 */
	@Transactional
	public MediaThumbnailJob request(String mediaId) {
		if (mediaId == null || mediaId.isBlank()) {
			throw new ApiException(400, "MEDIA_ID_REQUIRED", "Informe a midia.");
		}
		MediaAsset asset = assets.findById(mediaId.trim())
			.orElseThrow(() -> new ApiException(404, "MEDIA_NOT_FOUND", "Midia nao encontrada."));
		String mime = asset.mimeType() == null ? "" : asset.mimeType().trim().toLowerCase(Locale.ROOT);
		if (!MediaThumbnailSpec.THUMBNAILABLE_TYPES.contains(mime)) {
			throw new ApiException(400, "MEDIA_NOT_THUMBNAILABLE", "So imagem raster ou video tem miniatura.");
		}
		Optional<MediaThumbnailJob> existing = jobs.findByMediaId(asset.id());
		if (existing.isPresent()) {
			return existing.get();
		}
		SourceDigest source = digestSource(asset.objectKey());
		String resultKey = MediaThumbnailSpec.resultKeyFor(asset.id());
		Instant now = clock.instant();
		MediaThumbnailJob job = new MediaThumbnailJob(asset.id(), asset.objectKey(), mime, source.bytes(),
			source.sha256(), resultKey, null, null, MediaJobStatus.PENDING, null, null, now, null);
		NetworkTask task = enqueue(job, now);
		jobs.create(new MediaThumbnailJob(job.mediaId(), job.sourceKey(), job.mimeType(), job.sourceBytes(),
			job.sourceSha256(), job.resultKey(), null, null, MediaJobStatus.PENDING, task.id(), null, now, null));
		audit.record("system", "NETWORK_MEDIA_THUMBNAIL_REQUESTED", asset.id(),
			"{\"taskId\":\"" + task.id() + "\",\"sourceBytes\":" + source.bytes() + "}");
		return jobs.findByMediaId(asset.id()).orElse(job);
	}

	private NetworkTask enqueue(MediaThumbnailJob job, Instant now) {
		MediaThumbnailSpec spec = job.spec(RESULT_BUDGET_BYTES);
		String payload;
		try {
			payload = objectMapper.writeValueAsString(Map.of("mediaId", spec.mediaId(), "sourceKey",
				spec.sourceKey(), "mimeType", spec.mimeType(), "sourceBytes", spec.sourceBytes(), "sourceSha256",
				spec.sourceSha256(), "resultKey", spec.resultKey(), "resultBudgetBytes", spec.resultBudgetBytes()));
		}
		catch (RuntimeException serialization) {
			throw new IllegalStateException("Falha ao serializar payload de miniatura", serialization);
		}
		String idempotency = "thumb:" + com.socialcoisa.rede.shared.security.Hashes
			.sha256Hex(job.mediaId() + ":" + job.sourceSha256());
		return tasks.enqueue(new NetworkTaskService.EnqueueCommand(TaskType.MEDIA_THUMBNAIL, idempotency, payload,
			DataClass.PUBLIC_MEDIA, now.plus(2, ChronoUnit.HOURS)));
	}

	/** O objeto da tarefa, para o nó que tem a miniatura designada a ele. */
	@Transactional(readOnly = true)
	public MediaObjectStore.StoredObject openSource(NetworkNode node, String mediaId, String range) {
		MediaThumbnailJob job = requireAssigned(node, mediaId);
		try {
			return store().read(job.sourceKey(), range);
		}
		catch (RuntimeException missing) {
			throw new ApiException(404, "MEDIA_NOT_FOUND", "Midia nao encontrada.");
		}
	}

	/** Recebe o JPEG do nó: grava no staging e MEDE tamanho e sha-256 enquanto copia. */
	@Transactional
	public StoredResult storeResult(NetworkNode node, String mediaId, String contentType, InputStream body) {
		MediaThumbnailJob job = requireAssigned(node, mediaId);
		MessageDigest digest = sha256();
		long measured;
		java.nio.file.Path spool;
		try {
			spool = temporaryFiles.create("network-thumb-", ".result");
		}
		catch (IOException unavailable) {
			LOG.error("network_thumbnail_temp_unavailable mediaId={} cause={}", job.mediaId(),
				unavailable.getClass().getName());
			throw new ApiException(503, "MEDIA_UPLOAD_UNAVAILABLE",
				"Nao foi possivel processar o arquivo agora. Tente novamente em instantes.", unavailable);
		}
		try {
			CountingInputStream counted = new CountingInputStream(new DigestInputStream(body, digest),
				RESULT_BUDGET_BYTES);
			try (java.io.OutputStream sink = java.nio.file.Files.newOutputStream(spool)) {
				counted.transferTo(sink);
			}
			measured = counted.count();
			if (measured == 0) {
				throw new ApiException(422, "MEDIA_EMPTY", "Arquivo vazio nao e miniatura.");
			}
			try (InputStream stored = java.nio.file.Files.newInputStream(spool)) {
				store().write(job.resultKey(), contentType, measured, stored);
			}
		}
		catch (CountingInputStream.OverBudget tooBig) {
			LOG.warn("network_thumbnail_over_budget mediaId={} node={}", job.mediaId(), node.id());
			throw new ApiException(413, "MEDIA_TOO_LARGE", "Resultado maior que o limite da miniatura.", tooBig);
		}
		catch (IOException unreadable) {
			throw new ApiException(400, "MEDIA_UPLOAD_FAILED", "Nao foi possivel ler o arquivo enviado.", unreadable);
		}
		catch (ApiException refused) {
			throw refused;
		}
		catch (RuntimeException failed) {
			LOG.error("network_thumbnail_write_failed mediaId={} cause={}", job.mediaId(),
				failed.getClass().getName());
			throw new ApiException(502, "MEDIA_STORAGE_WRITE_FAILED",
				"Nao foi possivel gravar a midia agora.", failed);
		}
		finally {
			try {
				java.nio.file.Files.deleteIfExists(spool);
			}
			catch (IOException ignored) {
				LOG.warn("network_thumbnail_temp_cleanup_failed mediaId={}", job.mediaId());
			}
		}
		String sha = HexFormat.of().formatHex(digest.digest());
		jobs.markMeasured(job.mediaId(), measured, sha);
		audit.record(node.id(), "NETWORK_MEDIA_THUMBNAIL_STORED", job.mediaId(),
			"{\"bytes\":" + measured + ",\"sha256\":\"" + sha + "\"}");
		return new StoredResult(job.mediaId(), job.resultKey(), measured, sha);
	}

	/** O nó declarou sucesso: confere a declaração contra o arquivo que ele mesmo entregou. */
	@Override
	@Transactional
	public MediaResultVerifier.Verification verify(NetworkTask task, String output) {
		Optional<MediaThumbnailJob> found = jobs.findByTaskId(task.id());
		if (found.isEmpty()) {
			return MediaResultVerifier.Verification.refused("MEDIA_THUMBNAIL_JOB_UNKNOWN",
				"Tarefa de miniatura sem job correspondente.", false);
		}
		MediaThumbnailJob job = found.get();
		if (job.verified()) {
			return MediaResultVerifier.Verification.accepted();
		}
		Declared declared = parseDeclared(output);
		if (declared == null) {
			return MediaResultVerifier.Verification.refused("MEDIA_THUMBNAIL_RESULT_INVALID",
				"Resultado sem chave, tamanho e hash.", true);
		}
		if (!job.resultKey().equals(declared.resultKey())) {
			return MediaResultVerifier.Verification.refused("MEDIA_THUMBNAIL_RESULT_INVALID",
				"Chave do resultado nao e a combinada.", false);
		}
		if (job.resultBytes() == null || job.resultSha256() == null) {
			return MediaResultVerifier.Verification.refused("MEDIA_THUMBNAIL_RESULT_MISSING",
				"Nenhum arquivo entregue para conferencia.", true);
		}
		if (declared.bytes() != job.resultBytes() || !declared.sha256().equalsIgnoreCase(job.resultSha256())) {
			jobs.markRejected(job.mediaId(), "MEDIA_THUMBNAIL_MISMATCH: declarado " + declared.bytes() + "/"
				+ shortHash(declared.sha256()) + ", medido " + job.resultBytes() + "/"
				+ shortHash(job.resultSha256()), clock.instant());
			audit.record(task.assignedNodeId(), "NETWORK_MEDIA_THUMBNAIL_REJECTED", job.mediaId(),
				"{\"reason\":\"declared_mismatch\"}");
			return MediaResultVerifier.Verification.refused("MEDIA_THUMBNAIL_MISMATCH",
				"O resultado declarado nao corresponde ao arquivo entregue.", false);
		}
		if (job.resultSha256().equalsIgnoreCase(job.sourceSha256())) {
			jobs.markRejected(job.mediaId(), "MEDIA_NOT_THUMBNAILED: resultado identico a origem", clock.instant());
			return MediaResultVerifier.Verification.refused("MEDIA_NOT_THUMBNAILED",
				"O resultado e igual a origem.", false);
		}
		jobs.markVerified(job.mediaId(), job.resultBytes(), job.resultSha256(), clock.instant());
		audit.record(task.assignedNodeId(), "NETWORK_MEDIA_THUMBNAIL_VERIFIED", job.mediaId(),
			"{\"bytes\":" + job.resultBytes() + ",\"sha256\":\"" + job.resultSha256() + "\"}");
		return MediaResultVerifier.Verification.accepted();
	}

	@Override
	@Transactional
	public void recordFailure(NetworkTask task, String error, boolean retryable) {
		jobs.findByTaskId(task.id()).ifPresent(job -> jobs.recordFailure(job.mediaId(), error));
	}

	@Transactional(readOnly = true)
	public List<MediaThumbnailJob> list(int limit) {
		return jobs.listRecent(Math.min(Math.max(limit, 1), MAX_LIST));
	}

	@Transactional(readOnly = true)
	public long countByStatus(MediaJobStatus status) {
		return jobs.countByStatus(status);
	}

	private MediaObjectStore store() {
		MediaObjectStore store = storeProvider.getIfAvailable();
		if (store == null) {
			throw new ApiException(503, "MEDIA_STORAGE_DISABLED", "Armazenamento de midia indisponivel.");
		}
		return store;
	}

	private MediaThumbnailJob requireAssigned(NetworkNode node, String mediaId) {
		if (!node.status().canOperate()) {
			throw new ApiException(403, "NODE_INACTIVE", "No nao esta ativo.");
		}
		if (!node.profiles().contains(NodeProfile.NODE_MEDIA) && !node.profiles().contains(NodeProfile.NODE_LOCAL)) {
			throw new ApiException(403, "NODE_PROFILE_REQUIRED", "No sem perfil de midia.");
		}
		if (mediaId == null || mediaId.isBlank()) {
			throw new ApiException(400, "MEDIA_ID_REQUIRED", "Informe a midia.");
		}
		MediaThumbnailJob job = jobs.findByMediaId(mediaId.trim())
			.orElseThrow(() -> new ApiException(404, "MEDIA_THUMBNAIL_JOB_UNKNOWN",
				"Miniatura nao solicitada para esta midia."));
		if (job.taskId() == null) {
			throw new ApiException(409, "MEDIA_THUMBNAIL_JOB_UNASSIGNED", "Miniatura sem tarefa ativa.");
		}
		NetworkTask task = taskRepository.findById(job.taskId())
			.orElseThrow(() -> new ApiException(409, "MEDIA_THUMBNAIL_JOB_UNASSIGNED",
				"Miniatura sem tarefa ativa."));
		Instant now = clock.instant();
		boolean vigente = task.taskType() == TaskType.MEDIA_THUMBNAIL && task.status() == TaskStatus.DISPATCHED
			&& task.assignedTo(node.id()) && !task.claimExpired(now);
		if (!vigente) {
			throw new ApiException(403, "MEDIA_NOT_ASSIGNED", "Esta miniatura nao esta designada a este no.");
		}
		return job;
	}

	private SourceDigest digestSource(String objectKey) {
		MediaObjectStore.StoredObject object;
		try {
			object = store().read(objectKey, null);
		}
		catch (RuntimeException missing) {
			throw new ApiException(503, "MEDIA_STORAGE_UNAVAILABLE", "Armazenamento de midia indisponivel.");
		}
		MessageDigest digest = sha256();
		long total = 0;
		byte[] buffer = new byte[COPY_BUFFER];
		try (InputStream body = object.body()) {
			int read;
			while ((read = body.read(buffer)) > 0) {
				total += read;
				if (total > MAX_SOURCE_BYTES) {
					throw new ApiException(413, "MEDIA_TOO_LARGE", "Arquivo maior que o limite da miniatura.");
				}
				digest.update(buffer, 0, read);
			}
		}
		catch (IOException unreadable) {
			throw new ApiException(503, "MEDIA_STORAGE_UNAVAILABLE", "Armazenamento de midia indisponivel.");
		}
		if (total == 0) {
			throw new ApiException(422, "MEDIA_EMPTY", "Arquivo de midia vazio.");
		}
		return new SourceDigest(total, HexFormat.of().formatHex(digest.digest()));
	}

	private Declared parseDeclared(String output) {
		if (output == null || output.isBlank()) {
			return null;
		}
		try {
			JsonNode root = objectMapper.readTree(output);
			if (root == null || !root.isObject()) {
				return null;
			}
			String key = textOf(root, "resultKey");
			String sha = textOf(root, "resultSha256");
			JsonNode bytes = root.get("resultBytes");
			if (key == null || sha == null || bytes == null || !bytes.canConvertToLong()) {
				return null;
			}
			return new Declared(key, bytes.asLong(), sha);
		}
		catch (RuntimeException malformed) {
			return null;
		}
	}

	private static String textOf(JsonNode root, String field) {
		JsonNode value = root.get(field);
		return value == null || !value.isString() || value.asString().isBlank() ? null : value.asString();
	}

	private static String shortHash(String hash) {
		return hash == null ? "null" : hash.substring(0, Math.min(12, hash.length()));
	}

	private static MessageDigest sha256() {
		try {
			return MessageDigest.getInstance("SHA-256");
		}
		catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException("SHA-256 indisponivel", impossible);
		}
	}

	private record SourceDigest(long bytes, String sha256) {
	}

	private record Declared(String resultKey, long bytes, String sha256) {
	}

	/** Resultado medido na entrega do nó. */
	public record StoredResult(String mediaId, String resultKey, long bytes, String sha256) {
	}

	/** Corte do corpo no teto do resultado, com o tamanho medido disponível ao final da cópia. */
	static final class CountingInputStream extends FilterInputStream {

		private final long limit;
		private long count;

		CountingInputStream(InputStream in, long limit) {
			super(in);
			this.limit = limit;
		}

		@Override
		public int read() throws IOException {
			int value = super.read();
			if (value >= 0 && ++count > limit) {
				throw new OverBudget();
			}
			return value;
		}

		@Override
		public int read(byte[] buffer, int offset, int length) throws IOException {
			int read = super.read(buffer, offset, length);
			if (read > 0) {
				count += read;
				if (count > limit) {
					throw new OverBudget();
				}
			}
			return read;
		}

		long count() {
			return count;
		}

		static final class OverBudget extends IOException {
			OverBudget() {
				super("corpo acima do limite da miniatura");
			}
		}
	}
}

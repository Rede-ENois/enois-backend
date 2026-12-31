package com.socialcoisa.rede.network.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.socialcoisa.rede.shared.security.Hashes;
import com.socialcoisa.rede.shared.web.ApiException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * O que um nó {@code NODE_MEDIA} recebe quando o Control Plane designa
 * {@link TaskType#MEDIA_THUMBNAIL}.
 *
 * <p>Mesmo contrato do transcode ({@link MediaTranscodeSpec}): o payload diz <b>qual</b> objeto ler,
 * com que <b>tipo</b>, e contra que <b>tamanho e hash</b> o resultado é conferido. A receita mora
 * aqui, não no nó — o runtime executa exatamente estes argumentos.</p>
 *
 * <p>A miniatura é um JPEG de até 320 px no lado maior, sem ampliar a origem, extraído do primeiro
 * quadro (imagem ou vídeo). O resultado é sempre {@code image/jpeg}, escrito em
 * {@code <mediaId>/file.thumb.jpg}.</p>
 */
public record MediaThumbnailSpec(String mediaId, String sourceKey, String mimeType, long sourceBytes,
		String sourceSha256, String resultKey, long resultBudgetBytes) {

	/** Tipos de origem que têm miniatura: imagens raster e os vídeos aceitos no upload. */
	public static final Set<String> THUMBNAILABLE_TYPES = Set.of("image/jpeg", "image/png", "image/webp", "image/gif",
		"video/mp4", "video/quicktime", "video/webm");

	/** Resultado é sempre JPEG: um formato só para o front não precisar escolher decoder. */
	public static final String RESULT_MIME = "image/jpeg";

	/** Alvo da miniatura: 320 px no lado maior, sem upscale. */
	public static final String SCALE_FILTER =
		"scale=w='if(gt(iw,ih),min(320,iw),-2)':h='if(gt(iw,ih),-2,min(320,ih))'";

	/** Demuxer fixo por tipo: o conteúdo do arquivo não escolhe o que o ffmpeg abre. */
	private static final Map<String, String> DEMUXERS = Map.of(
		"image/jpeg", "jpeg_pipe",
		"image/png", "png_pipe",
		"image/webp", "webp_pipe",
		"image/gif", "gif",
		"video/mp4", "mov",
		"video/quicktime", "mov",
		"video/webm", "matroska");

	public MediaThumbnailSpec {
		if (mediaId == null || mediaId.isBlank() || sourceKey == null || sourceKey.isBlank()
				|| resultKey == null || resultKey.isBlank()) {
			throw new IllegalArgumentException("Spec de miniatura sem chave de objeto.");
		}
		if (mimeType == null || !THUMBNAILABLE_TYPES.contains(mimeType.trim().toLowerCase(Locale.ROOT))) {
			throw new IllegalArgumentException("Tipo de midia sem miniatura: " + mimeType);
		}
		if (sourceBytes <= 0 || resultBudgetBytes <= 0) {
			throw new IllegalArgumentException("Spec de miniatura com tamanho invalido.");
		}
		if (sourceSha256 == null || !sourceSha256.trim().toLowerCase(Locale.ROOT).matches("[0-9a-f]{64}")) {
			throw new IllegalArgumentException("Spec de miniatura sem hash sha256 valido.");
		}
	}

	/** Canon coberto pelo hash: identidade da receita, independente de quem executa. */
	public static String canon(String mimeType, String sourceKey) {
		return "{\"type\":\"" + mimeType.trim().toLowerCase(Locale.ROOT) + "\",\"sourceKey\":\"" + sourceKey.trim()
			+ "\"}";
	}

	public static String canonHash(String mimeType, String sourceKey) {
		return Hashes.sha256Hex(canon(mimeType, sourceKey));
	}

	/** Onde o resultado é gravado. Derivado do mediaId: o nó não escolhe destino. */
	public static String resultKeyFor(String mediaId) {
		return mediaId + "/file.thumb.jpg";
	}

	/**
	 * A invocação da miniatura, idêntica à do runtime. {@code -protocol_whitelist file} e os caminhos
	 * absolutos impedem o conteúdo de decidir o que o ffmpeg abre.
	 */
	public List<String> thumbnailArgs(String ffmpegPath, String inputPath, String outputPath) {
		String type = mimeType.trim().toLowerCase(Locale.ROOT);
		String demuxer = DEMUXERS.get(type);
		List<String> args = new ArrayList<>(List.of(ffmpegPath, "-hide_banner", "-nostdin", "-loglevel", "error",
			"-y", "-protocol_whitelist", "file", "-f", demuxer, "-i", "file:" + inputPath, "-map", "0:v:0", "-an",
			"-sn", "-dn", "-map_metadata", "-1", "-map_chapters", "-1", "-frames:v", "1", "-vf", SCALE_FILTER,
			"-c:v", "mjpeg", "-q:v", "5", "-threads", "2", "-f", "mjpeg", "file:" + outputPath));
		return List.copyOf(args);
	}

	/** Lê o payload; qualquer campo ausente ou fora da faixa é {@code TASK_PAYLOAD_INVALID} (400). */
	public static MediaThumbnailSpec parse(String payload, ObjectMapper objectMapper) {
		JsonNode root;
		try {
			root = objectMapper.readTree(payload == null ? "null" : payload);
		}
		catch (RuntimeException malformed) {
			throw invalid();
		}
		if (root == null || !root.isObject()) {
			throw invalid();
		}
		String mediaId = text(root, "mediaId");
		String mimeType = text(root, "mimeType");
		String resultKey = text(root, "resultKey");
		if (!resultKeyFor(mediaId).equals(resultKey)) {
			// Destino fora do padrão do mediaId é payload adulterado e viraria escrita arbitrária.
			throw invalid();
		}
		try {
			return new MediaThumbnailSpec(mediaId, text(root, "sourceKey"), mimeType,
				root.get("sourceBytes").asLong(), text(root, "sourceSha256"), resultKey,
				root.get("resultBudgetBytes").asLong());
		}
		catch (RuntimeException invalid) {
			throw invalid();
		}
	}

	private static ApiException invalid() {
		return new ApiException(400, "TASK_PAYLOAD_INVALID", "Payload da tarefa de miniatura invalido.");
	}

	private static String text(JsonNode root, String field) {
		JsonNode value = root.get(field);
		if (value == null || !value.isString() || value.asString().isBlank()) {
			throw invalid();
		}
		return value.asString();
	}
}

package com.socialcoisa.rede.media.application;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

import org.springframework.stereotype.Component;

import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Technical integrity checks that run before moderation and storage.
 *
 * <p>They are deliberately separate from the NSFW classification: the declared MIME type must
 * match the file signature (magic bytes), image headers must be decodable and dimensions must
 * fit the same pixel budget used by the classifier. Checking the header first rejects
 * decompression bombs without allocating the bitmap.</p>
 */
@Component
public class MediaContentValidator {

	/** Limite por lado, além do teto total de pixels ({@link ImageDecoding#MAX_PIXELS}). */
	public static final int MAX_IMAGE_DIMENSION = 16_384;

	/**
	 * Valida assinatura e cabeçalho de imagens/PDF. Vídeo e áudio são validados pelo ffmpeg na
	 * sanitização (o container pode ter cabeçalhos variados que o decoder resolve com precisão).
	 */
	public void validate(byte[] data, String declaredMime) {
		if (data == null || data.length == 0) {
			throw new ApiException(400, "MEDIA_CONTENT_INVALID", "Arquivo vazio ou ilegivel.");
		}
		String mime = normalize(declaredMime);
		if (mime.startsWith("image/")) {
			validateImage(data, mime);
			return;
		}
		if ("application/pdf".equals(mime) && !startsWith(data, "%PDF-".getBytes(StandardCharsets.US_ASCII))) {
			throw new ApiException(400, "MEDIA_CONTENT_INVALID",
				"O conteudo do arquivo nao corresponde ao tipo informado.");
		}
	}

	private void validateImage(byte[] data, String mime) {
		if ("image/svg+xml".equals(mime)) {
			String head = new String(data, 0, Math.min(data.length, 512), StandardCharsets.UTF_8)
				.replace("\uFEFF", "").stripLeading();
			if (!head.startsWith("<svg") && !head.startsWith("<?xml") && !head.contains("<svg")) {
				throw new ApiException(400, "MEDIA_CONTENT_INVALID",
					"O conteudo do arquivo nao corresponde ao tipo informado.");
			}
			return;
		}
		if (!matchesImageSignature(data, mime)) {
			throw new ApiException(400, "MEDIA_CONTENT_INVALID",
				"O conteudo do arquivo nao corresponde ao tipo informado.");
		}
		try {
			ImageDecoding.Dimensions dimensions = dimensionsOf(data, mime);
			if (dimensions == null || dimensions.width() <= 0 || dimensions.height() <= 0) {
				throw new ApiException(400, "MEDIA_CONTENT_INVALID", "Nao foi possivel ler a imagem enviada.");
			}
			long pixels = (long) dimensions.width() * dimensions.height();
			if (dimensions.width() > MAX_IMAGE_DIMENSION || dimensions.height() > MAX_IMAGE_DIMENSION
					|| pixels > ImageDecoding.MAX_PIXELS) {
				throw new ApiException(413, "MEDIA_DIMENSIONS_TOO_LARGE",
					"A imagem excede o limite de dimensoes permitido.");
			}
		}
		catch (IOException failure) {
			throw new ApiException(400, "MEDIA_CONTENT_INVALID", "Imagem corrompida ou ilegivel.");
		}
	}

	static boolean matchesImageSignature(byte[] data, String mime) {
		return switch (mime) {
			case "image/jpeg", "image/jpg" -> data.length >= 3 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8
				&& (data[2] & 0xFF) == 0xFF;
			case "image/png" -> startsWith(data, new byte[] { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n' });
			case "image/gif" -> startsWith(data, "GIF87a".getBytes(StandardCharsets.US_ASCII))
				|| startsWith(data, "GIF89a".getBytes(StandardCharsets.US_ASCII));
			case "image/webp" -> data.length >= 12 && startsWith(data, "RIFF".getBytes(StandardCharsets.US_ASCII))
				&& matchesAt(data, 8, "WEBP".getBytes(StandardCharsets.US_ASCII));
			case "image/avif" -> data.length >= 12 && matchesAt(data, 4, "ftyp".getBytes(StandardCharsets.US_ASCII))
				&& (matchesAt(data, 8, "avif".getBytes(StandardCharsets.US_ASCII))
					|| matchesAt(data, 8, "avis".getBytes(StandardCharsets.US_ASCII))
					|| matchesAt(data, 8, "mif1".getBytes(StandardCharsets.US_ASCII)));
			default -> false;
		};
	}

	private static boolean startsWith(byte[] data, byte[] prefix) {
		return matchesAt(data, 0, prefix);
	}

	private static boolean matchesAt(byte[] data, int offset, byte[] expected) {
		if (data.length < offset + expected.length) {
			return false;
		}
		for (int i = 0; i < expected.length; i++) {
			if (data[offset + i] != expected[i]) {
				return false;
			}
		}
		return true;
	}

	private static String normalize(String contentType) {
		if (contentType == null) {
			return "";
		}
		String type = contentType.trim().toLowerCase(Locale.ROOT);
		int semicolon = type.indexOf(';');
		return semicolon >= 0 ? type.substring(0, semicolon).trim() : type;
	}

	/**
	 * O ImageIO do JDK nao le WebP/AVIF. O cabecalho desses formatos traz as dimensoes nos
	 * primeiros bytes, entao lemos direto do container sem decodificar os pixels.
	 */
	private static ImageDecoding.Dimensions dimensionsOf(byte[] data, String mime) throws IOException {
		if ("image/webp".equals(mime)) {
			return webpDimensions(data);
		}
		if ("image/avif".equals(mime)) {
			return avifDimensions(data);
		}
		return ImageDecoding.displayDimensions(data);
	}

	static ImageDecoding.Dimensions webpDimensions(byte[] data) {
		if (data.length < 16 || !matchesAt(data, 12, new byte[] { 'V', 'P', '8' })) {
			return null;
		}
		String chunk = new String(data, 12, 4, StandardCharsets.US_ASCII);
		if ("VP8X".equals(chunk)) {
			if (data.length < 30) {
				return null;
			}
			int width = 1 + (data[24] & 0xFF) + ((data[25] & 0xFF) << 8) + ((data[26] & 0xFF) << 16);
			int height = 1 + (data[27] & 0xFF) + ((data[28] & 0xFF) << 8) + ((data[29] & 0xFF) << 16);
			return new ImageDecoding.Dimensions(width, height);
		}
		if ("VP8 ".equals(chunk)) {
			if (data.length < 30 || (data[23] & 0xFF) != 0x9D || (data[24] & 0xFF) != 0x01
					|| (data[25] & 0xFF) != 0x2A) {
				return null;
			}
			int width = ((data[26] & 0xFF) | ((data[27] & 0xFF) << 8)) & 0x3FFF;
			int height = ((data[28] & 0xFF) | ((data[29] & 0xFF) << 8)) & 0x3FFF;
			return new ImageDecoding.Dimensions(width, height);
		}
		if ("VP8L".equals(chunk)) {
			if (data.length < 25 || (data[20] & 0xFF) != 0x2F) {
				return null;
			}
			int bits = (data[21] & 0xFF) | ((data[22] & 0xFF) << 8) | ((data[23] & 0xFF) << 16)
				| ((data[24] & 0xFF) << 24);
			int width = (bits & 0x3FFF) + 1;
			int height = ((bits >>> 14) & 0x3FFF) + 1;
			return new ImageDecoding.Dimensions(width, height);
		}
		return null;
	}

	static ImageDecoding.Dimensions avifDimensions(byte[] data) {
		byte[] marker = "ispe".getBytes(StandardCharsets.US_ASCII);
		int limit = Math.min(data.length - 16, 256 * 1024);
		for (int i = 4; i <= limit; i++) {
			if (data[i] == marker[0] && data[i + 1] == marker[1] && data[i + 2] == marker[2]
					&& data[i + 3] == marker[3]) {
				// box type seguido de version/flags (4 bytes), largura e altura big-endian (4+4)
				int width = readIntBigEndian(data, i + 8);
				int height = readIntBigEndian(data, i + 12);
				if (width > 0 && height > 0) {
					return new ImageDecoding.Dimensions(width, height);
				}
			}
		}
		return null;
	}

	private static int readIntBigEndian(byte[] data, int offset) {
		if (offset < 0 || offset + 4 > data.length) {
			return -1;
		}
		return ((data[offset] & 0xFF) << 24) | ((data[offset + 1] & 0xFF) << 16)
			| ((data[offset + 2] & 0xFF) << 8) | (data[offset + 3] & 0xFF);
	}
}

package com.socialcoisa.rede.media.application;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.shared.web.ApiException;

@Tag("critico")
class MediaContentValidatorTests {

	private final MediaContentValidator validator = new MediaContentValidator();

	@Test
	void acceptsRealImagesAndPdf() throws Exception {
		assertThatCode(() -> validator.validate(image("jpg"), "image/jpeg")).doesNotThrowAnyException();
		assertThatCode(() -> validator.validate(image("png"), "image/png")).doesNotThrowAnyException();
		assertThatCode(() -> validator.validate(image("gif"), "image/gif")).doesNotThrowAnyException();
		assertThatCode(() -> validator.validate(image("jpg"), "image/jpg")).doesNotThrowAnyException();
		assertThatCode(() -> validator.validate(pngHeader(640, 480), "image/png")).doesNotThrowAnyException();
		assertThatCode(() -> validator.validate(webpVp8x(800, 600), "image/webp")).doesNotThrowAnyException();
		assertThatCode(() -> validator.validate(webpVp8l(320, 240), "image/webp")).doesNotThrowAnyException();
		assertThatCode(() -> validator.validate(avifWithIspe(1280, 720), "image/avif")).doesNotThrowAnyException();
		assertThatCode(() -> validator.validate("%PDF-1.7\n".getBytes(StandardCharsets.US_ASCII), "application/pdf"))
			.doesNotThrowAnyException();
		assertThatCode(() -> validator.validate("<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes(StandardCharsets.UTF_8),
			"image/svg+xml")).doesNotThrowAnyException();
	}

	@Test
	void rejectsContentWhoseSignatureDoesNotMatchTheDeclaredType() throws Exception {
		byte[] html = "<html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8);
		for (String mime : new String[] { "image/jpeg", "image/png", "image/gif", "image/webp", "image/avif" }) {
			assertThatThrownBy(() -> validator.validate(html, mime))
				.isInstanceOf(ApiException.class)
				.extracting("code").isEqualTo("MEDIA_CONTENT_INVALID");
		}
		assertThatThrownBy(() -> validator.validate(image("png"), "image/jpeg"))
			.isInstanceOf(ApiException.class)
			.extracting("code").isEqualTo("MEDIA_CONTENT_INVALID");
		assertThatThrownBy(() -> validator.validate("nao-e-pdf".getBytes(StandardCharsets.UTF_8), "application/pdf"))
			.isInstanceOf(ApiException.class)
			.extracting("code").isEqualTo("MEDIA_CONTENT_INVALID");
	}

	@Test
	void rejectsMalformedSvgAndEmptyFiles() {
		assertThatThrownBy(() -> validator.validate("<html/>".getBytes(StandardCharsets.UTF_8), "image/svg+xml"))
			.isInstanceOf(ApiException.class)
			.extracting("code").isEqualTo("MEDIA_CONTENT_INVALID");
		assertThatThrownBy(() -> validator.validate(new byte[0], "image/png"))
			.isInstanceOf(ApiException.class)
			.extracting("code").isEqualTo("MEDIA_CONTENT_INVALID");
	}

	@Test
	void rejectsDimensionBombsFromTheHeaderWithoutDecodingPixels() {
		// PNG válido no cabeçalho, com 20.000 x 20.000 pixels declarados: o bitmap nunca é alocado.
		byte[] bomb = pngHeader(20_000, 20_000);
		assertThatThrownBy(() -> validator.validate(bomb, "image/png"))
			.isInstanceOf(ApiException.class)
			.extracting("code", "status").containsExactly("MEDIA_DIMENSIONS_TOO_LARGE", 413);

		byte[] wide = pngHeader(20_000, 10);
		assertThatThrownBy(() -> validator.validate(wide, "image/png"))
			.isInstanceOf(ApiException.class)
			.extracting("code", "status").containsExactly("MEDIA_DIMENSIONS_TOO_LARGE", 413);

		byte[] webpBomb = webpVp8x(20_000, 20_000);
		assertThatThrownBy(() -> validator.validate(webpBomb, "image/webp"))
			.isInstanceOf(ApiException.class)
			.extracting("code", "status").containsExactly("MEDIA_DIMENSIONS_TOO_LARGE", 413);

		byte[] avifBomb = avifWithIspe(20_000, 20_000);
		assertThatThrownBy(() -> validator.validate(avifBomb, "image/avif"))
			.isInstanceOf(ApiException.class)
			.extracting("code", "status").containsExactly("MEDIA_DIMENSIONS_TOO_LARGE", 413);
	}

	@Test
	void rejectsTruncatedImageHeaders() {
		byte[] png = pngHeader(10, 10);
		byte[] truncated = Arrays.copyOf(png, 16);
		assertThatThrownBy(() -> validator.validate(truncated, "image/png"))
			.isInstanceOf(ApiException.class)
			.extracting("code").isEqualTo("MEDIA_CONTENT_INVALID");
	}

	private static byte[] image(String format) throws Exception {
		BufferedImage image = new BufferedImage(12, 8, BufferedImage.TYPE_INT_RGB);
		image.setRGB(3, 4, 0x336699);
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ImageIO.write(image, format, out);
		return out.toByteArray();
	}

	/** PNG mínimo só com assinatura + IHDR (dimensões), suficiente para leitura de cabeçalho. */
	private static byte[] pngHeader(int width, int height) {
		byte[] header = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n',
			0, 0, 0, 13, 'I', 'H', 'D', 'R',
			(byte) (width >>> 24), (byte) (width >>> 16), (byte) (width >>> 8), (byte) width,
			(byte) (height >>> 24), (byte) (height >>> 16), (byte) (height >>> 8), (byte) height,
			8, 2, 0, 0, 0, 0, 0, 0, 0 };
		return header;
	}

	private static byte[] webpVp8x(int width, int height) {
		byte[] data = new byte[30];
		System.arraycopy("RIFF".getBytes(StandardCharsets.US_ASCII), 0, data, 0, 4);
		System.arraycopy("WEBP".getBytes(StandardCharsets.US_ASCII), 0, data, 8, 4);
		System.arraycopy("VP8X".getBytes(StandardCharsets.US_ASCII), 0, data, 12, 4);
		int w = width - 1;
		int h = height - 1;
		data[24] = (byte) w;
		data[25] = (byte) (w >>> 8);
		data[26] = (byte) (w >>> 16);
		data[27] = (byte) h;
		data[28] = (byte) (h >>> 8);
		data[29] = (byte) (h >>> 16);
		return data;
	}

	private static byte[] webpVp8l(int width, int height) {
		byte[] data = new byte[25];
		System.arraycopy("RIFF".getBytes(StandardCharsets.US_ASCII), 0, data, 0, 4);
		System.arraycopy("WEBP".getBytes(StandardCharsets.US_ASCII), 0, data, 8, 4);
		System.arraycopy("VP8L".getBytes(StandardCharsets.US_ASCII), 0, data, 12, 4);
		data[20] = 0x2F;
		int bits = (width - 1) | ((height - 1) << 14);
		data[21] = (byte) bits;
		data[22] = (byte) (bits >>> 8);
		data[23] = (byte) (bits >>> 16);
		data[24] = (byte) (bits >>> 24);
		return data;
	}

	private static byte[] avifWithIspe(int width, int height) {
		byte[] ftyp = { 0, 0, 0, 20, 'f', 't', 'y', 'p', 'a', 'v', 'i', 'f', 0, 0, 0, 0,
			'm', 'i', 'f', '1' };
		byte[] ispe = { 0, 0, 0, 20, 'i', 's', 'p', 'e', 0, 0, 0, 0,
			(byte) (width >>> 24), (byte) (width >>> 16), (byte) (width >>> 8), (byte) width,
			(byte) (height >>> 24), (byte) (height >>> 16), (byte) (height >>> 8), (byte) height };
		byte[] out = new byte[ftyp.length + ispe.length];
		System.arraycopy(ftyp, 0, out, 0, ftyp.length);
		System.arraycopy(ispe, 0, out, ftyp.length, ispe.length);
		return out;
	}
}

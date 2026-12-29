package com.socialcoisa.rede.network.domain;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECFieldFp;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;

/**
 * Chave pública de um dispositivo de navegador: ECDSA P-256 em JWK público.
 *
 * <p>É a identidade criptográfica do nó {@code BROWSER}. O navegador gera o par com chave privada
 * <b>não exportável</b> (WebCrypto) e manda só a pública; a posse é provada por assinatura sobre
 * um desafio de uso único do Control Plane. O thumbprint é o JWK Thumbprint da RFC 7638 — a
 * identidade estável da chave, nunca um UUID de localStorage.</p>
 *
 * <p>Assinaturas seguem o formato do WebCrypto: ECDSA P-256 com SHA-256 e {@code r||s} de 64
 * bytes (P1363), em base64url sem padding. Aceitar só esse formato evita duas codificações para a
 * mesma prova e recusa assinatura ambígua (DER com inteiros de tamanho variável).</p>
 */
public final class BrowserDeviceKey {

	private static final String CURVE = "P-256";
	private static final int COORDINATE_BYTES = 32;
	private static final int P1363_SIGNATURE_BYTES = 64;
	private static final ECParameterSpec P256_PARAMS = loadP256();

	private final String x;
	private final String y;
	private final String thumbprint;
	private final PublicKey publicKey;

	private BrowserDeviceKey(String x, String y) {
		if (x == null || y == null || x.isBlank() || y.isBlank()) {
			throw new IllegalArgumentException("Coordenadas da chave publica ausentes.");
		}
		byte[] xBytes = decodeCoordinate(x, "x");
		byte[] yBytes = decodeCoordinate(y, "y");
		try {
			BigInteger xInt = new BigInteger(1, xBytes);
			BigInteger yInt = new BigInteger(1, yBytes);
			BigInteger p = ((ECFieldFp) P256_PARAMS.getCurve().getField()).getP();
			if (xInt.compareTo(p) >= 0 || yInt.compareTo(p) >= 0) {
				throw new IllegalArgumentException("Coordenada fora do corpo da curva P-256.");
			}
			BigInteger lhs = yInt.multiply(yInt).mod(p);
			BigInteger rhs = xInt.multiply(xInt).multiply(xInt)
				.add(P256_PARAMS.getCurve().getA().multiply(xInt))
				.add(P256_PARAMS.getCurve().getB())
				.mod(p);
			if (!lhs.equals(rhs)) {
				throw new IllegalArgumentException("Ponto nao pertence a curva P-256.");
			}
			KeyFactory factory = KeyFactory.getInstance("EC");
			this.publicKey = factory.generatePublic(new ECPublicKeySpec(new ECPoint(xInt, yInt), P256_PARAMS));
		}
		catch (GeneralSecurityException exception) {
			throw new IllegalArgumentException("Chave publica EC invalida.", exception);
		}
		this.x = encodeCoordinate(xBytes);
		this.y = encodeCoordinate(yBytes);
		this.thumbprint = computeThumbprint(this.x, this.y);
	}

	/**
	 * Lê o JWK público vindo do navegador. Chave privada ({@code d}) na resposta é recusada: o
	 * contrato inteiro existe para que ela nunca saia do dispositivo.
	 */
	public static BrowserDeviceKey fromJwk(Map<String, ?> jwk) {
		if (jwk == null) {
			throw new IllegalArgumentException("JWK publica ausente.");
		}
		if (jwk.containsKey("d") || jwk.containsKey("privateKey")) {
			throw new IllegalArgumentException("Chave privada nunca pode ser enviada ao Control Plane.");
		}
		if (!"EC".equals(jwk.get("kty"))) {
			throw new IllegalArgumentException("Tipo de chave nao suportado: use EC P-256.");
		}
		if (!CURVE.equals(jwk.get("crv"))) {
			throw new IllegalArgumentException("Curva nao suportada: use P-256.");
		}
		Object x = jwk.get("x");
		Object y = jwk.get("y");
		if (!(x instanceof String sx) || !(y instanceof String sy)) {
			throw new IllegalArgumentException("Coordenadas x/y ausentes no JWK.");
		}
		return new BrowserDeviceKey(sx, sy);
	}

	/** Reconstrói a chave a partir do que o Control Plane persistiu (coordenadas validadas). */
	public static BrowserDeviceKey fromCoordinates(String x, String y) {
		return new BrowserDeviceKey(x, y);
	}

	public String x() {
		return x;
	}

	public String y() {
		return y;
	}

	/** JWK Thumbprint RFC 7638 (SHA-256, base64url sem padding). */
	public String thumbprint() {
		return thumbprint;
	}

	/** JWK público canônico (sem campos privados), com os membros obrigatórios da RFC 7517. */
	public Map<String, String> publicJwk() {
		return Map.of("kty", "EC", "crv", CURVE, "x", x, "y", y);
	}

	/**
	 * Confere uma assinatura P1363 (64 bytes) em base64url sobre o payload em UTF-8. Qualquer
	 * entrada malformada é "não confere" — nunca exceção que vaze detalhe de chave.
	 */
	public boolean verify(String payload, String signatureBase64Url) {
		if (payload == null || signatureBase64Url == null || signatureBase64Url.isBlank()) {
			return false;
		}
		byte[] signature = decodeSignature(signatureBase64Url.trim());
		if (signature == null || signature.length != P1363_SIGNATURE_BYTES) {
			return false;
		}
		try {
			Signature verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
			verifier.initVerify(publicKey);
			verifier.update(payload.getBytes(StandardCharsets.UTF_8));
			return verifier.verify(signature);
		}
		catch (GeneralSecurityException exception) {
			return false;
		}
	}

	/** Representação pública da chave para logs e respostas: nunca inclui segredo. */
	public String publicKeyBase64() {
		return publicKey instanceof ECPublicKey ec ? encodeCoordinate(ec.getW().getAffineX()) : x;
	}

	private static byte[] decodeCoordinate(String value, String axis) {
		byte[] decoded;
		try {
			decoded = Base64.getUrlDecoder().decode(value);
		}
		catch (IllegalArgumentException invalid) {
			throw new IllegalArgumentException("Coordenada " + axis + " nao e base64url.");
		}
		if (decoded.length != COORDINATE_BYTES) {
			throw new IllegalArgumentException("Coordenada " + axis + " deve ter 32 bytes.");
		}
		return decoded;
	}

	private static String encodeCoordinate(byte[] raw) {
		byte[] fixed = raw;
		if (raw.length < COORDINATE_BYTES) {
			fixed = Arrays.copyOf(raw, COORDINATE_BYTES);
			System.arraycopy(raw, 0, fixed, COORDINATE_BYTES - raw.length, raw.length);
		}
		return Base64.getUrlEncoder().withoutPadding().encodeToString(fixed);
	}

	private static String encodeCoordinate(BigInteger value) {
		byte[] raw = value.toByteArray();
		if (raw.length > COORDINATE_BYTES && raw[0] == 0) {
			raw = Arrays.copyOfRange(raw, raw.length - COORDINATE_BYTES, raw.length);
		}
		return encodeCoordinate(raw);
	}

	private static byte[] decodeSignature(String encoded) {
		try {
			byte[] decoded = Base64.getUrlDecoder().decode(encoded);
			if (decoded.length == P1363_SIGNATURE_BYTES) {
				return decoded;
			}
		}
		catch (IllegalArgumentException ignored) {
			// tenta o alfabeto padrão abaixo
		}
		try {
			return Base64.getDecoder().decode(encoded);
		}
		catch (IllegalArgumentException invalid) {
			return null;
		}
	}

	private static String computeThumbprint(String x, String y) {
		// Membros em ordem lexicográfica, sem espaços — a forma exigida pela RFC 7638 §3.2.
		String canonical = "{\"crv\":\"" + CURVE + "\",\"kty\":\"EC\",\"x\":\"" + x + "\",\"y\":\"" + y + "\"}";
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
			return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
		}
		catch (GeneralSecurityException exception) {
			throw new IllegalStateException("SHA-256 indisponivel", exception);
		}
	}

	private static ECParameterSpec loadP256() {
		try {
			AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
			parameters.init(new ECGenParameterSpec("secp256r1"));
			return parameters.getParameterSpec(ECParameterSpec.class);
		}
		catch (GeneralSecurityException exception) {
			throw new ExceptionInInitializerError(exception);
		}
	}
}

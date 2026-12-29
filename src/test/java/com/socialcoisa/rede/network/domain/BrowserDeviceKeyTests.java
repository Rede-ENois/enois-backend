package com.socialcoisa.rede.network.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * Identidade criptográfica do dispositivo BROWSER: JWK público EC P-256, thumbprint RFC 7638 e
 * verificação de assinatura P1363. O que estes testes travam é o contrato que o navegador precisa
 * reproduzir com WebCrypto — e as formas de assinatura ambígua ou chave privada que não podem
 * entrar.
 */
class BrowserDeviceKeyTests {

	@Test
	void jwk_publico_gera_thumbprint_estavel_e_verifica_assinatura_p1363() throws Exception {
		KeyPair keyPair = newP256();
		Map<String, Object> jwk = publicJwk(keyPair);
		BrowserDeviceKey key = BrowserDeviceKey.fromJwk(jwk);
		BrowserDeviceKey again = BrowserDeviceKey.fromJwk(publicJwk(newP256(keyPair)));

		assertEquals(key.thumbprint(), again.thumbprint());
		assertEquals(key.x(), again.x());
		assertEquals("EC", key.publicJwk().get("kty"));
		assertEquals("P-256", key.publicJwk().get("crv"));
		// RFC 7638: thumbprint é base64url sem padding de SHA-256 (32 bytes -> 43 chars).
		assertEquals(43, key.thumbprint().length());
		assertFalse(key.thumbprint().contains("="));

		String payload = "enois-browser-node:v1\npurpose=REGISTER\nnonce=abc";
		String signature = sign(keyPair, payload);
		assertTrue(key.verify(payload, signature));
		assertFalse(key.verify(payload + "x", signature));
		assertFalse(key.verify(payload, signature.substring(0, signature.length() - 2)));
	}

	/** DER (o formato padrão do JCA) não é aceito: só P1363 de 64 bytes, o que o WebCrypto emite. */
	@Test
	void assinatura_der_nao_e_aceita() throws Exception {
		KeyPair keyPair = newP256();
		BrowserDeviceKey key = BrowserDeviceKey.fromJwk(publicJwk(keyPair));
		String payload = "enois-browser-node:v1";
		Signature der = Signature.getInstance("SHA256withECDSA");
		der.initSign(keyPair.getPrivate());
		der.update(payload.getBytes(StandardCharsets.UTF_8));
		String derSignature = Base64.getUrlEncoder().withoutPadding().encodeToString(der.sign());
		assertFalse(key.verify(payload, derSignature));
	}

	@Test
	void chave_privada_ou_curva_errada_e_recusada() throws Exception {
		KeyPair keyPair = newP256();
		Map<String, Object> withPrivate = new HashMap<>(publicJwk(keyPair));
		withPrivate.put("d", "segredo-nunca-sai-do-dispositivo");
		assertThrows(IllegalArgumentException.class, () -> BrowserDeviceKey.fromJwk(withPrivate));

		Map<String, Object> wrongCurve = new HashMap<>(publicJwk(keyPair));
		wrongCurve.put("crv", "P-384");
		assertThrows(IllegalArgumentException.class, () -> BrowserDeviceKey.fromJwk(wrongCurve));

		Map<String, Object> wrongType = new HashMap<>(publicJwk(keyPair));
		wrongType.put("kty", "RSA");
		assertThrows(IllegalArgumentException.class, () -> BrowserDeviceKey.fromJwk(wrongType));

		Map<String, Object> missing = new HashMap<>();
		missing.put("kty", "EC");
		missing.put("crv", "P-256");
		assertThrows(IllegalArgumentException.class, () -> BrowserDeviceKey.fromJwk(missing));
	}

	@Test
	void ponto_fora_da_curva_e_coordenada_curta_sao_recusados() throws Exception {
		KeyPair keyPair = newP256();
		Map<String, Object> offCurve = new HashMap<>(publicJwk(keyPair));
		String x = (String) offCurve.get("x");
		byte[] tampered = Base64.getUrlDecoder().decode(x);
		tampered[tampered.length - 1] ^= 0x01;
		offCurve.put("x", Base64.getUrlEncoder().withoutPadding().encodeToString(tampered));
		assertThrows(IllegalArgumentException.class, () -> BrowserDeviceKey.fromJwk(offCurve));

		Map<String, Object> shortCoord = new HashMap<>(publicJwk(keyPair));
		shortCoord.put("x", "AAAA");
		assertThrows(IllegalArgumentException.class, () -> BrowserDeviceKey.fromJwk(shortCoord));
	}

	@Test
	void node_kind_default_e_server_e_browser_nunca_opera_no_scheduler() {
		Set<NodeProfile> profiles = Set.of(NodeProfile.NODE_WORKER);
		NetworkNode server = new NetworkNode("srv_1", "Servidor", "user-1", NodeStatus.ACTIVE, profiles,
			"BR", "BR", "1.0", null, 4, 8192, 1000, 100, null, null, null, null, null, null, null, null, null,
			null, null, null, 0, null, null, null, List.of());
		assertEquals(NodeKind.SERVER, server.nodeKind());
		assertTrue(server.canOperate());
		assertFalse(server.isBrowser());

		NetworkNode browser = new NetworkNode("nb_1", "Navegador", "user-1", NodeStatus.ACTIVE, profiles,
			null, null, null, null, 0, 0, 0, 0, null, null, null, null, null, null, null, null, null,
			null, null, null, 0, null, null, null, null, NodeKind.BROWSER);
		assertTrue(browser.isBrowser());
		assertFalse(browser.canOperate());
		assertFalse(browser.accepts(TaskType.EDGE_CACHE, DataClass.PUBLIC));
	}
	private static KeyPair newP256() throws Exception {
		KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
		generator.initialize(new ECGenParameterSpec("secp256r1"));
		return generator.generateKeyPair();
	}

	/** Reaproveita o material público do par original (só as coordenadas importam para o JWK). */
	private static KeyPair newP256(KeyPair source) throws Exception {
		return new KeyPair(source.getPublic(), source.getPrivate());
	}

	private static Map<String, Object> publicJwk(KeyPair pair) {
		ECPublicKey publicKey = (ECPublicKey) pair.getPublic();
		Map<String, Object> jwk = new HashMap<>();
		jwk.put("kty", "EC");
		jwk.put("crv", "P-256");
		jwk.put("x", coordinate(publicKey.getW().getAffineX()));
		jwk.put("y", coordinate(publicKey.getW().getAffineY()));
		return jwk;
	}

	private static String coordinate(BigInteger value) {
		byte[] raw = value.toByteArray();
		if (raw.length > 32 && raw[0] == 0) {
			raw = Arrays.copyOfRange(raw, raw.length - 32, raw.length);
		}
		byte[] fixed = new byte[32];
		System.arraycopy(raw, 0, fixed, 32 - raw.length, raw.length);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(fixed);
	}

	private static String sign(KeyPair pair, String payload) throws Exception {
		Signature signer = Signature.getInstance("SHA256withECDSAinP1363Format");
		signer.initSign(pair.getPrivate());
		signer.update(payload.getBytes(StandardCharsets.UTF_8));
		return Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());
	}
}

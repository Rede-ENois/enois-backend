package com.socialcoisa.rede.e2e.adapters.in.web;

import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.e2e.application.E2eKeyService;
import com.socialcoisa.rede.e2e.domain.ConversationKey;
import com.socialcoisa.rede.e2e.domain.UserKeypair;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/**
 * Endpoints E2E: gestão de keypairs e chaves de conversa.
 *
 * Controller fino: valida sessão e delega pro E2eKeyService. Nenhuma regra de negócio aqui.
 */
@RestController
class E2eKeyController {

	/** Teto de geracoes recifradas num envio: cada uma e um envelope de ate 8 KB. */
	private static final int MAX_REENCRYPT_BATCH = 50;

	private final E2eKeyService e2eKeys;
	private final CurrentUserResolver currentUserResolver;

	E2eKeyController(E2eKeyService e2eKeys, CurrentUserResolver currentUserResolver) {
		this.e2eKeys = e2eKeys;
		this.currentUserResolver = currentUserResolver;
	}

	@PostMapping("/e2e/keypair")
	Map<String, String> uploadKeypair(@RequestHeader("X-Session-Token") String sessionToken,
			@RequestBody KeypairRequest request) {
		String userId = currentUserResolver.resolve(sessionToken).id().value();
		String id = e2eKeys.uploadKeypair(userId, request.publicKey(), request.encryptedPrivateKey(),
			request.algorithm());
		return Map.of("id", id, "status", "ACTIVE");
	}

	@GetMapping("/e2e/keypair")
	KeypairView myKeypair(@RequestHeader("X-Session-Token") String sessionToken) {
		String userId = currentUserResolver.resolve(sessionToken).id().value();
		UserKeypair kp = e2eKeys.activeKeypair(userId)
			.orElseThrow(() -> new ApiException(404, "NO_KEYPAIR", "Nenhum keypair configurado."));
		return new KeypairView(kp.publicKey(), kp.encryptedPrivateKey(), kp.algorithm());
	}

	/**
	 * Historico de keypairs do proprio usuario, do mais recente pro mais antigo.
	 *
	 * Chaves de conversa e chaves por mensagem antigas foram cifradas com a chave publica de um
	 * keypair que ja nao esta ativo; so a privada daquele keypair as abre. Sem esse endpoint, trocar
	 * de keypair tornaria todas as mensagens anteriores ilegiveis.
	 */
	@GetMapping("/e2e/keypair/history")
	List<KeypairHistoryView> myKeypairHistory(@RequestHeader("X-Session-Token") String sessionToken) {
		String userId = currentUserResolver.resolve(sessionToken).id().value();
		return e2eKeys.keypairHistory(userId).stream()
			.map(kp -> new KeypairHistoryView(kp.id(), kp.publicKey(), kp.encryptedPrivateKey(),
				kp.algorithm(), kp.active(), kp.createdAt().toString()))
			.toList();
	}

	/**
	 * Recifra o historico inteiro com a senha nova, de uma vez.
	 *
	 * Uma troca ou um reset de senha muda o envelope de TODAS as geracoes: a ativa abre as mensagens
	 * de agora e as antigas so abrem com a privada da geracao da epoca. Recifrar so a ativa deixava o
	 * historico preso atras da senha antiga — e quem esqueceu a senha nunca mais abria o passado em
	 * outro aparelho. E o mesmo envio por geracao do {@code POST /e2e/keypair}; em lote para nao
	 * fazer um round-trip por geracao.
	 *
	 * <p>Contrato do lote: no maximo {@value #MAX_REENCRYPT_BATCH} envelopes por envio; acima disso
	 * o pedido INTEIRO volta 400 e nada e gravado. O servidor nao divide o lote — quem tem mais
	 * geracoes (o cliente) manda em lotes, de preferencia com a ativa no primeiro: cada lote e uma
	 * transacao propria, entao um lote que falha nao desfaz os anteriores e o proximo envio
	 * recomeca do que ficou. Publica desconhecida no lote e ignorada (nao derruba o resto).
	 */
	@PostMapping("/e2e/keypairs/reencrypt")
	Map<String, String> reencryptKeypairs(@RequestHeader("X-Session-Token") String sessionToken,
			@RequestBody List<KeypairRequest> requests) {
		String userId = currentUserResolver.resolve(sessionToken).id().value();
		if (requests == null || requests.size() > MAX_REENCRYPT_BATCH) {
			throw new ApiException(400, "INVALID_REQUEST",
				"Maximo " + MAX_REENCRYPT_BATCH + " keypairs por envio.");
		}
		e2eKeys.reencryptKeypairs(userId, requests.stream()
			.map(r -> new E2eKeyService.KeypairEnvelope(r.publicKey(), r.encryptedPrivateKey(),
				r.algorithm()))
			.toList());
		return Map.of("status", "REENCRYPTED");
	}

	@GetMapping("/e2e/keypair/{userId}")
	PublicKeyView userPublicKey(@RequestHeader("X-Session-Token") String sessionToken,
			@PathVariable String userId) {
		currentUserResolver.resolve(sessionToken);
		return e2eKeys.activeKeypair(userId)
			.map(kp -> new PublicKeyView(kp.publicKey(), kp.algorithm()))
			.orElse(new PublicKeyView(null, null));
	}

	@PostMapping("/e2e/keypairs/batch")
	Map<String, String> batchPublicKeys(@RequestHeader("X-Session-Token") String sessionToken,
			@RequestBody List<String> userIds) {
		currentUserResolver.resolve(sessionToken);
		if (userIds == null || userIds.size() > 50) {
			throw new ApiException(400, "INVALID_REQUEST", "Maximo 50 usuarios por batch.");
		}
		return e2eKeys.activePublicKeys(userIds);
	}

	@PostMapping("/e2e/conversations/{conversationId}/keys")
	Map<String, String> distributeKey(@RequestHeader("X-Session-Token") String sessionToken,
			@PathVariable String conversationId, @RequestBody List<ConversationKeyRequest> participants) {
		String callerId = currentUserResolver.resolve(sessionToken).id().value();
		e2eKeys.distributeConversationKey(callerId, conversationId,
			participants.stream()
				.map(p -> new E2eKeyService.ConversationKeyEntry(p.userId(), p.encryptedKey()))
				.toList());
		return Map.of("status", "DISTRIBUTED", "conversationId", conversationId);
	}

	@GetMapping("/e2e/conversations/{conversationId}/key")
	ConversationKeyView myConversationKey(@RequestHeader("X-Session-Token") String sessionToken,
			@PathVariable String conversationId) {
		String userId = currentUserResolver.resolve(sessionToken).id().value();
		ConversationKey ck = e2eKeys.conversationKey(conversationId, userId).orElse(null);
		if (ck == null) {
			return new ConversationKeyView(null, 0);
		}
		return new ConversationKeyView(ck.encryptedKey(), ck.keyVersion());
	}

	record KeypairRequest(String publicKey, String encryptedPrivateKey, String algorithm) {}
	record KeypairView(String publicKey, String encryptedPrivateKey, String algorithm) {}
	record KeypairHistoryView(String id, String publicKey, String encryptedPrivateKey, String algorithm,
			boolean active, String createdAt) {}
	record PublicKeyView(String publicKey, String algorithm) {}
	record ConversationKeyRequest(String userId, String encryptedKey) {}
	record ConversationKeyView(String encryptedKey, int keyVersion) {}
}

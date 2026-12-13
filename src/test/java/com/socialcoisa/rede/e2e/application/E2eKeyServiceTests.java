package com.socialcoisa.rede.e2e.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.e2e.application.port.out.ConversationParticipantReader;
import com.socialcoisa.rede.e2e.application.port.out.E2eKeyRepository;
import com.socialcoisa.rede.e2e.domain.ConversationKey;
import com.socialcoisa.rede.e2e.domain.UserKeypair;
import com.socialcoisa.rede.shared.web.ApiException;

/** Testes unitários do E2eKeyService sem Spring: in-memory fakes para os dois ports. */
class E2eKeyServiceTests {

	private InMemoryE2eKeyRepository keyRepo;
	private FakeParticipantReader participantReader;
	private E2eKeyService service;

	@BeforeEach
	void setUp() {
		keyRepo = new InMemoryE2eKeyRepository();
		participantReader = new FakeParticipantReader();
		service = new E2eKeyService(keyRepo, participantReader,
			Clock.fixed(Instant.parse("2026-11-05T00:00:00Z"), ZoneId.of("UTC")));
	}

	@Test
	void uploadKeypairDesativaAnteriorMasMantemHistorico() {
		service = new E2eKeyService(keyRepo, participantReader,
			Clock.fixed(Instant.parse("2026-11-05T00:00:00Z"), ZoneId.of("UTC")));
		String first = service.uploadKeypair("u1", "pub1", "priv1", "RSA-OAEP");
		assertThat(keyRepo.findActiveKeypair("u1")).isPresent();

		// Clock mais tarde pra ordem do historico ser deterministica (a coluna guarda segundos).
		service = new E2eKeyService(keyRepo, participantReader,
			Clock.fixed(Instant.parse("2026-11-05T00:01:00Z"), ZoneId.of("UTC")));
		String second = service.uploadKeypair("u1", "pub2", "priv2", null);
		assertThat(second).isNotEqualTo(first);
		UserKeypair active = keyRepo.findActiveKeypair("u1").orElseThrow();
		assertThat(active.publicKey()).isEqualTo("pub2");
		assertThat(active.algorithm()).isEqualTo("RSA-OAEP");

		// O keypair antigo fica inativo, mas continua la: as chaves de conversa e as chaves por
		// mensagem antigas foram cifradas com "pub1" e so a "priv1" abre. Perder esse historico
		// seria perder todas as mensagens anteriores a troca.
		List<UserKeypair> history = service.keypairHistory("u1");
		assertThat(history).hasSize(2);
		assertThat(history.get(0).publicKey()).isEqualTo("pub2");
		assertThat(history.get(0).active()).isTrue();
		assertThat(history.get(1).publicKey()).isEqualTo("pub1");
		assertThat(history.get(1).active()).isFalse();
		assertThat(history.get(1).encryptedPrivateKey()).isEqualTo("priv1");
	}

	@Test
	void historicoSobreviveAMultiplasRotacoes() {
		service.uploadKeypair("u1", "pub1", "priv1", null);
		service = new E2eKeyService(keyRepo, participantReader,
			Clock.fixed(Instant.parse("2026-11-05T00:01:00Z"), ZoneId.of("UTC")));
		service.uploadKeypair("u1", "pub2", "priv2", null);
		service = new E2eKeyService(keyRepo, participantReader,
			Clock.fixed(Instant.parse("2026-11-05T00:02:00Z"), ZoneId.of("UTC")));
		service.uploadKeypair("u1", "pub3", "priv3", null);

		Map<String, UserKeypair> byPub = new LinkedHashMap<>();
		for (UserKeypair kp : service.keypairHistory("u1")) {
			byPub.put(kp.publicKey(), kp);
		}
		assertThat(byPub).hasSize(3);
		assertThat(byPub.get("pub1").active()).isFalse();
		assertThat(byPub.get("pub1").encryptedPrivateKey()).isEqualTo("priv1");
		assertThat(byPub.get("pub2").active()).isFalse();
		assertThat(byPub.get("pub3").active()).isTrue();
		assertThat(service.keypairHistory("u1").get(0).publicKey()).isEqualTo("pub3");
	}

	@Test
	void reenviarMesmaChavePublicaNaoCriaNovoKeypair() {
		String first = service.uploadKeypair("u1", "pub1", "priv1-cifrada-com-senha-velha", "RSA-OAEP");

		// Recifragem apos trocar a senha da conta: mesma publica, privada recifrada.
		String second = service.uploadKeypair("u1", "pub1", "priv1-cifrada-com-senha-nova", null);

		assertThat(second).isEqualTo(first);
		UserKeypair active = keyRepo.findActiveKeypair("u1").orElseThrow();
		assertThat(active.id()).isEqualTo(first);
		assertThat(active.encryptedPrivateKey()).isEqualTo("priv1-cifrada-com-senha-nova");
		assertThat(active.createdAt()).isEqualTo(Instant.parse("2026-11-05T00:00:00Z"));
		assertThat(service.keypairHistory("u1")).hasSize(1);
	}

	@Test
	void reencryptTrocaSoOEnvelopeDoHistoricoInteiro() {
		service.uploadKeypair("u1", "pub1", "priv1-senha-antiga", null);
		Instant criadoAntes = keyRepo.findActiveKeypair("u1").orElseThrow().createdAt();
		service = new E2eKeyService(keyRepo, participantReader,
			Clock.fixed(Instant.parse("2026-11-05T00:01:00Z"), ZoneId.of("UTC")));
		service.uploadKeypair("u1", "pub2", "priv2-senha-antiga", null);

		// Reset de senha: o cliente recifra TODAS as geracoes de uma vez.
		service.reencryptKeypairs("u1", List.of(
			new E2eKeyService.KeypairEnvelope("pub1", "priv1-senha-nova", null),
			new E2eKeyService.KeypairEnvelope("pub2", "priv2-senha-nova", "RSA-OAEP")));

		List<UserKeypair> history = service.keypairHistory("u1");
		assertThat(history).hasSize(2);
		UserKeypair ativa = history.get(0);
		assertThat(ativa.publicKey()).isEqualTo("pub2");
		assertThat(ativa.active()).isTrue();
		assertThat(ativa.encryptedPrivateKey()).isEqualTo("priv2-senha-nova");
		UserKeypair antigaKp = history.get(1);
		assertThat(antigaKp.publicKey()).isEqualTo("pub1");
		assertThat(antigaKp.active()).isFalse();
		assertThat(antigaKp.encryptedPrivateKey()).isEqualTo("priv1-senha-nova");
		// A geracao nao virou outra: a data de criacao continua a da epoca.
		assertThat(antigaKp.createdAt()).isEqualTo(criadoAntes);
	}

	@Test
	void reencryptIgnoraPublicaIgnoradaPeloServidor() {
		service.uploadKeypair("u1", "pub-atual", "priv-senha-antiga", null);

		service.reencryptKeypairs("u1", List.of(
			new E2eKeyService.KeypairEnvelope("pub-que-nao-e-mais-do-servidor", "x", null),
			new E2eKeyService.KeypairEnvelope("pub-atual", "priv-senha-nova", null)));

		// A publica desconhecida nao ressuscita como par ATIVO nem entra no historico.
		assertThat(service.keypairHistory("u1")).hasSize(1);
		assertThat(keyRepo.findActiveKeypair("u1").orElseThrow().publicKey()).isEqualTo("pub-atual");
		assertThat(keyRepo.findActiveKeypair("u1").orElseThrow().encryptedPrivateKey())
			.isEqualTo("priv-senha-nova");
	}

	@Test
	void reencryptNaoDeixaServidorMistoQuandoOBancoFalhaNoMeio() {
		service.uploadKeypair("u1", "pub-velha", "priv-velha-senha-antiga", null);
		service.uploadKeypair("u1", "pub-atual", "priv-atual-senha-antiga", null);

		keyRepo.falharNoLote = true;
		assertThatThrownBy(() -> service.reencryptKeypairs("u1", List.of(
			new E2eKeyService.KeypairEnvelope("pub-atual", "priv-atual-senha-nova", null),
			new E2eKeyService.KeypairEnvelope("pub-velha", "priv-velha-senha-nova", null))))
			.isInstanceOf(RuntimeException.class);

		// Nada gravado: a ativa continua com o envelope da senha antiga junto com o historico —
		// misturar parte na nova e parte na antiga deixaria o passado sem senha nenhuma.
		assertThat(keyRepo.findKeypairsByUser("u1"))
			.allSatisfy(kp -> assertThat(kp.encryptedPrivateKey()).endsWith("senha-antiga"));
	}

	@Test
	void reencryptNaoDeixaUmaPublicaDesconhecidaDerrubarOLoteInteiro() {
		service.uploadKeypair("u1", "pub-atual", "priv-senha-antiga", null);

		// O que o cliente envia e o historico que ele leu; se uma geracao some no meio, o resto do
		// aparelho ainda precisa ser recifrado — nao um 400 que perde tudo.
		service.reencryptKeypairs("u1", List.of(
			new E2eKeyService.KeypairEnvelope(null, "priv-orfa", null),
			new E2eKeyService.KeypairEnvelope("pub-atual", "priv-senha-nova", null)));

		assertThat(keyRepo.findActiveKeypair("u1").orElseThrow().encryptedPrivateKey())
			.isEqualTo("priv-senha-nova");
	}

	@Test
	void reencryptAindaRecusaEnvelopeQuebradoDeGeracaoConhecida() {
		service.uploadKeypair("u1", "pub-atual", "priv-senha-antiga", null);

		assertThatThrownBy(() -> service.reencryptKeypairs("u1", List.of(
			new E2eKeyService.KeypairEnvelope("pub-atual", null, null))))
			.isInstanceOf(ApiException.class);
	}

	@Test
	void reencryptNaoEnxergaAsChavesDeOutroUsuario() {
		service.uploadKeypair("u1", "pub1", "priv1", null);
		service.uploadKeypair("u2", "pub-do-u2", "priv-do-u2", null);

		service.reencryptKeypairs("u1", List.of(
			new E2eKeyService.KeypairEnvelope("pub-do-u2", "tentativa", null)));

		assertThat(keyRepo.findActiveKeypair("u2").orElseThrow().encryptedPrivateKey())
			.isEqualTo("priv-do-u2");
		assertThat(keyRepo.findActiveKeypair("u1").orElseThrow().encryptedPrivateKey()).isEqualTo("priv1");
	}

	@Test
	void uploadKeypairRefusesNullKeys() {
		assertThatThrownBy(() -> service.uploadKeypair("u1", null, "priv", null))
			.isInstanceOf(ApiException.class)
			.satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("INVALID_KEYPAIR"));
	}

	@Test
	void uploadKeypairRefusesOversizedKeys() {
		String big = "x".repeat(9000);
		assertThatThrownBy(() -> service.uploadKeypair("u1", big, "priv", null))
			.isInstanceOf(ApiException.class)
			.satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("KEY_TOO_LARGE"));
	}

	@Test
	void distributeKeyRequiresParticipant() {
		participantReader.add("conv1", Set.of("u1", "u2"));

		assertThatThrownBy(() -> service.distributeConversationKey("outsider", "conv1",
				List.of(new E2eKeyService.ConversationKeyEntry("u1", "key"))))
			.isInstanceOf(ApiException.class)
			.satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("NOT_PARTICIPANT"));
	}

	@Test
	void distributeKeyRefusesNonParticipantTarget() {
		participantReader.add("conv1", Set.of("u1", "u2"));

		assertThatThrownBy(() -> service.distributeConversationKey("u1", "conv1",
				List.of(new E2eKeyService.ConversationKeyEntry("stranger", "key"))))
			.isInstanceOf(ApiException.class)
			.satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("INVALID_PARTICIPANT"));
	}

	@Test
	void distributeKeySavesForAllParticipants() {
		participantReader.add("conv1", Set.of("u1", "u2"));

		service.distributeConversationKey("u1", "conv1", List.of(
			new E2eKeyService.ConversationKeyEntry("u1", "key-u1"),
			new E2eKeyService.ConversationKeyEntry("u2", "key-u2")));

		assertThat(keyRepo.findConversationKey("conv1", "u1")).isPresent();
		assertThat(keyRepo.findConversationKey("conv1", "u2")).isPresent();
		assertThat(keyRepo.findConversationKey("conv1", "u2").get().encryptedKey()).isEqualTo("key-u2");
	}

	@Test
	void conversationKeyRequiresParticipant() {
		participantReader.add("conv1", Set.of("u1"));

		assertThatThrownBy(() -> service.conversationKey("conv1", "outsider"))
			.isInstanceOf(ApiException.class)
			.satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("NOT_PARTICIPANT"));
	}

	@Test
	void conversationKeyReturnsEmptyWhenNotDistributed() {
		participantReader.add("conv1", Set.of("u1"));

		assertThat(service.conversationKey("conv1", "u1")).isEmpty();
	}

	// ── Fakes ──────────────────────────────────────────────────────────────────

	static class InMemoryE2eKeyRepository implements E2eKeyRepository {

		private final List<UserKeypair> keypairs = new ArrayList<>();
		private final Map<String, ConversationKey> conversationKeys = new LinkedHashMap<>();

		@Override
		public void saveKeypair(UserKeypair keypair) {
			// Mesma semantica do save do JPA: o id manda, nao duplica linha.
			keypairs.removeIf(k -> k.id().equals(keypair.id()));
			keypairs.add(keypair);
		}

		@Override
		public void saveKeypairs(List<UserKeypair> batch) {
			// Transacao de verdade: aplica tudo ou nada.
			List<UserKeypair> antes = new ArrayList<>(keypairs);
			for (UserKeypair keypair : batch) {
				saveKeypair(keypair);
			}
			if (falharNoLote) {
				keypairs.clear();
				keypairs.addAll(antes);
				throw new RuntimeException("banco caiu no meio do lote");
			}
		}

		boolean falharNoLote;

		@Override
		public Optional<UserKeypair> findActiveKeypair(String userId) {
			return keypairs.stream()
				.filter(k -> k.userId().equals(userId) && k.active())
				.reduce((a, b) -> b);
		}

		@Override
		public List<UserKeypair> findKeypairsByUser(String userId) {
			return keypairs.stream().filter(k -> k.userId().equals(userId)).toList();
		}

		@Override
		public void deactivateKeypairs(String userId) {
			List<UserKeypair> active = keypairs.stream()
				.filter(k -> k.userId().equals(userId) && k.active()).toList();
			for (UserKeypair kp : active) {
				keypairs.remove(kp);
				keypairs.add(new UserKeypair(kp.id(), kp.userId(), kp.publicKey(),
					kp.encryptedPrivateKey(), kp.algorithm(), false, kp.createdAt()));
			}
		}

		@Override
		public void saveConversationKey(ConversationKey key) {
			conversationKeys.put(key.conversationId() + ":" + key.userId(), key);
		}

		@Override
		public Optional<ConversationKey> findConversationKey(String conversationId, String userId) {
			return Optional.ofNullable(conversationKeys.get(conversationId + ":" + userId));
		}

		@Override
		public List<ConversationKey> findConversationKeys(String conversationId) {
			return conversationKeys.values().stream()
				.filter(k -> k.conversationId().equals(conversationId)).toList();
		}

		@Override
		public void deleteConversationKey(String conversationId, String userId) {
			conversationKeys.remove(conversationId + ":" + userId);
		}
	}

	static class FakeParticipantReader implements ConversationParticipantReader {

		private final Map<String, Set<String>> conversations = new LinkedHashMap<>();

		void add(String conversationId, Set<String> userIds) {
			conversations.put(conversationId, userIds);
		}

		@Override
		public boolean isParticipant(String conversationId, String userId) {
			return conversations.getOrDefault(conversationId, Set.of()).contains(userId);
		}

		@Override
		public Set<String> participantIds(String conversationId) {
			return conversations.getOrDefault(conversationId, Set.of());
		}
	}
}

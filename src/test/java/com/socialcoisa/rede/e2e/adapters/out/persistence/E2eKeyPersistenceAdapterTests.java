package com.socialcoisa.rede.e2e.adapters.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.TestPropertySource;

import com.socialcoisa.rede.e2e.application.port.out.E2eKeyRepository;
import com.socialcoisa.rede.e2e.domain.UserKeypair;

import jakarta.persistence.PersistenceException;

/**
 * A recifragem do historico grava o lote inteiro numa transacao (o fake do service so prova a
 * ORDEM das chamadas). Aqui valem o Spring e o banco de verdade: se o segundo item do lote nao
 * puder ser gravado, o primeiro — ja gravado — tambem sai, e o servidor nao fica MISTO, parte do
 * historico na senha nova e parte na antiga que a troca acabou de abandonar.
 *
 * A falha e do banco (a coluna `algorithm` tem 32 caracteres no schema); o que o teste escolhe e
 * ONDE o flush acontece: dentro da transacao do adaptador, e nao no commit.
 */
@SpringBootTest
@TestPropertySource(properties = {
	// Falha no flush e nao no commit: um erro aqui marca a transacao rollback-only e o proxy
	// desfaz o que ja foi gravado; no commit o Spring cobraria o desfazer de quem chamou.
	"spring.jpa.properties.hibernate.flush-mode=always",
})
class E2eKeyPersistenceAdapterTests {

	@Autowired
	private E2eKeyRepository keys;

	@Autowired
	private SpringDataUserKeypairRepository keypairs;

	@Test
	void oLoteGravaTudoOuNada() {
		String userId = "e2e_lote_" + System.nanoTime();
		UserKeypair ativa = keypair("id-ativa", userId, "pub-ativa", "RSA-OAEP");
		UserKeypair antiga = keypair("id-antiga", userId, "pub-antiga", "RSA-OAEP");
		keys.saveKeypairs(List.of(ativa, antiga));

		UserKeypair recifrada = recifragem(ativa, "recifragem-total");
		UserKeypair ilegivel = keypair(antiga.id(), userId, antiga.publicKey(),
				"ALGORITMO-DEMASIADO-LONGO-PARA-A-COLUNA");

		try {
			keys.saveKeypairs(List.of(recifrada, ilegivel));
			throw new AssertionError("o lote com o segundo item invalido tinha de falhar");
		} catch (DataAccessResourceFailureException | DataIntegrityViolationException
				| PersistenceException expected) {
			// esperado: o banco recusa o segundo item
		}

		// A ativa ja tinha sido gravada antes da falha e mesmo assim nao sobreviveu.
		assertThat(envelopeDe(ativa)).isEqualTo("recifragem-parcial");
		assertThat(envelopeDe(antiga)).isEqualTo("recifragem-parcial");
	}

	@Test
	void oLoteGravaOTudo() {
		String userId = "e2e_lote_ok_" + System.nanoTime();
		UserKeypair ativa = keypair("ok-ativa", userId, "pub-ativa", "RSA-OAEP");
		UserKeypair antiga = keypair("ok-antiga", userId, "pub-antiga", "RSA-OAEP");
		keys.saveKeypairs(List.of(ativa, antiga));

		keys.saveKeypairs(List.of(
			recifragem(ativa, "recifragem-total"),
			recifragem(antiga, "recifragem-total")));

		assertThat(envelopeDe(ativa)).isEqualTo("recifragem-total");
		assertThat(envelopeDe(antiga)).isEqualTo("recifragem-total");
	}

	private String envelopeDe(UserKeypair original) {
		return keypairs.findById(original.id())
			.orElseThrow()
			.getEncryptedPrivateKey();
	}

	/** Mesmo keypair, envelope novo: o que o service monta em `reencryptKeypairs`. */
	private static UserKeypair recifragem(UserKeypair original, String encryptedPrivateKey) {
		return new UserKeypair(original.id(), original.userId(), original.publicKey(),
			encryptedPrivateKey, original.algorithm(), original.active(), original.createdAt());
	}

	private static UserKeypair keypair(String id, String userId, String publicKey, String algorithm) {
		return new UserKeypair(id, userId, publicKey, "recifragem-parcial", algorithm,
			!id.contains("antiga"), Instant.EPOCH.plusSeconds(id.hashCode()));
	}
}

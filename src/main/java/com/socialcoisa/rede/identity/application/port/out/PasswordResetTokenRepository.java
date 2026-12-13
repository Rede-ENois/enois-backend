package com.socialcoisa.rede.identity.application.port.out;

import java.util.Optional;

import com.socialcoisa.rede.identity.domain.PasswordResetToken;

public interface PasswordResetTokenRepository {

	void save(PasswordResetToken token);

	Optional<PasswordResetToken> findByToken(String token);

	void markUsed(String token);

	/** Remove tokens anteriores do usuario: apenas um reset fica valido por vez. */
	void deleteByUserId(String userId);

	/**
	 * Remove os demais links da conta depois de o token informado ser usado: um reset consumido
	 * tira de circulacao todos os que o pedido repetido tinha mandado antes.
	 */
	void deleteOthersOf(String token);

	/** Quantos links a conta tem gravados — o teto de pedidos por conta usa este numero. */
	long countByUserId(String userId);
}

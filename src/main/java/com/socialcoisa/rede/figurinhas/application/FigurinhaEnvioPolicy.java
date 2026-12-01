package com.socialcoisa.rede.figurinhas.application;

import org.springframework.stereotype.Service;

import com.socialcoisa.rede.profile.application.ReputationService;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Quem pode enviar figurinha para a comunidade: pelo menos 100 de reputação. O envio de figurinha é
 * o que mais circula fora do perfil (a figurinha roda em qualquer conversa), então o piso é alto de
 * propósito.
 *
 * <p>A regra é a reputação, e nada além dela: o cálculo dela já só conta para quem tem a conta
 * verificada (e-mail confirmado ou segundo fator), e devolve 0 para o resto. Exigir a verificação
 * civil de novo aqui recusava, por engano, contas com reputação alta que nunca passaram pelo
 * provedor de identidade.</p>
 *
 * <p>A decisão também é exposta ({@link #avaliar}) para a tela mostrar o que falta antes de a pessoa
 * escolher o arquivo, em vez de só encontrar a recusa no fim do envio.</p>
 */
@Service
public class FigurinhaEnvioPolicy {

	public static final int REPUTACAO_MINIMA = 100;

	private final ReputationService reputations;

	public FigurinhaEnvioPolicy(ReputationService reputations) {
		this.reputations = reputations;
	}

	public Decisao avaliar(String autorId) {
		int reputacao = reputations.reputationOf(autorId);
		boolean pode = reputacao >= REPUTACAO_MINIMA;
		return new Decisao(pode, reputacao, REPUTACAO_MINIMA, pode ? null : "LOW_REPUTATION");
	}

	/** A mesma decisão, em forma de exceção para os passos que gravam. */
	public Decisao exigir(String autorId) {
		Decisao decisao = avaliar(autorId);
		if (decisao.pode()) {
			return decisao;
		}
		throw new ApiException(403, "LOW_REPUTATION",
			"Para enviar figurinhas você precisa de pelo menos " + REPUTACAO_MINIMA
				+ " de reputação. Você tem " + decisao.reputacao() + ".");
	}

	public record Decisao(boolean pode, int reputacao, int reputacaoMinima, String motivo) {
	}
}
package com.socialcoisa.rede.coin.economy.rbu;

import org.springframework.stereotype.Component;

import com.socialcoisa.rede.coin.application.CoinRateService;

/**
 * A cotação da faísca vista pelo RBU.
 *
 * <p>Existe como camada própria porque o RBU é o único consumidor que precisa da cotação em
 * micro-reais e do valor de referência do sistema — a cotação em si (histórico e publicação)
 * continua sendo do {@link CoinRateService}.</p>
 */
@Component
public class RbuRateService {

	private final CoinRateService rates;

	public RbuRateService(CoinRateService rates) {
		this.rates = rates;
	}

	/** Micro-reais por faísca agora. */
	public long currentMicros() {
		return rates.currentBrlMicros();
	}

	/** A cotação de referência usada pelo RBU dinâmico (R$ 0,01 por faísca). */
	public long referenceMicros() {
		return RbuValueCalculator.REFERENCE_MICROS;
	}

	/**
	 * Reajusta um valor de faíscas para a cotação de referência (a faísca que vale menos paga
	 * mais faíscas; a que vale mais não infla o direito).
	 */
	public long toReference(long mf) {
		return RbuValueCalculator.priceAdjustment(mf, currentMicros(), referenceMicros());
	}
}
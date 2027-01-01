package com.socialcoisa.rede.coin.application.port.out;

import java.util.Optional;

import com.socialcoisa.rede.coin.domain.CoinEconomyState;

/** Persistência do piso evolutivo e do reforço temporário do piso da faísca (linha única). */
public interface CoinEconomyStateRepository {

	Optional<CoinEconomyState> find();

	CoinEconomyState save(CoinEconomyState state);
}

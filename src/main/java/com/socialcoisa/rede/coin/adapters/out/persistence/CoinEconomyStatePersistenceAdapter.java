package com.socialcoisa.rede.coin.adapters.out.persistence;

import java.util.Optional;

import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.coin.application.port.out.CoinEconomyStateRepository;
import com.socialcoisa.rede.coin.domain.CoinEconomyState;

interface SpringDataCoinEconomyStateRepository extends Repository<CoinEconomyStateJpaEntity, Integer> {

	Optional<CoinEconomyStateJpaEntity> findById(Integer id);

	CoinEconomyStateJpaEntity save(CoinEconomyStateJpaEntity entity);
}

@Component
@Transactional(propagation = Propagation.REQUIRED)
class CoinEconomyStatePersistenceAdapter implements CoinEconomyStateRepository {

	private static final int SINGLETON_ID = 1;

	private final SpringDataCoinEconomyStateRepository states;

	CoinEconomyStatePersistenceAdapter(SpringDataCoinEconomyStateRepository states) {
		this.states = states;
	}

	@Override
	public Optional<CoinEconomyState> find() {
		return states.findById(SINGLETON_ID).map(CoinEconomyStateJpaEntity::toDomain);
	}

	@Override
	public CoinEconomyState save(CoinEconomyState state) {
		return states.save(CoinEconomyStateJpaEntity.from(state)).toDomain();
	}
}

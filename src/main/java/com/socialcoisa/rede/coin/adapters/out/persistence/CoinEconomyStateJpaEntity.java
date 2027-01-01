package com.socialcoisa.rede.coin.adapters.out.persistence;

import java.time.Instant;

import com.socialcoisa.rede.coin.domain.CoinEconomyState;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Linha única (id = 1) do estado de piso/pico/reforço da cotação da faísca (V431). */
@Entity
@Table(name = "coin_economy_state")
class CoinEconomyStateJpaEntity {

	@Id
	private int id;

	@Column(name = "floor_micros", nullable = false)
	private long floorMicros;

	@Column(name = "peak_micros", nullable = false)
	private long peakMicros;

	@Column(name = "boost_until")
	private Instant boostUntil;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	static CoinEconomyStateJpaEntity from(CoinEconomyState state) {
		CoinEconomyStateJpaEntity entity = new CoinEconomyStateJpaEntity();
		entity.id = 1;
		entity.floorMicros = state.floorMicros();
		entity.peakMicros = state.peakMicros();
		entity.boostUntil = state.boostUntil();
		entity.updatedAt = state.updatedAt();
		return entity;
	}

	CoinEconomyState toDomain() {
		return new CoinEconomyState(floorMicros, peakMicros, boostUntil, updatedAt);
	}
}

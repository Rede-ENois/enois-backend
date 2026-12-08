package com.socialcoisa.rede.deception;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * O mundo sintético, a renderização das famílias e o catálogo de traps: um de cada por contexto.
 * O relógio do mundo é o mesmo do resto do aplicativo (os testes fixam o deles).
 */
@Configuration
class DeceptionWorldConfiguration {

	@Bean
	DecoyWorld decoyWorld(Clock clock) {
		return new DecoyWorld(clock.instant());
	}

	@Bean
	DecoyFamilies decoyFamilies(DecoyWorld mundo) {
		return new DecoyFamilies(mundo);
	}

	@Bean
	TrapCatalog trapCatalog(DecoyWorld mundo, DeceptionSettings settings) {
		return new TrapCatalog(mundo, settings);
	}
}

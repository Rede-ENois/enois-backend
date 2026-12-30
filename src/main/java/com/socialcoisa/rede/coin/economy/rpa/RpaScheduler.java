package com.socialcoisa.rede.coin.economy.rpa;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * O cron do RPA: calcula o ciclo semanal e paga os títulos.
 *
 * <p>Roda domingo 00:10 no fuso de São Paulo, depois do RBU (00:05) — os dois não disputam a
 * mesma linha do cofre ao mesmo tempo na maior parte do tempo, e cada um tem orçamento e
 * reserva próprios. A execução é única por ciclo (estado do ciclo + lock) e idempotente (o ref
 * de cada título no ledger).</p>
 */
@Component
class RpaScheduler {

	private static final Logger LOG = LoggerFactory.getLogger(RpaScheduler.class);

	private final RpaDistributor distributor;

	RpaScheduler(RpaDistributor distributor) {
		this.distributor = distributor;
	}

	@Scheduled(cron = "${rede.coin.rpa.cron:0 10 0 * * SUN}", zone = "America/Sao_Paulo", scheduler = "agendadorManutencao")
	void settleCycle() {
		try {
			RpaDistributor.CycleOutcome outcome = distributor.runOnce();
			if (outcome != null) {
				LOG.info("rpa_run cycle={} settled={} paid={} distributed_mf={}", outcome.cycleId(), outcome.settled(),
					outcome.paid(), outcome.distributedMf());
			}
		}
		catch (RuntimeException failed) {
			// O ciclo continua aberto; a próxima execução (ou o comando do admin) recomeça.
			LOG.error("rpa_run_failed error={}", failed.toString());
		}
	}
}
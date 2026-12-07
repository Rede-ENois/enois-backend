package com.socialcoisa.rede.coin.economy.rbu;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * O cron do RBU: fecha o dia e recupera os que não fecharam.
 *
 * <p>Roda às 00:05 no fuso de São Paulo, quando o dia acabou. A execução de cada dia é única e
 * idempotente (o {@link RbuDistributor} garante), então uma reinicialização, um horário perdido
 * (servidor fora do ar) ou dois processos nunca pagam duas vezes — e o atraso é recuperado pelo
 * `recovery-days` (7 por padrão).</p>
 */
@Component
class RbuScheduler {

	private static final Logger LOG = LoggerFactory.getLogger(RbuScheduler.class);

	private final RbuDistributor distributor;

	RbuScheduler(RbuDistributor distributor) {
		this.distributor = distributor;
	}

	@Scheduled(cron = "${rede.coin.rbu.cron:0 5 0 * * *}", zone = "America/Sao_Paulo")
	void closeDays() {
		try {
			RbuDistributor.RunSummary summary = distributor.runRecovery();
			if (!summary.closed().isEmpty() || !summary.pending().isEmpty()) {
				LOG.info("rbu_run_closed={} pending={}", summary.closed().size(), summary.pending());
			}
		}
		catch (RuntimeException failed) {
			// O próximo disparo (e a recuperação) tenta de novo; nada fica pela metade.
			LOG.error("rbu_run_failed error={}", failed.toString());
		}
	}
}

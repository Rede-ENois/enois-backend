package com.socialcoisa.rede.edraw;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Expira Boosters Pix cujo prazo venceu, registrando o evento e a auditoria. */
@Component
public class EdrawMaintenanceWorker {

	private static final Logger LOG = LoggerFactory.getLogger(EdrawMaintenanceWorker.class);

	private final EdrawBoosterService boosters;

	public EdrawMaintenanceWorker(EdrawBoosterService boosters) {
		this.boosters = boosters;
	}

	@Scheduled(initialDelayString = "${rede.edraw.expiry-initial-delay-ms:120000}",
		fixedDelayString = "${rede.edraw.expiry-delay-ms:900000}",
			scheduler = "agendadorManutencao")
	public void expireBoosters() {
		int expired = boosters.expireDue();
		if (expired > 0) {
			LOG.info("edraw_boosters_expired count={}", expired);
		}
	}
}

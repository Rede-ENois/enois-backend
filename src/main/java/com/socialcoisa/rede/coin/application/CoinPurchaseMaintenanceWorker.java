package com.socialcoisa.rede.coin.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Expira ordens de Pix de compra de faíscas que passaram do prazo sem confirmação. */
@Component
public class CoinPurchaseMaintenanceWorker {

	private static final Logger LOG = LoggerFactory.getLogger(CoinPurchaseMaintenanceWorker.class);

	private final CoinPurchaseService purchases;

	public CoinPurchaseMaintenanceWorker(CoinPurchaseService purchases) {
		this.purchases = purchases;
	}

	@Scheduled(cron = "${rede.coin.purchase.expire-cron:0 */15 * * * *}",
		scheduler = "agendadorManutencao")
	public void expireOrders() {
		try {
			int expired = purchases.expireDue();
			if (expired > 0) {
				LOG.info("coin_purchase_expired count={}", expired);
			}
		}
		catch (RuntimeException failure) {
			LOG.warn("coin_purchase_expire_failed error={}", failure.getClass().getSimpleName());
		}
	}
}

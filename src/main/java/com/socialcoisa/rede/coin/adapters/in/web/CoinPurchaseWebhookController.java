package com.socialcoisa.rede.coin.adapters.in.web;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.coin.application.CoinPurchaseService;
import com.socialcoisa.rede.coin.application.CoinPurchaseService.ConfirmResult;

/** Webhook público do Pix de compra de faíscas, autenticado por HMAC e sem sessão de navegador. */
@RestController
class CoinPurchaseWebhookController {

	private final CoinPurchaseService purchases;

	CoinPurchaseWebhookController(CoinPurchaseService purchases) {
		this.purchases = purchases;
	}

	@PostMapping("/webhooks/coin/purchases/payments")
	ConfirmResult payment(
			@RequestHeader(value = "X-Coin-Signature", required = false) String signature,
			@RequestHeader(value = "X-Signature", required = false) String altSignature,
			@RequestBody(required = false) String rawBody) {
		String effective = signature == null || signature.isBlank() ? altSignature : signature;
		return purchases.webhook(effective, rawBody);
	}
}

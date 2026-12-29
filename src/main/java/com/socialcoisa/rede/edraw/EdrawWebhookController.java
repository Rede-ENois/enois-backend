package com.socialcoisa.rede.edraw;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Webhook público do Pix do Booster, autenticado por HMAC e sem sessão de navegador. */
@RestController
public class EdrawWebhookController {

	private final EdrawBoosterService boosters;

	public EdrawWebhookController(EdrawBoosterService boosters) {
		this.boosters = boosters;
	}

	@PostMapping("/webhooks/edraw/payments")
	public EdrawBoosterService.WebhookResult payment(
			@RequestHeader(value = "X-Edraw-Signature", required = false) String signature,
			@RequestHeader(value = "X-Signature", required = false) String altSignature,
			@RequestBody(required = false) String rawBody) {
		String effective = signature == null || signature.isBlank() ? altSignature : signature;
		return boosters.webhook(effective, rawBody);
	}
}

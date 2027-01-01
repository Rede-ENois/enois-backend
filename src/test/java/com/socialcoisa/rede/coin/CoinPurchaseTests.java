package com.socialcoisa.rede.coin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.socialcoisa.rede.coin.application.CoinPurchaseService;
import com.socialcoisa.rede.coin.application.CoinRateService;
import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.shared.web.TestAuthHelper;
import com.socialcoisa.rede.shared.web.TestDatabase;

import tools.jackson.databind.ObjectMapper;

/** Compra de faíscas com Pix: opções, taxa, impacto, cofre, webhook, suporte e sem venda de volta. */
@Tag("critico")
@SpringBootTest
@AutoConfigureMockMvc
class CoinPurchaseTests {

	private static final String SECRET = "coin-purchase-test-webhook-secret";
	private static final String REASON = "Comprovante Pix com identificador fim a fim 1234567890.";

	@Autowired private MockMvc mockMvc;
	@Autowired private ObjectMapper objectMapper;
	@Autowired private JdbcTemplate jdbc;
	@Autowired private CoinService coins;
	@Autowired private CoinRateService rates;
	@Autowired private CoinPurchaseService purchases;

	@DynamicPropertySource
	static void props(DynamicPropertyRegistry registry) {
		registry.add("rede.coin.purchase.webhook-secret", () -> SECRET);
		registry.add("rede.coin.purchase.payment-expiry-hours", () -> "1");
		registry.add("rede.moderation.automation.enabled", () -> "false");
		registry.add("MODERATION_AUTOMATION_ENABLED", () -> "false");
	}

	private TestAuthHelper.AuthSession user(String name) throws Exception {
		return new TestAuthHelper(mockMvc, objectMapper).authenticate(name);
	}

	private TestAuthHelper.AuthSession admin(String name) throws Exception {
		var session = user(name);
		TestDatabase.setAdmin(session.userId());
		return session;
	}

	private String sign(String body) throws Exception {
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
	}

	private MvcResult webhook(String body) throws Exception {
		return mockMvc.perform(post("/webhooks/coin/purchases/payments")
				.header("X-Coin-Signature", sign(body))
				.contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andReturn();
	}

	private String createOrder(String token, long amountCents) throws Exception {
		MvcResult result = mockMvc.perform(post("/carteira/faiscas/compra")
				.header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("amountCents", amountCents))))
			.andExpect(status().isOk()).andReturn();
		return result.getResponse().getContentAsString();
	}

	@org.junit.jupiter.api.AfterEach
	void restauraCotacaoInicial() {
		// A compra publica a cotação efetiva paga; os outros cenários da suíte compartilham o banco
		// H2 e esperam a cotação inicial de R$ 0,01 por faísca.
		jdbc.update("delete from coin_rate_history");
		jdbc.update("delete from coin_economy_state");
		rates.latest();
	}

	@Test
	void opcoesTemOsCincoValoresComTaxaECotacao() throws Exception {
		var buyer = user("coin_buy_options");
		mockMvc.perform(get("/carteira/faiscas/compra/opcoes").header("X-Session-Token", buyer.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.enabled").value(true))
			.andExpect(jsonPath("$.feeBps").value(500))
			.andExpect(jsonPath("$.presets.length()").value(5))
			.andExpect(jsonPath("$.presets[0].amountCents").value(500))
			.andExpect(jsonPath("$.presets[0].feeCents").value(25))
			.andExpect(jsonPath("$.presets[4].amountCents").value(10000))
			.andExpect(jsonPath("$.presets[4].feeCents").value(500))
			.andExpect(jsonPath("$.presets[4].effectiveRateMicros")
				.value(org.hamcrest.Matchers.greaterThan(0)))
			.andExpect(jsonPath("$.presets[0].sparkAmountMf")
				.value(org.hamcrest.Matchers.greaterThan(0)));

		// Só os cinco valoresfixos são aceitos.
		mockMvc.perform(post("/carteira/faiscas/compra")
				.header("X-Session-Token", buyer.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("amountCents", 1234))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("COIN_PURCHASE_INVALID_AMOUNT"));
	}

	@Test
	void webhookCreditaDoCofreSemMudarSupplyERepeteSemCreditarDeNovo() throws Exception {
		var buyer = user("coin_buy_webhook");
		coins.wallet(buyer.userId(), "coin-buy-webhook");
		long before = coins.balance(buyer.userId());
		long treasuryBefore = coins.supply().cofre();

		String json = createOrder(buyer.token(), 10_000);
		var order = objectMapper.readTree(json);
		String id = order.get("id").asString();
		String txid = order.get("txid").asString();
		long sparkAmount = order.get("sparkAmountMf").asLong();
		long effectiveRate = order.get("effectiveRateMicros").asLong();

		assertThat(order.get("status").asString()).isEqualTo("AWAITING_PAYMENT");
		assertThat(order.get("feeCents").asLong()).isEqualTo(500);
		assertThat(order.get("pixCopyAndPaste").asString()).contains("5406" + "100.00");
		assertThat(sparkAmount).isGreaterThan(0);

		String e2e = "E" + id;
		String body = objectMapper.writeValueAsString(Map.of("txid", txid, "e2eId", e2e, "amountCents", 10_000));
		assertThat(mockMvc.perform(post("/webhooks/coin/purchases/payments")
				.header("X-Coin-Signature", "deadbeef")
				.contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andExpect(status().isUnauthorized()).andReturn().getResponse().getStatus()).isEqualTo(401);

		var result = webhook(body);
		assertThat(result.getResponse().getStatus()).isEqualTo(200);
		var payload = objectMapper.readTree(result.getResponse().getContentAsString());
		assertThat(payload.get("status").asString()).isEqualTo("APPROVED");
		assertThat(payload.get("sparkAmountMf").asLong()).isEqualTo(sparkAmount);
		assertThat(coins.balance(buyer.userId())).isEqualTo(before + sparkAmount);
		assertThat(coins.supply().cofre()).isEqualTo(treasuryBefore - sparkAmount);
		assertThat(coins.supply().coerente()).isTrue();
		assertThat(rates.latest().brlMicros()).isGreaterThanOrEqualTo(effectiveRate);

		// O ledger registra a compra como SPARK_PURCHASE, nunca como emissão REWARD.
		assertThat(jdbc.queryForObject(
			"select count(*) from coin_entries where account_id=? and kind='SPARK_PURCHASE'",
			Integer.class, buyer.userId())).isEqualTo(1);

		// Replay do webhook não credita de novo.
		var replay = webhook(body);
		assertThat(replay.getResponse().getStatus()).isEqualTo(200);
		assertThat(objectMapper.readTree(replay.getResponse().getContentAsString()).get("status").asString())
			.isEqualTo("ALREADY_APPROVED");
		assertThat(coins.balance(buyer.userId())).isEqualTo(before + sparkAmount);

		// Outra ordem não reutiliza o mesmo Pix.
		var other = user("coin_buy_reuse");
		String otherJson = createOrder(other.token(), 500);
		var otherOrder = objectMapper.readTree(otherJson);
		String reuseBody = objectMapper.writeValueAsString(Map.of("txid", otherOrder.get("txid").asString(),
			"e2eId", e2e, "amountCents", 500));
		assertThat(webhook(reuseBody).getResponse().getStatus()).isEqualTo(409);
	}

	@Test
	void suporteComComprovanteEAprovacaoDeModeradorTambemCredita() throws Exception {
		var buyer = user("coin_buy_support");
		var supportAdmin = admin("coin_buy_support_admin");
		coins.wallet(buyer.userId(), "coin-buy-support");
		long before = coins.balance(buyer.userId());
		var order = objectMapper.readTree(createOrder(buyer.token(), 500));
		String purchaseId = order.get("id").asString();
		long amount = order.get("sparkAmountMf").asLong();

		MvcResult ticket = mockMvc.perform(post("/carteira/faiscas/compras/" + purchaseId + "/suporte")
				.header("X-Session-Token", buyer.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("proof", REASON,
					"imageUrl", "https://cdn.enois.ia.br/comprovante-pix.png"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.alreadyOpened").value(false))
			.andReturn();
		String ticketId = objectMapper.readTree(ticket.getResponse().getContentAsString()).get("ticketId").asString();
		assertThat(jdbc.queryForObject("select category from support_requests where id=?", String.class, ticketId))
			.isEqualTo("SPARKS");
		assertThat(jdbc.queryForObject("select message from support_requests where id=?", String.class, ticketId))
			.contains(purchaseId).contains("Print do comprovante").contains(REASON);
		assertThat(jdbc.queryForObject("select image_url from support_requests where id=?", String.class, ticketId))
			.isEqualTo("https://cdn.enois.ia.br/comprovante-pix.png");

		mockMvc.perform(post("/carteira/faiscas/compras/" + purchaseId + "/suporte")
				.header("X-Session-Token", buyer.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("proof", REASON,
					"imageUrl", "https://cdn.enois.ia.br/comprovante-pix.png"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.ticketId").value(ticketId))
			.andExpect(jsonPath("$.alreadyOpened").value(true));

		var regular = user("coin_buy_not_mod");
		mockMvc.perform(post("/admin/support/" + ticketId + "/approve-sparks")
				.header("X-Session-Token", regular.token()))
			.andExpect(status().isForbidden());

		mockMvc.perform(get("/notifications").header("X-Session-Token", supportAdmin.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.items[?(@.href == '/moderador?tab=support&ticket=" + ticketId
				+ "')].ctaLabel").value(org.hamcrest.Matchers.hasItem("Aprovar faíscas")));
		mockMvc.perform(post("/admin/support/" + ticketId + "/approve-sparks")
				.header("X-Session-Token", supportAdmin.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("APPROVED"));
		assertThat(coins.balance(buyer.userId())).isEqualTo(before + amount);

		mockMvc.perform(get("/carteira/faiscas/compras").header("X-Session-Token", buyer.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].id").value(purchaseId))
			.andExpect(jsonPath("$[0].status").value("APPROVED"));
	}

	@Test
	void compraExpiradaNaoCreditaEAdminLista() throws Exception {
		var buyer = user("coin_buy_exp");
		coins.wallet(buyer.userId(), "coin-buy-exp");
		var order = objectMapper.readTree(createOrder(buyer.token(), 1_000));
		String id = order.get("id").asString();
		jdbc.update("update coin_purchase_orders set payment_expires_at=? where id=?",
			Timestamp.from(Instant.now().minusSeconds(60)), id);
		assertThat(purchases.expireDue()).isGreaterThanOrEqualTo(1);
		assertThat(jdbc.queryForObject("select status from coin_purchase_orders where id=?", String.class, id))
			.isEqualTo("EXPIRED");
		long before = coins.balance(buyer.userId());
		String body = objectMapper.writeValueAsString(Map.of("txid", order.get("txid").asString(),
			"e2eId", "E" + id, "amountCents", 1_000));
		assertThat(webhook(body).getResponse().getStatus()).isEqualTo(409);
		assertThat(coins.balance(buyer.userId())).isEqualTo(before);

		var admin = admin("coin_buy_admin");
		mockMvc.perform(get("/admin/carteira/faiscas/compras").header("X-Session-Token", admin.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$").isArray());
	}
}

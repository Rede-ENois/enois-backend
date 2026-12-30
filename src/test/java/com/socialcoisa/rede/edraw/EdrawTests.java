package com.socialcoisa.rede.edraw;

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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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

import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.shared.web.TestAuthHelper;
import com.socialcoisa.rede.shared.web.TestDatabase;

import tools.jackson.databind.ObjectMapper;

@Tag("critico")
@SpringBootTest
@AutoConfigureMockMvc
class EdrawTests {

	private static final String SECRET = "edraw-test-webhook-secret";
	private static final String REASON = "Comprovante Pix com identificador fim a fim 1234567890.";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private EdrawCanvasService canvas;

	@Autowired
	private EdrawMaintenanceWorker maintenance;

	@Autowired
	private CoinService coins;

	@DynamicPropertySource
	static void props(DynamicPropertyRegistry registry) {
		registry.add("rede.edraw.webhook-secret", () -> SECRET);
		registry.add("rede.edraw.payment-expiry-hours", () -> "1");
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

	private String paint(String token, String requestId, List<Map<String, Object>> pixels) throws Exception {
		MvcResult result = mockMvc.perform(post("/edraw/paint")
				.header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("requestId", requestId, "pixels", pixels))))
			.andExpect(status().isOk()).andReturn();
		return result.getResponse().getContentAsString();
	}

	private String sign(String body) throws Exception {
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
	}

	private MvcResult webhook(String body) throws Exception {
		return mockMvc.perform(post("/webhooks/edraw/payments")
				.header("X-Edraw-Signature", sign(body))
				.contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andReturn();
	}

	@Test
	void estadoInicialPinturaIdempotenteEnergiaEChunks() throws Exception {
		var session = user("edraw_paint_user");
		String token = session.token();

		mockMvc.perform(get("/edraw/state"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.width").value(3840))
			.andExpect(jsonPath("$.height").value(2160))
			.andExpect(jsonPath("$.chunkSize").value(256))
			.andExpect(jsonPath("$.boosterPixels").value(2500))
			.andExpect(jsonPath("$.boosterPriceCents").value(10000));

		mockMvc.perform(get("/edraw/energy").header("X-Session-Token", token))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.available").value(1))
			.andExpect(jsonPath("$.boosterPixels").value(0))
			.andExpect(jsonPath("$.max").value(50));

		String requestId = "edraw-req-0001";
		String first = paint(token, requestId, List.of(Map.of("x", 10, "y", 20, "colorHex", "#ff0000")));
		var json = objectMapper.readTree(first);
		assertThat(json.get("alreadyApplied").asBoolean()).isFalse();
		assertThat(json.get("energy").get("available").asInt()).isZero();

		// Repetir o mesmo requestId é replay idempotente e não consome outra energia.
		String repeated = paint(token, requestId, List.of(Map.of("x", 10, "y", 20, "colorHex", "#FF0000")));
		assertThat(objectMapper.readTree(repeated).get("alreadyApplied").asBoolean()).isTrue();
		mockMvc.perform(post("/edraw/paint")
				.header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("requestId", requestId,
					"pixels", List.of(Map.of("x", 10, "y", 20, "colorHex", "#00FF00"))))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));

		mockMvc.perform(post("/edraw/paint")
				.header("X-Session-Token", token)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("requestId", "edraw-req-0002",
					"pixels", List.of(Map.of("x", 11, "y", 20, "colorHex", "#00FF00"))))))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("EDRAW_NO_ENERGY"));

		mockMvc.perform(get("/edraw/chunks?chunks=0,0"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].cx").value(0))
			.andExpect(jsonPath("$[0].pixels[0].x").value(10))
			.andExpect(jsonPath("$[0].pixels[0].colorHex").value("#FF0000"))
			.andExpect(jsonPath("$[0].pixels[0].username").value("edraw-paint-user"));

		mockMvc.perform(get("/edraw/pixels/10/20"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.colorHex").value("#FF0000"))
			.andExpect(jsonPath("$.userId").value(session.userId()))
			.andExpect(jsonPath("$.username").value("edraw-paint-user"))
			.andExpect(jsonPath("$.origin").value("USER"))
			.andExpect(jsonPath("$.history.length()").value(1));

		mockMvc.perform(get("/edraw/history").param("limit", "10"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].x").value(10))
			.andExpect(jsonPath("$[0].username").value("edraw-paint-user"));

		mockMvc.perform(get("/edraw/me/stats").header("X-Session-Token", token))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.pixelsPainted").value(1))
			.andExpect(jsonPath("$.achievements[?(@.code == 'FIRST_PIXEL')]").isNotEmpty());
	}

	@Test
	void energiaAcumulaPorHoraETravaNoTetoDe50() throws Exception {
		var capped = user("edraw_energy_cap");
		Instant now = Instant.now();
		mockMvc.perform(get("/edraw/energy").header("X-Session-Token", capped.token())).andExpect(status().isOk());
		jdbc.update("update edraw_energy set available=49,last_regen_at=? where user_id=?",
			Timestamp.from(now.minusSeconds(3 * 3600)), capped.userId());
		mockMvc.perform(get("/edraw/energy").header("X-Session-Token", capped.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.available").value(50))
			.andExpect(jsonPath("$.nextRegenAt").doesNotExist());

		var growing = user("edraw_energy_grow");
		mockMvc.perform(get("/edraw/energy").header("X-Session-Token", growing.token())).andExpect(status().isOk());
		jdbc.update("update edraw_energy set available=10,last_regen_at=? where user_id=?",
			Timestamp.from(now.minusSeconds(2 * 3600)), growing.userId());
		mockMvc.perform(get("/edraw/energy").header("X-Session-Token", growing.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.available").value(12));
	}

	@Test
	void energiaAcumulaOfflineAteOTetoDe50() throws Exception {
		var offline = user("edraw_energy_offline");
		mockMvc.perform(get("/edraw/energy").header("X-Session-Token", offline.token()))
			.andExpect(status().isOk());
		jdbc.update("update edraw_energy set available=3,last_regen_at=? where user_id=?",
			Timestamp.from(Instant.now().minusSeconds(200 * 3600)), offline.userId());
		mockMvc.perform(get("/edraw/energy").header("X-Session-Token", offline.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.available").value(50))
			.andExpect(jsonPath("$.nextRegenAt").doesNotExist());
	}

	@Test
	void desfazUltimaPinturaDevolveEnergiaERestauraEstadoAnterior() throws Exception {
		var anterior = user("edraw_undo_anterior");
		paint(anterior.token(), "undo-anterior-0001",
			List.of(Map.of("x", 40, "y", 41, "colorHex", "#00FF00")));

		var autor = user("edraw_undo_autor");
		mockMvc.perform(get("/edraw/energy").header("X-Session-Token", autor.token()))
			.andExpect(status().isOk());
		jdbc.update("update edraw_energy set available=2,booster_pixels=1,last_regen_at=? where user_id=?",
			Timestamp.from(Instant.now()), autor.userId());

		String requestId = "undo-autor-0001";
		paint(autor.token(), requestId, List.of(
			Map.of("x", 40, "y", 41, "colorHex", "#FF0000"),
			Map.of("x", 42, "y", 43, "colorHex", "#FF0000")));

		mockMvc.perform(post("/edraw/undo").header("X-Session-Token", autor.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.energy.available").value(2))
			.andExpect(jsonPath("$.energy.boosterPixels").value(1))
			.andExpect(jsonPath("$.pixels[?(@.x == 40 && @.y == 41)].colorHex").value("#00FF00"))
			.andExpect(jsonPath("$.pixels[?(@.x == 42 && @.y == 43)].colorHex").value("#FFFFFF"));

		mockMvc.perform(get("/edraw/pixels/40/41"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.colorHex").value("#00FF00"))
			.andExpect(jsonPath("$.userId").value(anterior.userId()));
		mockMvc.perform(get("/edraw/pixels/42/43"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.colorHex").value("#FFFFFF"))
			.andExpect(jsonPath("$.userId").doesNotExist());

		// A mesma pintura não pode ser desfeita duas vezes.
		mockMvc.perform(post("/edraw/undo").header("X-Session-Token", autor.token()))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("EDRAW_UNDO_UNAVAILABLE"));
	}

	@Test
	void desfazerRecusaConflitoEForaDosCincoMinutos() throws Exception {
		var pintor = user("edraw_undo_conflito");
		paint(pintor.token(), "undo-conflito-0001",
			List.of(Map.of("x", 60, "y", 61, "colorHex", "#0000FF")));
		var outro = user("edraw_undo_outro");
		paint(outro.token(), "undo-conflito-0002",
			List.of(Map.of("x", 60, "y", 61, "colorHex", "#FFFF00")));

		mockMvc.perform(post("/edraw/undo").header("X-Session-Token", pintor.token()))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("EDRAW_UNDO_CONFLICT"));
		mockMvc.perform(get("/edraw/pixels/60/61"))
			.andExpect(jsonPath("$.colorHex").value("#FFFF00"));

		var antigo = user("edraw_undo_antigo");
		paint(antigo.token(), "undo-antigo-0001",
			List.of(Map.of("x", 70, "y", 71, "colorHex", "#112233")));
		jdbc.update("update edraw_paint_requests set created_at=? where user_id=? and request_id=?",
			Timestamp.from(Instant.now().minusSeconds(6 * 60)), antigo.userId(), "undo-antigo-0001");
		mockMvc.perform(post("/edraw/undo").header("X-Session-Token", antigo.token()))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("EDRAW_UNDO_UNAVAILABLE"));
	}

	@Test
	void concorrenciaDePinturaNaoGastaEnergiaDuasVezes() throws Exception {
		var session = user("edraw_concurrent");
		var pool = Executors.newFixedThreadPool(2);
		CountDownLatch start = new CountDownLatch(1);
		try {
			Future<Boolean> first = pool.submit(() -> {
				start.await();
				try {
					canvas.paint(session.userId(), "concurrent-req-1",
						List.of(new EdrawCanvasService.PixelInput(1, 1, "#112233")));
					return true;
				}
				catch (Exception failure) {
					return false;
				}
			});
			Future<Boolean> second = pool.submit(() -> {
				start.await();
				try {
					canvas.paint(session.userId(), "concurrent-req-2",
						List.of(new EdrawCanvasService.PixelInput(2, 2, "#445566")));
					return true;
				}
				catch (Exception failure) {
					return false;
				}
			});
			start.countDown();
			boolean a = first.get(10, TimeUnit.SECONDS);
			boolean b = second.get(10, TimeUnit.SECONDS);
			assertThat(a ^ b).as("exatamente uma pintura consome o único pixel").isTrue();
			assertThat(jdbc.queryForObject("select available from edraw_energy where user_id=?", Integer.class,
				session.userId())).isZero();
			assertThat(jdbc.queryForObject("select count(*) from edraw_pixel_history where user_id=?",
				Integer.class, session.userId())).isEqualTo(1);
		}
		finally {
			pool.shutdownNow();
		}
	}

	@Test
	void boosterPixWebhookIdempotenteCreditaPixelsESuporteAprovaComComprovante() throws Exception {
		var buyer = user("edraw_booster_buyer");
		mockMvc.perform(post("/edraw/boosters").header("X-Session-Token", buyer.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("AWAITING_PAYMENT"))
			.andExpect(jsonPath("$.amountCents").value(10000))
			.andExpect(jsonPath("$.pixelAmount").value(2500))
			.andExpect(jsonPath("$.pixCopyAndPaste").isNotEmpty());
		MvcResult created = mockMvc.perform(post("/edraw/boosters").header("X-Session-Token", buyer.token()))
			.andExpect(status().isOk()).andReturn();
		String boosterId = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asString();
		String txid = objectMapper.readTree(created.getResponse().getContentAsString()).get("txid").asString();
		String e2e = "E1234567890123456789012345678901";

		mockMvc.perform(post("/webhooks/edraw/payments")
				.header("X-Edraw-Signature", "deadbeef")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("txid", txid, "e2eId", e2e, "amountCents", 10000))))
			.andExpect(status().isUnauthorized());

		String body = objectMapper.writeValueAsString(Map.of("txid", txid, "e2eId", e2e, "amountCents", 10000));
		var result = webhook(body);
		assertThat(result.getResponse().getStatus()).isEqualTo(200);
		var payload = objectMapper.readTree(result.getResponse().getContentAsString());
		assertThat(payload.get("status").asString()).isEqualTo("APPROVED");
		assertThat(payload.get("boosterId").asString()).isEqualTo(boosterId);
		assertThat(payload.get("pixelAmount").asInt()).isEqualTo(2500);

		mockMvc.perform(get("/edraw/energy").header("X-Session-Token", buyer.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.boosterPixels").value(2500))
			.andExpect(jsonPath("$.available").value(1));

		// Replay do mesmo webhook não credita de novo.
		var replay = webhook(body);
		assertThat(replay.getResponse().getStatus()).isEqualTo(200);
		assertThat(objectMapper.readTree(replay.getResponse().getContentAsString()).get("status").asString())
			.isEqualTo("ALREADY_APPROVED");
		mockMvc.perform(get("/edraw/energy").header("X-Session-Token", buyer.token()))
			.andExpect(jsonPath("$.boosterPixels").value(2500));

		// Outro Booster não pode reutilizar o mesmo Pix.
		var otherBuyer = user("edraw_booster_other");
		MvcResult second = mockMvc.perform(post("/edraw/boosters").header("X-Session-Token", otherBuyer.token()))
			.andExpect(status().isOk()).andReturn();
		String secondTxid = objectMapper.readTree(second.getResponse().getContentAsString()).get("txid").asString();
		String reuseBody = objectMapper.writeValueAsString(Map.of("txid", secondTxid, "e2eId", e2e, "amountCents", 10000));
		assertThat(webhook(reuseBody).getResponse().getStatus()).isEqualTo(409);

		// Caminho alternativo: chamado de suporte com print do comprovante + aprovação do time.
		MvcResult third = mockMvc.perform(post("/edraw/boosters").header("X-Session-Token", otherBuyer.token()))
			.andExpect(status().isOk()).andReturn();
		String supportBoosterId = objectMapper.readTree(third.getResponse().getContentAsString()).get("id").asString();
		mockMvc.perform(post("/edraw/boosters/" + supportBoosterId + "/support")
				.header("X-Session-Token", otherBuyer.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("proof", REASON))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("BOOSTER_PROOF_REQUIRED"));
		MvcResult ticket = mockMvc.perform(post("/edraw/boosters/" + supportBoosterId + "/support")
				.header("X-Session-Token", otherBuyer.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("proof", REASON,
					"imageUrl", "https://cdn.enois.ia.br/print-booster.png"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.alreadyOpened").value(false))
			.andReturn();
		String ticketId = objectMapper.readTree(ticket.getResponse().getContentAsString()).get("ticketId").asString();
		assertThat(jdbc.queryForObject("select category from support_requests where id=?", String.class, ticketId))
			.isEqualTo("BOOSTER");
		assertThat(jdbc.queryForObject("select message from support_requests where id=?", String.class, ticketId))
			.contains(supportBoosterId).contains("Print do comprovante").contains(REASON);
		assertThat(jdbc.queryForObject("select image_url from support_requests where id=?", String.class, ticketId))
			.isEqualTo("https://cdn.enois.ia.br/print-booster.png");

		// Repetir o chamado devolve o mesmo ticket.
		mockMvc.perform(post("/edraw/boosters/" + supportBoosterId + "/support")
				.header("X-Session-Token", otherBuyer.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("proof", REASON,
					"imageUrl", "https://cdn.enois.ia.br/print-booster.png"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.ticketId").value(ticketId))
			.andExpect(jsonPath("$.alreadyOpened").value(true));

		var supportAdmin = admin("edraw_support_admin");
		mockMvc.perform(post("/admin/support/" + ticketId + "/approve-booster")
				.header("X-Session-Token", supportAdmin.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("APPROVED"));
		mockMvc.perform(get("/edraw/energy").header("X-Session-Token", otherBuyer.token()))
			.andExpect(jsonPath("$.boosterPixels").value(2500));

		mockMvc.perform(get("/edraw/boosters/mine").header("X-Session-Token", otherBuyer.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == '" + supportBoosterId + "')].supportTicketId").value(ticketId));

		var regular = user("edraw_not_admin");
		mockMvc.perform(post("/admin/support/" + ticketId + "/approve-booster")
				.header("X-Session-Token", regular.token()))
			.andExpect(status().isForbidden());
	}

	@Test
	void boosterComFaiscasEhProporcionalAoCustoEmReaisEIdempotente() throws Exception {
		var buyer = user("edraw_sparks_buyer");
		coins.wallet(buyer.userId(), "edraw-sparks-buyer");

		mockMvc.perform(get("/edraw/boosters/quote").param("pixels", "2500"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.pixels").value(2500))
			.andExpect(jsonPath("$.costBrlCents").value(10000))
			.andExpect(jsonPath("$.costMf").value(10_000_000));
		mockMvc.perform(get("/edraw/boosters/quote").param("pixels", "25"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.costBrlCents").value(100));

		String body = objectMapper.writeValueAsString(Map.of("pixels", 25, "requestId", "sparks-req-0001"));
		mockMvc.perform(post("/edraw/boosters/sparks")
				.header("X-Session-Token", buyer.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.method").value("SPARKS"))
			.andExpect(jsonPath("$.status").value("APPROVED"))
			.andExpect(jsonPath("$.pixelAmount").value(25))
			.andExpect(jsonPath("$.sparkCostMf").value(100_000));
		mockMvc.perform(get("/edraw/energy").header("X-Session-Token", buyer.token()))
			.andExpect(jsonPath("$.boosterPixels").value(25));

		// Repetir a mesma compra não debita nem credita de novo.
		mockMvc.perform(post("/edraw/boosters/sparks")
				.header("X-Session-Token", buyer.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.pixelAmount").value(25));
		mockMvc.perform(get("/edraw/energy").header("X-Session-Token", buyer.token()))
			.andExpect(jsonPath("$.boosterPixels").value(25));

		// Compra por valor em faíscas: 100 faíscas = R$1 = 25 pixels na cotação inicial.
		coins.reward(buyer.userId(), CoinService.FAIS(100), "edraw-test-sparks-1", "Saldo de teste");
		mockMvc.perform(post("/edraw/boosters/sparks")
				.header("X-Session-Token", buyer.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("amountMf", 100_000, "requestId", "sparks-req-0002"))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.pixelAmount").value(25));
	}

	@Test
	void boosterExpiradoNaoCreditaEPoliticaDeAdminEGaleriaFuncionam() throws Exception {
		var buyer = user("edraw_booster_exp");
		MvcResult created = mockMvc.perform(post("/edraw/boosters").header("X-Session-Token", buyer.token()))
			.andExpect(status().isOk()).andReturn();
		String id = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asString();
		jdbc.update("update edraw_boosters set payment_expires_at=? where id=?",
			Timestamp.from(Instant.now().minusSeconds(60)), id);
		maintenance.expireBoosters();
		assertThat(jdbc.queryForObject("select status from edraw_boosters where id=?", String.class, id))
			.isEqualTo("EXPIRED");
		mockMvc.perform(get("/edraw/energy").header("X-Session-Token", buyer.token()))
			.andExpect(jsonPath("$.boosterPixels").value(0));

		var admin = admin("edraw_admin");
		mockMvc.perform(post("/admin/edraw/highlights")
				.header("X-Session-Token", admin.token())
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("title", "Canto colorido", "description", "Destaque",
					"x", 0, "y", 0, "w", 256, "h", 256))))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.title").value("Canto colorido"));
		mockMvc.perform(get("/edraw/gallery"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.highlights[0].title").value("Canto colorido"));
		mockMvc.perform(get("/admin/edraw/boosters").header("X-Session-Token", admin.token()))
			.andExpect(status().isOk());
		mockMvc.perform(get("/admin/edraw/boosters/payments").header("X-Session-Token", admin.token()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].eventType").isNotEmpty());
		mockMvc.perform(get("/edraw/events"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].title").value("Mosaico da comunidade"));
		mockMvc.perform(get("/daily-games/words/categories"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(org.hamcrest.Matchers.greaterThan(250)))
			.andExpect(jsonPath("$.categories.length()").value(org.hamcrest.Matchers.greaterThan(3)))
			.andExpect(jsonPath("$.difficulties.length()").value(3));
	}
}

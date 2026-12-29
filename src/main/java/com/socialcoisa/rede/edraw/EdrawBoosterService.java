package com.socialcoisa.rede.edraw;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.socialcoisa.rede.coin.application.CoinRateService;
import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.doacoes.domain.BrCode;
import com.socialcoisa.rede.notifications.application.NotificationService;
import com.socialcoisa.rede.profile.application.port.out.UserProfileRepository;
import com.socialcoisa.rede.profile.domain.UserProfile;
import com.socialcoisa.rede.shared.audit.AuditTrail;
import com.socialcoisa.rede.shared.security.ActionThrottle;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.support.application.SupportService;
import com.socialcoisa.rede.support.domain.SupportCategory;
import com.socialcoisa.rede.support.domain.SupportRequest;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Booster do Édraw: pacote de 2.500 pixels vendido por R$ 100 via Pix. A confirmação chega pelo
 * webhook assinado ou pelo chamado de suporte com comprovante; o crédito é idempotente e feito
 * somente no backend. Não existe upload de imagem nem espaço publicitário.
 */
@Service
public class EdrawBoosterService {

	public static final long PRICE_CENTS = EdrawCanvasService.BOOSTER_PRICE_CENTS;
	public static final int PIXEL_AMOUNT = EdrawCanvasService.BOOSTER_PIXELS;

	private static final Logger LOG = LoggerFactory.getLogger(EdrawBoosterService.class);
	private static final String STATUS_AWAITING = "AWAITING_PAYMENT";
	private static final String STATUS_APPROVED = "APPROVED";
	private static final String STATUS_EXPIRED = "EXPIRED";

	private record Booster(String id, String ownerUserId, String txid, long amountCents, int pixelAmount,
			String method, Long sparkCostMf, String clientRequestId, String status, Instant paymentExpiresAt,
			Instant paidAt, String e2eId, Instant approvedAt, String approvedBy, String supportTicketId,
			Instant createdAt) {}

	private final JdbcTemplate jdbc;
	private final Clock clock;
	private final EdrawCanvasService canvas;
	private final CoinService coins;
	private final CoinRateService rates;
	private final SupportService support;
	private final UserProfileRepository profiles;
	private final NotificationService notifications;
	private final AuditTrail audit;
	private final ActionThrottle throttle;
	private final ObjectMapper objectMapper;
	private final BrCode brCode;
	private final String webhookSecret;
	private final int paymentExpiryHours;

	public EdrawBoosterService(JdbcTemplate jdbc, Clock clock, EdrawCanvasService canvas, CoinService coins,
			CoinRateService rates, SupportService support, UserProfileRepository profiles,
			NotificationService notifications, AuditTrail audit, ActionThrottle throttle, ObjectMapper objectMapper,
			@Value("${rede.doacoes.pix.key-digits}") String chave,
			@Value("${rede.doacoes.pix.name:Apoie o Enois}") String nome,
			@Value("${rede.doacoes.pix.city:SAO PAULO}") String cidade,
			@Value("${rede.edraw.webhook-secret:}") String webhookSecret,
			@Value("${rede.edraw.payment-expiry-hours:24}") int paymentExpiryHours) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.canvas = canvas;
		this.coins = coins;
		this.rates = rates;
		this.support = support;
		this.profiles = profiles;
		this.notifications = notifications;
		this.audit = audit;
		this.throttle = throttle;
		this.objectMapper = objectMapper;
		this.brCode = new BrCode(new BrCode.Pix(chave, nome, cidade));
		this.webhookSecret = webhookSecret == null ? "" : webhookSecret;
		this.paymentExpiryHours = Math.max(1, Math.min(paymentExpiryHours, 168));
	}

	public record BoosterView(String id, String status, long amountCents, int pixelAmount, String method,
			Long sparkCostMf, String txid, String pixCopyAndPaste, String paymentExpiresAt, String paidAt,
			String e2eId, String approvedAt, String approvedBy, String supportTicketId, String createdAt) {}

	public record SparkQuote(int pixels, long costMf, long costBrlCents, long rateBrlCents, long rateBrlMicros) {}

	public record WebhookResult(String status, String boosterId, String boosterStatus, int pixelAmount) {}

	public record SupportTicketResult(String ticketId, String status, String boosterId, boolean alreadyOpened) {}

	public record PaymentEventView(long id, String boosterId, String eventType, String e2eId, Long amountCents,
			String detail, String createdAt) {}

	@Transactional
	public BoosterView create(String userId) {
		throttle.exigePermitido("edraw-booster-create", userId, 10, Duration.ofHours(1));
		Instant now = clock.instant();
		String id = "boost_" + UUID.randomUUID().toString().replace("-", "");
		String txid = newTxid();
		jdbc.update("insert into edraw_boosters (id,owner_user_id,txid,amount_cents,pixel_amount,method,status,payment_expires_at,created_at) "
			+ "values (?,?,?,?,?,'PIX',?,?,?)", id, userId, txid, PRICE_CENTS, PIXEL_AMOUNT, STATUS_AWAITING,
			java.sql.Timestamp.from(now.plus(Duration.ofHours(paymentExpiryHours))), java.sql.Timestamp.from(now));
		paymentEvent(id, "CREATED", null, PRICE_CENTS, "Pix gerado para " + PIXEL_AMOUNT + " pixels");
		audit.record(userId, "EDRAW_BOOSTER_CREATED", id, "{\"amountCents\":" + PRICE_CENTS + ",\"pixels\":" + PIXEL_AMOUNT + "}");
		return view(loadById(id));
	}

	private static String newTxid() {
		String alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
		java.security.SecureRandom random = new java.security.SecureRandom();
		StringBuilder value = new StringBuilder("ED");
		while (value.length() < 14) {
			value.append(alphabet.charAt(random.nextInt(alphabet.length())));
		}
		return value.toString();
	}

	private Booster loadById(String id) {
		List<Booster> found = jdbc.query("select * from edraw_boosters where id=?", (rs, n) -> mapBooster(rs), id);
		if (found.isEmpty()) {
			throw new ApiException(404, "BOOSTER_NOT_FOUND", "Booster não encontrado.");
		}
		return found.get(0);
	}

	private Booster mapBooster(java.sql.ResultSet rs) throws java.sql.SQLException {
		java.sql.Timestamp paid = rs.getTimestamp("paid_at");
		java.sql.Timestamp approved = rs.getTimestamp("approved_at");
		Object sparkCost = rs.getObject("spark_cost_mf");
		return new Booster(rs.getString("id"), rs.getString("owner_user_id"), rs.getString("txid"),
			rs.getLong("amount_cents"), rs.getInt("pixel_amount"), rs.getString("method"),
			sparkCost == null ? null : ((Number) sparkCost).longValue(), rs.getString("client_request_id"),
			rs.getString("status"), rs.getTimestamp("payment_expires_at").toInstant(),
			paid == null ? null : paid.toInstant(), rs.getString("e2e_id"),
			approved == null ? null : approved.toInstant(), rs.getString("approved_by"),
			rs.getString("support_ticket_id"), rs.getTimestamp("created_at").toInstant());
	}

	private BoosterView view(Booster booster) {
		return new BoosterView(booster.id(), booster.status(), booster.amountCents(), booster.pixelAmount(),
			booster.method(), booster.sparkCostMf(), booster.txid(), brCode.copyAndPaste(booster.txid()),
			booster.paymentExpiresAt().toString(), booster.paidAt() == null ? null : booster.paidAt().toString(),
			booster.e2eId(), booster.approvedAt() == null ? null : booster.approvedAt().toString(),
			booster.approvedBy(), booster.supportTicketId(), booster.createdAt().toString());
	}

	@Transactional(readOnly = true)
	public List<BoosterView> mine(String userId) {
		return jdbc.query("select * from edraw_boosters where owner_user_id=? order by created_at desc limit 50",
			(rs, n) -> mapBooster(rs), userId).stream().map(this::view).toList();
	}

	public List<BoosterView> adminList(String status, int limit) {
		int size = Math.max(1, Math.min(limit, 200));
		if (StringUtils.hasText(status)) {
			return jdbc.query("select * from edraw_boosters where status=? order by created_at desc limit ?",
				(rs, n) -> mapBooster(rs), status.trim().toUpperCase(Locale.ROOT), size).stream().map(this::view).toList();
		}
		return jdbc.query("select * from edraw_boosters order by created_at desc limit ?",
			(rs, n) -> mapBooster(rs), size).stream().map(this::view).toList();
	}

	public List<PaymentEventView> paymentEvents(String boosterId, int limit) {
		int size = Math.max(1, Math.min(limit, 200));
		return jdbc.query("select * from edraw_booster_payment_events "
			+ (StringUtils.hasText(boosterId) ? "where booster_id=? " : "") + "order by created_at desc,id desc limit ?",
			(rs, n) -> new PaymentEventView(rs.getLong("id"), rs.getString("booster_id"), rs.getString("event_type"),
				rs.getString("e2e_id"), rs.getObject("amount_cents") == null ? null : rs.getLong("amount_cents"),
				rs.getString("detail"), rs.getTimestamp("created_at").toInstant().toString()),
			StringUtils.hasText(boosterId) ? new Object[] { boosterId, size } : new Object[] { size });
	}

	private void paymentEvent(String boosterId, String type, String e2eId, Long amountCents, String detail) {
		jdbc.update("insert into edraw_booster_payment_events (booster_id,event_type,e2e_id,amount_cents,detail,created_at) "
			+ "values (?,?,?,?,?,?)", boosterId, type, e2eId, amountCents, detail == null ? null : truncate(detail, 1000),
			java.sql.Timestamp.from(clock.instant()));
	}

	private static String truncate(String value, int max) {
		return value.length() <= max ? value : value.substring(0, max);
	}

	/** Webhook Pix: assinatura HMAC-SHA256 do corpo cru em X-Edraw-Signature/X-Signature. */
	@Transactional
	public WebhookResult webhook(String signature, String rawBody) {
		if (!StringUtils.hasText(webhookSecret)) {
			throw new ApiException(503, "EDRAW_WEBHOOK_UNAVAILABLE", "Webhook de pagamento não configurado.");
		}
		if (rawBody == null || rawBody.isBlank() || signature == null || signature.isBlank()) {
			throw new ApiException(401, "INVALID_WEBHOOK_SIGNATURE", "Assinatura do webhook inválida.");
		}
		byte[] expected = hmac(webhookSecret, rawBody);
		byte[] informed;
		try {
			informed = HexFormat.of().parseHex(signature.trim().replaceFirst("^sha256=", ""));
		}
		catch (IllegalArgumentException failure) {
			throw new ApiException(401, "INVALID_WEBHOOK_SIGNATURE", "Assinatura do webhook inválida.");
		}
		if (!MessageDigest.isEqual(expected, informed)) {
			throw new ApiException(401, "INVALID_WEBHOOK_SIGNATURE", "Assinatura do webhook inválida.");
		}
		JsonNode body;
		try {
			body = objectMapper.readTree(rawBody);
		}
		catch (RuntimeException failure) {
			throw new ApiException(400, "INVALID_WEBHOOK_PAYLOAD", "Payload do webhook inválido.");
		}
		String txid = body.path("txid").asString("");
		String e2eId = body.path("e2eId").asString("");
		long amountCents = body.path("amountCents").asLong(-1);
		if (!StringUtils.hasText(txid) || !StringUtils.hasText(e2eId) || amountCents < 0) {
			throw new ApiException(400, "INVALID_WEBHOOK_PAYLOAD", "Webhook precisa de txid, e2eId e amountCents.");
		}
		if (e2eId.length() > 80) {
			throw new ApiException(400, "INVALID_WEBHOOK_PAYLOAD", "Identificador Pix inválido.");
		}
		List<Booster> found = jdbc.query("select * from edraw_boosters where txid=? for update",
			(rs, n) -> mapBooster(rs), txid);
		if (found.isEmpty()) {
			throw new ApiException(404, "PAYMENT_NOT_FOUND", "Pagamento do Booster não encontrado.");
		}
		Booster booster = found.get(0);
		if (amountCents != booster.amountCents()) {
			throw new ApiException(400, "PAYMENT_AMOUNT_MISMATCH", "Valor do Pix não confere com o Booster.");
		}
		return confirmLocked(booster, e2eId, "webhook:edraw", "WEBHOOK", null, true);
	}

	private byte[] hmac(String secret, String body) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			return mac.doFinal(body.getBytes(StandardCharsets.UTF_8));
		}
		catch (Exception failure) {
			throw new IllegalStateException(failure);
		}
	}

	/** Preço em faíscas (milésimos) de uma quantidade de pixels na cotação vigente. */
	public SparkQuote quoteSparks(int pixels) {
		if (pixels < 1 || pixels > 25_000) {
			throw new ApiException(400, "EDRAW_PIXELS_INVALID", "Escolha entre 1 e 25.000 pixels.");
		}
		long rateMicros = Math.max(1L, rates.currentBrlMicros());
		long rateCents = Math.max(1L, rates.currentBrlCents());
		long costMicros = pixels * (PRICE_CENTS * com.socialcoisa.rede.coin.domain.CoinRate.MICROS_PER_CENT / PIXEL_AMOUNT);
		long costMf = ceilDiv(costMicros * CoinService.SCALE, rateMicros);
		long costCents = ceilDiv(costMicros, com.socialcoisa.rede.coin.domain.CoinRate.MICROS_PER_CENT);
		return new SparkQuote(pixels, costMf, costCents, rateCents, rateMicros);
	}

	private static long ceilDiv(long numerator, long denominator) {
		return numerator / denominator + (numerator % denominator == 0 ? 0 : 1);
	}

	/** Compra pixels adicionais com faíscas, proporcional ao mesmo R$ 100 por 50x50. */
	@Transactional
	public BoosterView buyWithSparks(String userId, Integer requestedPixels, Long amountMf, String requestId) {
		String cleanRequest = StringUtils.hasText(requestId) ? requestId.trim() : null;
		if (cleanRequest != null && !cleanRequest.matches("[A-Za-z0-9_-]{8,80}")) {
			throw new ApiException(400, "INVALID_REQUEST_ID", "Identificador de compra inválido.");
		}
		if (cleanRequest != null) {
			List<Booster> existing = jdbc.query(
				"select * from edraw_boosters where owner_user_id=? and client_request_id=?",
				(rs, n) -> mapBooster(rs), userId, cleanRequest);
			if (!existing.isEmpty()) {
				return view(existing.get(0));
			}
		}
		int pixels;
		if (requestedPixels != null) {
			pixels = requestedPixels;
		}
		else if (amountMf != null && amountMf > 0) {
			long rateMicros = Math.max(1L, rates.currentBrlMicros());
			long perPixelMicros = PRICE_CENTS * com.socialcoisa.rede.coin.domain.CoinRate.MICROS_PER_CENT / PIXEL_AMOUNT;
			long computed = amountMf * rateMicros / (perPixelMicros * CoinService.SCALE);
			if (computed < 1) {
				throw new ApiException(400, "EDRAW_PIXELS_TOO_SMALL",
					"Faíscas insuficientes para comprar ao menos 1 pixel.");
			}
			pixels = (int) Math.min(computed, 25_000L);
		}
		else {
			throw new ApiException(400, "EDRAW_PIXELS_REQUIRED", "Informe a quantidade de pixels ou o valor em faíscas.");
		}
		SparkQuote quote = quoteSparks(pixels);
		if (amountMf != null && requestedPixels == null && amountMf < quote.costMf()) {
			throw new ApiException(400, "INSUFFICIENT_SPARKS", "Faíscas insuficientes para essa quantidade de pixels.");
		}
		String username = canvas.currentUsername(userId);
		coins.wallet(userId, username == null ? userId : username);
		Instant now = clock.instant();
		String id = "boost_" + UUID.randomUUID().toString().replace("-", "");
		String txid = newTxid();
		jdbc.update("insert into edraw_boosters (id,owner_user_id,txid,amount_cents,pixel_amount,method,spark_cost_mf,"
			+ "client_request_id,status,payment_expires_at,paid_at,approved_at,approved_by,created_at) "
			+ "values (?,?,?,?,?,'SPARKS',?,?,'APPROVED',?,?,?,?,?)", id, userId, txid, quote.costBrlCents(),
			quote.pixels(), quote.costMf(), cleanRequest, java.sql.Timestamp.from(now),
			java.sql.Timestamp.from(now), java.sql.Timestamp.from(now), userId, java.sql.Timestamp.from(now));
		coins.purchase(userId, quote.costMf(), "edraw-sparks:" + id,
			"Édraw: " + quote.pixels() + " pixels adicionais");
		canvas.creditBoosterPixels(userId, quote.pixels());
		paymentEvent(id, "SPARKS_PURCHASE", null, quote.costBrlCents(),
			"Pago com " + quote.costMf() + " mf; " + quote.pixels() + " pixels");
		audit.record(userId, "EDRAW_BOOSTER_SPARKS", id,
			"{\"pixels\":" + quote.pixels() + ",\"sparkCostMf\":" + quote.costMf() + "}");
		try {
			notifications.create(userId, "BOOSTER", "",
				"Pixels adicionais creditados",
				quote.pixels() + " pixels foram adicionados à sua conta do Édraw.",
				"/games?categoria=edraw", "Pintar");
		}
		catch (RuntimeException failure) {
			LOG.warn("edraw_sparks_notify_failed booster={} cause={}", id, failure.getClass().getSimpleName());
		}
		return view(loadById(id));
	}

	/**
	 * Abre chamado de suporte com o comprovante Pix para o time conferir e liberar o Booster.
	 * Um chamado por Booster; repetir devolve o mesmo chamado.
	 */
	@Transactional
	public SupportTicketResult openSupportTicket(String userId, String boosterId, String proof, String imageUrl) {
		Booster booster = loadById(boosterId);
		if (!booster.ownerUserId().equals(userId)) {
			throw new ApiException(404, "BOOSTER_NOT_FOUND", "Booster não encontrado.");
		}
		if (STATUS_APPROVED.equals(booster.status())) {
			throw new ApiException(409, "BOOSTER_ALREADY_APPROVED", "Este Booster já foi aprovado e creditado.");
		}
		if (!STATUS_AWAITING.equals(booster.status())) {
			throw new ApiException(409, "BOOSTER_NOT_PAYABLE", "Este Booster não está aguardando pagamento.");
		}
		if (booster.supportTicketId() != null) {
			return new SupportTicketResult(booster.supportTicketId(), "OPEN", booster.id(), true);
		}
		String cleanProof = proof == null ? "" : proof.trim();
		if (cleanProof.length() < 10) {
			throw new ApiException(400, "BOOSTER_PROOF_REQUIRED",
				"Cole o comprovante Pix (identificador, valor ou texto) com pelo menos 10 caracteres.");
		}
		if (cleanProof.length() > 2000) {
			throw new ApiException(400, "BOOSTER_PROOF_TOO_LONG", "Comprovante grande demais (máximo 2000 caracteres).");
		}
		String cleanImage = imageUrl == null || imageUrl.isBlank() ? null : imageUrl.trim();
		if (cleanImage != null && (!cleanImage.startsWith("https://") || cleanImage.length() > 500)) {
			throw new ApiException(400, "BOOSTER_PROOF_IMAGE_INVALID", "Anexo deve ser um link https válido.");
		}
		UserProfile profile = profiles.findById(userId)
			.orElseThrow(() -> new ApiException(404, "USER_NOT_FOUND", "Conta não encontrada."));
		String email = profile.email();
		if (!StringUtils.hasText(email) || !email.contains("@")) {
			throw new ApiException(400, "BOOSTER_CONTACT_EMAIL_REQUIRED", "A conta precisa de e-mail para o chamado.");
		}
		String subject = "Aprovar Pix do Booster " + booster.id();
		String message = "Booster: " + booster.id() + "\n"
			+ "Pixels: " + booster.pixelAmount() + "\n"
			+ "Valor: R$ 100,00\n"
			+ "Txid: " + booster.txid() + "\n"
			+ "Comprovante Pix:\n" + cleanProof;
		SupportRequest ticket = support.open(userId, subject, message, email, cleanImage, SupportCategory.BOOSTER);
		jdbc.update("update edraw_boosters set support_ticket_id=? where id=?", ticket.id(), booster.id());
		paymentEvent(booster.id(), "SUPPORT_TICKET_OPENED", null, booster.amountCents(), "Chamado " + ticket.id());
		audit.record(userId, "EDRAW_BOOSTER_SUPPORT_TICKET", booster.id(), "{\"ticketId\":\"" + ticket.id() + "\"}");
		return new SupportTicketResult(ticket.id(), ticket.status().name(), booster.id(), false);
	}

	/** Aprovação manual pelo suporte (ticket da categoria BOOSTER) ou pelo admin. */
	@Transactional
	public WebhookResult confirmBySupportTicket(String ticketId, String actorId) {
		List<Map<String, Object>> tickets = jdbc.queryForList(
			"select id,category from support_requests where id=?", ticketId);
		if (tickets.isEmpty() || !SupportCategory.BOOSTER.name().equals(String.valueOf(tickets.get(0).get("category")))) {
			throw new ApiException(404, "BOOSTER_TICKET_NOT_FOUND", "Chamado de Booster não encontrado.");
		}
		List<Booster> found = jdbc.query("select * from edraw_boosters where support_ticket_id=? for update",
			(rs, n) -> mapBooster(rs), ticketId);
		if (found.isEmpty()) {
			throw new ApiException(404, "BOOSTER_NOT_FOUND", "Booster do chamado não encontrado.");
		}
		return confirmLocked(found.get(0), null, actorId, "SUPPORT_TICKET", "Chamado " + ticketId, false);
	}

	@Transactional
	public WebhookResult confirmByAdmin(String boosterId, String actorId) {
		List<Booster> found = jdbc.query("select * from edraw_boosters where id=? for update",
			(rs, n) -> mapBooster(rs), boosterId);
		if (found.isEmpty()) {
			throw new ApiException(404, "BOOSTER_NOT_FOUND", "Booster não encontrado.");
		}
		return confirmLocked(found.get(0), null, actorId, "ADMIN", "Confirmação manual administrativa", false);
	}

	private WebhookResult confirmLocked(Booster booster, String e2eId, String actorId, String source,
			String detail, boolean requireE2e) {
		Instant now = clock.instant();
		if (STATUS_APPROVED.equals(booster.status())) {
			if (e2eId != null && booster.e2eId() != null && !e2eId.equals(booster.e2eId())) {
				throw new ApiException(409, "PAYMENT_ALREADY_CONFIRMED",
					"Este Booster já foi pago com outro identificador Pix.");
			}
			return new WebhookResult("ALREADY_APPROVED", booster.id(), booster.status(), booster.pixelAmount());
		}
		if (STATUS_EXPIRED.equals(booster.status()) || booster.paymentExpiresAt().isBefore(now)) {
			jdbc.update("update edraw_boosters set status=? where id=? and status=?",
				STATUS_EXPIRED, booster.id(), STATUS_AWAITING);
			paymentEvent(booster.id(), "EXPIRED", e2eId, booster.amountCents(), "Prazo de pagamento expirado");
			throw new ApiException(409, "PAYMENT_EXPIRED", "O prazo deste Pix expirou. Gere um novo Booster.");
		}
		if (!STATUS_AWAITING.equals(booster.status())) {
			throw new ApiException(409, "BOOSTER_NOT_PAYABLE", "Este Booster não está aguardando pagamento.");
		}
		if (requireE2e && !StringUtils.hasText(e2eId)) {
			throw new ApiException(400, "INVALID_WEBHOOK_PAYLOAD", "Informe o identificador Pix.");
		}
		if (e2eId != null) {
			Integer used = jdbc.queryForObject("select count(*) from edraw_boosters where e2e_id=? and id<>?",
				Integer.class, e2eId, booster.id());
			if (used != null && used > 0) {
				throw new ApiException(409, "PAYMENT_ALREADY_USED", "Este Pix já foi usado em outro Booster.");
			}
		}
		jdbc.update("update edraw_boosters set status=?,paid_at=?,e2e_id=?,approved_at=?,approved_by=? where id=?",
			STATUS_APPROVED, java.sql.Timestamp.from(now), e2eId, java.sql.Timestamp.from(now), actorId, booster.id());
		canvas.creditBoosterPixels(booster.ownerUserId(), booster.pixelAmount());
		paymentEvent(booster.id(), source, e2eId, booster.amountCents(), detail);
		audit.record(actorId, "EDRAW_BOOSTER_APPROVED", booster.id(),
			"{\"pixels\":" + booster.pixelAmount() + ",\"source\":\"" + source + "\"}");
		try {
			notifications.create(booster.ownerUserId(), "BOOSTER", actorId, "Booster aprovado",
				"Seu pagamento foi confirmado e " + booster.pixelAmount() + " pixels foram creditados no Édraw.",
				"/games?categoria=edraw", "Pintar");
		}
		catch (RuntimeException failure) {
			LOG.warn("edraw_booster_notify_failed booster={} cause={}", booster.id(), failure.getClass().getSimpleName());
		}
		Booster updated = loadById(booster.id());
		return new WebhookResult("APPROVED", updated.id(), updated.status(), updated.pixelAmount());
	}

	/** Expira Booster sem pagamento no prazo (chamado pelo worker agendado). */
	@Transactional
	public int expireDue() {
		Instant now = clock.instant();
		List<Booster> due = jdbc.query(
			"select * from edraw_boosters where status=? and payment_expires_at<? order by payment_expires_at limit 200",
			(rs, n) -> mapBooster(rs), STATUS_AWAITING, java.sql.Timestamp.from(now));
		int count = 0;
		for (Booster booster : due) {
			int changed = jdbc.update("update edraw_boosters set status=? where id=? and status=?",
				STATUS_EXPIRED, booster.id(), STATUS_AWAITING);
			if (changed > 0) {
				paymentEvent(booster.id(), "EXPIRED", null, booster.amountCents(), "Prazo de pagamento expirado");
				audit.record("system", "EDRAW_BOOSTER_EXPIRED", booster.id(), "{\"pixels\":" + booster.pixelAmount() + "}");
				count++;
			}
		}
		return count;
	}
}

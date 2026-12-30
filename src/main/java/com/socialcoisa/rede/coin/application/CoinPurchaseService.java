package com.socialcoisa.rede.coin.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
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

import com.socialcoisa.rede.coin.application.CoinPurchasePricing.Quote;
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
 * Compra de faíscas com Pix: a pessoa paga um dos valores fixos (R$ 5, 10, 25, 50 ou 100), a
 * taxa sai do valor pago e o líquido vira faíscas pela cotação vigente, com impacto de preço
 * proporcional à fatia do cofre comprada.
 *
 * <p>É a única porta de entrada de dinheiro real no Énóis: o cofre perde faíscas (não há emissão
 * nova, o supply de 2.000.000 continua fechado) e a pessoa recebe na carteira. Não existe venda
 * de faíscas de volta pela plataforma; o gasto dentro do site devolve faíscas ao cofre.</p>
 *
 * <p>O Pix é confirmado pelo webhook assinado ou por aprovação manual no chamado de suporte
 * (categoria SPARKS), como no Booster do Édraw. As operações são idempotentes: a ordem aprovada
 * não credita duas vezes e o mesmo Pix não pode ser usado em outra ordem.</p>
 */
@Service
public class CoinPurchaseService {

	private static final Logger LOG = LoggerFactory.getLogger(CoinPurchaseService.class);
	private static final String STATUS_AWAITING = "AWAITING_PAYMENT";
	private static final String STATUS_APPROVED = "APPROVED";
	private static final String STATUS_EXPIRED = "EXPIRED";

	private record Order(String id, String ownerUserId, String txid, long amountCents, int feeBps,
			long feeCents, long netCents, long baseRateMicros, long effectiveRateMicros, int impactBps,
			int shareBps, long sparkAmountMf, String status, Instant paymentExpiresAt, Instant paidAt,
			String e2eId, Instant approvedAt, String approvedBy, String supportTicketId, Instant createdAt) {
	}

	private final JdbcTemplate jdbc;
	private final Clock clock;
	private final CoinService coins;
	private final CoinRateService rates;
	private final SupportService support;
	private final UserProfileRepository profiles;
	private final NotificationService notifications;
	private final AuditTrail audit;
	private final ActionThrottle throttle;
	private final ObjectMapper objectMapper;
	private final BrCode brCode;
	private final CoinPurchasePricing.Params pricing;
	private final boolean enabled;
	private final int paymentExpiryHours;
	private final String webhookSecret;

	public CoinPurchaseService(JdbcTemplate jdbc, Clock clock, CoinService coins, CoinRateService rates,
			SupportService support, UserProfileRepository profiles, NotificationService notifications,
			AuditTrail audit, ActionThrottle throttle, ObjectMapper objectMapper,
			@Value("${rede.doacoes.pix.key-digits}") String chave,
			@Value("${rede.doacoes.pix.name:Apoie o Enois}") String nome,
			@Value("${rede.doacoes.pix.city:SAO PAULO}") String cidade,
			@Value("${rede.coin.purchase.enabled:true}") boolean enabled,
			@Value("${rede.coin.purchase.fee-bps:500}") int feeBps,
			@Value("${rede.coin.purchase.impact-full-bps:15000}") int impactFullBps,
			@Value("${rede.coin.purchase.max-share-bps:2000}") int maxShareBps,
			@Value("${rede.coin.purchase.payment-expiry-hours:24}") int paymentExpiryHours,
			@Value("${rede.coin.economy.min-micros:10000}") long minRateMicros,
			@Value("${rede.coin.economy.max-micros:1000000}") long maxRateMicros,
			@Value("${rede.coin.purchase.webhook-secret:}") String webhookSecret) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.coins = coins;
		this.rates = rates;
		this.support = support;
		this.profiles = profiles;
		this.notifications = notifications;
		this.audit = audit;
		this.throttle = throttle;
		this.objectMapper = objectMapper;
		this.brCode = new BrCode(new BrCode.Pix(chave, nome, cidade));
		this.enabled = enabled;
		this.pricing = new CoinPurchasePricing.Params(feeBps, impactFullBps, maxShareBps,
			minRateMicros, maxRateMicros);
		this.paymentExpiryHours = Math.max(1, Math.min(paymentExpiryHours, 168));
		this.webhookSecret = webhookSecret == null ? "" : webhookSecret;
	}

	public record QuoteView(long amountCents, long feeCents, long netCents, long baseRateMicros,
			long effectiveRateMicros, int impactBps, int shareBps, long sparkAmountMf, boolean allowed) {
	}

	public record OptionsView(boolean enabled, long feeBps, int maxShareBps, long cotacaoBrlMicros,
			long cofreMf, List<QuoteView> presets) {
	}

	public record PurchaseView(String id, String status, long amountCents, long feeBps, long feeCents,
			long netCents, long baseRateMicros, long effectiveRateMicros, int impactBps, int shareBps,
			long sparkAmountMf, String txid, String pixCopyAndPaste, String paymentExpiresAt, String paidAt,
			String e2eId, String approvedAt, String approvedBy, String supportTicketId, String createdAt) {
	}

	public record SupportTicketResult(String ticketId, String status, String purchaseId, boolean alreadyOpened) {
	}

	public record ConfirmResult(String status, String purchaseId, String purchaseStatus, long sparkAmountMf) {
	}

	/** Opções da carteira: os cinco valores fixos com a cotação/impacto calculados agora. */
	public OptionsView options() {
		if (!enabled) {
			return new OptionsView(false, pricing.feeBps(), pricing.maxShareBps(), 0, 0, List.of());
		}
		coins.ensureTreasuryReady();
		long base = rates.currentBrlMicros();
		long treasury = coins.supply().cofre();
		List<QuoteView> presets = CoinPurchasePricing.PRESET_CENTS.stream()
			.map(cents -> view(CoinPurchasePricing.quote(cents, base, treasury, pricing)))
			.toList();
		return new OptionsView(true, pricing.feeBps(), pricing.maxShareBps(), base, treasury, presets);
	}

	@Transactional
	public PurchaseView create(String userId, Long requestedCents) {
		requireEnabled();
		if (requestedCents == null || !CoinPurchasePricing.PRESET_CENTS.contains(requestedCents)) {
			throw new ApiException(400, "COIN_PURCHASE_INVALID_AMOUNT",
				"Escolha um valor de R$ 5, R$ 10, R$ 25, R$ 50 ou R$ 100.");
		}
		throttle.exigePermitido("coin-purchase-create", userId, 10, Duration.ofHours(1));
		coins.ensureTreasuryReady();
		long base = rates.currentBrlMicros();
		long treasury = coins.supply().cofre();
		Quote quote = CoinPurchasePricing.quote(requestedCents, base, treasury, pricing);
		if (!quote.allowed()) {
			throw new ApiException(409, "COIN_PURCHASE_TOO_LARGE",
				"Esse valor compraria faíscas demais do cofre agora. Escolha um valor menor.");
		}
		Instant now = clock.instant();
		String id = "cp_" + UUID.randomUUID().toString().replace("-", "");
		String txid = newTxid();
		jdbc.update("insert into coin_purchase_orders (id,owner_user_id,txid,amount_cents,fee_bps,fee_cents,"
			+ "net_cents,base_rate_micros,effective_rate_micros,impact_bps,share_bps,spark_amount_mf,status,"
			+ "payment_expires_at,created_at) values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
			id, userId, txid, quote.amountCents(), pricing.feeBps(), quote.feeCents(), quote.netCents(),
			quote.baseRateMicros(), quote.effectiveRateMicros(), quote.impactBps(), quote.shareBps(),
			quote.sparkAmountMf(), STATUS_AWAITING,
			java.sql.Timestamp.from(now.plus(Duration.ofHours(paymentExpiryHours))),
			java.sql.Timestamp.from(now));
		audit.record(userId, "COIN_PURCHASE_CREATED", id,
			"{\"amountCents\":" + quote.amountCents() + ",\"feeCents\":" + quote.feeCents()
				+ ",\"sparkAmountMf\":" + quote.sparkAmountMf() + ",\"effectiveRateMicros\":"
				+ quote.effectiveRateMicros() + "}");
		return view(loadById(id));
	}

	@Transactional(readOnly = true)
	public List<PurchaseView> mine(String userId) {
		return jdbc.query("select * from coin_purchase_orders where owner_user_id=? order by created_at desc limit 30",
			(rs, n) -> mapOrder(rs), userId).stream().map(this::view).toList();
	}

	public List<PurchaseView> adminList(String status, int limit) {
		int size = Math.max(1, Math.min(limit, 200));
		if (StringUtils.hasText(status)) {
			return jdbc.query("select * from coin_purchase_orders where status=? order by created_at desc limit ?",
				(rs, n) -> mapOrder(rs), status.trim().toUpperCase(Locale.ROOT), size).stream().map(this::view)
				.toList();
		}
		return jdbc.query("select * from coin_purchase_orders order by created_at desc limit ?",
			(rs, n) -> mapOrder(rs), size).stream().map(this::view).toList();
	}

	@Transactional
	public SupportTicketResult openSupportTicket(String userId, String purchaseId, String proof, String imageUrl) {
		Order order = loadById(purchaseId);
		if (!order.ownerUserId().equals(userId)) {
			throw new ApiException(404, "COIN_PURCHASE_NOT_FOUND", "Compra de faíscas não encontrada.");
		}
		if (STATUS_APPROVED.equals(order.status())) {
			throw new ApiException(409, "COIN_PURCHASE_ALREADY_APPROVED", "Esta compra já foi aprovada e creditada.");
		}
		if (!STATUS_AWAITING.equals(order.status())) {
			throw new ApiException(409, "COIN_PURCHASE_NOT_PAYABLE", "Esta compra não está aguardando pagamento.");
		}
		if (order.supportTicketId() != null) {
			return new SupportTicketResult(order.supportTicketId(), "OPEN", order.id(), true);
		}
		String cleanProof = proof == null ? "" : proof.trim();
		if (cleanProof.length() > 2000) {
			throw new ApiException(400, "COIN_PURCHASE_PROOF_TOO_LONG",
				"Comprovante grande demais (máximo 2000 caracteres).");
		}
		String cleanImage = imageUrl == null ? "" : imageUrl.trim();
		if (cleanImage.isEmpty()) {
			throw new ApiException(400, "COIN_PURCHASE_PROOF_REQUIRED",
				"Anexe um print do comprovante Pix para o suporte conferir.");
		}
		if (!cleanImage.startsWith("https://") || cleanImage.length() > 500) {
			throw new ApiException(400, "COIN_PURCHASE_PROOF_IMAGE_INVALID", "Anexo deve ser um link https válido.");
		}
		UserProfile profile = profiles.findById(userId)
			.orElseThrow(() -> new ApiException(404, "USER_NOT_FOUND", "Conta não encontrada."));
		String email = profile.email();
		if (!StringUtils.hasText(email) || !email.contains("@")) {
			throw new ApiException(400, "COIN_PURCHASE_CONTACT_EMAIL_REQUIRED",
				"A conta precisa de e-mail para o chamado.");
		}
		String subject = "Aprovar Pix de Faíscas " + order.id();
		String message = "Compra de faíscas: " + order.id() + "\n"
			+ "Valor: " + brl(order.amountCents()) + "\n"
			+ "Taxa: " + brl(order.feeCents()) + "\n"
			+ "Líquido: " + brl(order.netCents()) + "\n"
			+ "Faíscas: " + faiscas(order.sparkAmountMf()) + "\n"
			+ "Txid: " + order.txid() + "\n"
			+ "Print do comprovante anexado."
			+ (cleanProof.isEmpty() ? "" : "\nObservação:\n" + cleanProof);
		SupportRequest ticket = support.open(userId, subject, message, email, cleanImage, SupportCategory.SPARKS);
		jdbc.update("update coin_purchase_orders set support_ticket_id=? where id=?", ticket.id(), order.id());
		audit.record(userId, "COIN_PURCHASE_SUPPORT_TICKET", order.id(), "{\"ticketId\":\"" + ticket.id() + "\"}");
		return new SupportTicketResult(ticket.id(), ticket.status().name(), order.id(), false);
	}

	/** Webhook Pix assinado (HMAC-SHA256 do corpo cru em X-Coin-Signature/X-Signature). */
	@Transactional
	public ConfirmResult webhook(String signature, String rawBody) {
		if (!StringUtils.hasText(webhookSecret)) {
			throw new ApiException(503, "COIN_PURCHASE_WEBHOOK_UNAVAILABLE", "Webhook de pagamento não configurado.");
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
		List<Order> found = jdbc.query("select * from coin_purchase_orders where txid=? for update",
			(rs, n) -> mapOrder(rs), txid);
		if (found.isEmpty()) {
			throw new ApiException(404, "PAYMENT_NOT_FOUND", "Pagamento de faíscas não encontrado.");
		}
		Order order = found.get(0);
		if (amountCents != order.amountCents()) {
			throw new ApiException(400, "PAYMENT_AMOUNT_MISMATCH", "Valor do Pix não confere com a compra.");
		}
		return confirmLocked(order, e2eId, "webhook:coin", "WEBHOOK", null, true);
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

	@Transactional
	public ConfirmResult confirmBySupportTicket(String ticketId, String actorId) {
		List<Map<String, Object>> tickets = jdbc.queryForList(
			"select id,category from support_requests where id=?", ticketId);
		if (tickets.isEmpty() || !SupportCategory.SPARKS.name().equals(String.valueOf(tickets.get(0).get("category")))) {
			throw new ApiException(404, "COIN_PURCHASE_TICKET_NOT_FOUND", "Chamado de faíscas não encontrado.");
		}
		List<Order> found = jdbc.query("select * from coin_purchase_orders where support_ticket_id=? for update",
			(rs, n) -> mapOrder(rs), ticketId);
		if (found.isEmpty()) {
			throw new ApiException(404, "COIN_PURCHASE_NOT_FOUND", "Compra do chamado não encontrada.");
		}
		return confirmLocked(found.get(0), null, actorId, "SUPPORT_TICKET", "Chamado " + ticketId, false);
	}

	@Transactional
	public ConfirmResult confirmByAdmin(String purchaseId, String actorId) {
		List<Order> found = jdbc.query("select * from coin_purchase_orders where id=? for update",
			(rs, n) -> mapOrder(rs), purchaseId);
		if (found.isEmpty()) {
			throw new ApiException(404, "COIN_PURCHASE_NOT_FOUND", "Compra de faíscas não encontrada.");
		}
		return confirmLocked(found.get(0), null, actorId, "ADMIN", "Confirmação manual administrativa", false);
	}

	private ConfirmResult confirmLocked(Order order, String e2eId, String actorId, String source, String detail,
			boolean requireE2e) {
		Instant now = clock.instant();
		if (STATUS_APPROVED.equals(order.status())) {
			if (e2eId != null && order.e2eId() != null && !e2eId.equals(order.e2eId())) {
				throw new ApiException(409, "PAYMENT_ALREADY_CONFIRMED",
					"Esta compra já foi paga com outro identificador Pix.");
			}
			return new ConfirmResult("ALREADY_APPROVED", order.id(), order.status(), order.sparkAmountMf());
		}
		if (STATUS_EXPIRED.equals(order.status()) || order.paymentExpiresAt().isBefore(now)) {
			jdbc.update("update coin_purchase_orders set status=? where id=? and status=?",
				STATUS_EXPIRED, order.id(), STATUS_AWAITING);
			audit.record("system", "COIN_PURCHASE_EXPIRED", order.id(), "{\"source\":\"" + source + "\"}");
			throw new ApiException(409, "PAYMENT_EXPIRED", "O prazo deste Pix expirou. Gere uma nova compra.");
		}
		if (!STATUS_AWAITING.equals(order.status())) {
			throw new ApiException(409, "COIN_PURCHASE_NOT_PAYABLE", "Esta compra não está aguardando pagamento.");
		}
		if (requireE2e && !StringUtils.hasText(e2eId)) {
			throw new ApiException(400, "INVALID_WEBHOOK_PAYLOAD", "Informe o identificador Pix.");
		}
		if (e2eId != null) {
			Integer used = jdbc.queryForObject("select count(*) from coin_purchase_orders where e2e_id=? and id<>?",
				Integer.class, e2eId, order.id());
			if (used != null && used > 0) {
				throw new ApiException(409, "PAYMENT_ALREADY_USED", "Este Pix já foi usado em outra compra.");
			}
		}
		jdbc.update("update coin_purchase_orders set status=?,paid_at=?,e2e_id=?,approved_at=?,approved_by=? where id=?",
			STATUS_APPROVED, java.sql.Timestamp.from(now), e2eId, java.sql.Timestamp.from(now), actorId,
			order.id());
		coins.sellSparks(order.ownerUserId(), order.sparkAmountMf(), "compra-faisca:" + order.id(),
			"Compra de faíscas com Pix (" + brl(order.amountCents()) + ")");
		// A procura real move a referência para cima imediatamente: a próxima compra já parte
		// do preço efetivo pago nesta (nunca abaixo da cotação vigente).
		long current = rates.latest().brlMicros();
		if (order.effectiveRateMicros() > current) {
			rates.publish(order.effectiveRateMicros(), "Compra de faíscas " + order.id());
		}
		audit.record(actorId, "COIN_PURCHASE_APPROVED", order.id(),
			"{\"sparkAmountMf\":" + order.sparkAmountMf() + ",\"amountCents\":" + order.amountCents()
				+ ",\"feeCents\":" + order.feeCents() + ",\"source\":\"" + source + "\"}");
		try {
			notifications.create(order.ownerUserId(), "CARTEIRA", actorId, "Faíscas creditadas",
				faiscas(order.sparkAmountMf()) + " foram adicionadas à sua carteira.",
				"/carteira", "Ver carteira");
		}
		catch (RuntimeException failure) {
			LOG.warn("coin_purchase_notify_failed purchase={} cause={}", order.id(),
				failure.getClass().getSimpleName());
		}
		return new ConfirmResult("APPROVED", order.id(), STATUS_APPROVED, order.sparkAmountMf());
	}

	/** Expira ordens de Pix sem pagamento dentro do prazo (worker periódico). */
	@Transactional
	public int expireDue() {
		Instant now = clock.instant();
		List<Order> due = jdbc.query(
			"select * from coin_purchase_orders where status=? and payment_expires_at<? order by payment_expires_at limit 200",
			(rs, n) -> mapOrder(rs), STATUS_AWAITING, java.sql.Timestamp.from(now));
		int count = 0;
		for (Order order : due) {
			int changed = jdbc.update("update coin_purchase_orders set status=? where id=? and status=?",
				STATUS_EXPIRED, order.id(), STATUS_AWAITING);
			if (changed > 0) {
				audit.record("system", "COIN_PURCHASE_EXPIRED", order.id(), "{\"trigger\":\"worker\"}");
				count++;
			}
		}
		return count;
	}

	private void requireEnabled() {
		if (!enabled) {
			throw new ApiException(503, "COIN_PURCHASE_DISABLED", "A compra de faíscas está desativada.");
		}
	}

	private Order loadById(String id) {
		List<Order> found = jdbc.query("select * from coin_purchase_orders where id=?",
			(rs, n) -> mapOrder(rs), id);
		if (found.isEmpty()) {
			throw new ApiException(404, "COIN_PURCHASE_NOT_FOUND", "Compra de faíscas não encontrada.");
		}
		return found.get(0);
	}

	private Order mapOrder(java.sql.ResultSet rs) throws java.sql.SQLException {
		java.sql.Timestamp paid = rs.getTimestamp("paid_at");
		java.sql.Timestamp approved = rs.getTimestamp("approved_at");
		return new Order(rs.getString("id"), rs.getString("owner_user_id"), rs.getString("txid"),
			rs.getLong("amount_cents"), rs.getInt("fee_bps"), rs.getLong("fee_cents"), rs.getLong("net_cents"),
			rs.getLong("base_rate_micros"), rs.getLong("effective_rate_micros"), rs.getInt("impact_bps"),
			rs.getInt("share_bps"), rs.getLong("spark_amount_mf"), rs.getString("status"),
			rs.getTimestamp("payment_expires_at").toInstant(),
			paid == null ? null : paid.toInstant(), rs.getString("e2e_id"),
			approved == null ? null : approved.toInstant(), rs.getString("approved_by"),
			rs.getString("support_ticket_id"), rs.getTimestamp("created_at").toInstant());
	}

	private PurchaseView view(Order o) {
		return new PurchaseView(o.id(), o.status(), o.amountCents(), o.feeBps(), o.feeCents(), o.netCents(),
			o.baseRateMicros(), o.effectiveRateMicros(), o.impactBps(), o.shareBps(), o.sparkAmountMf(),
			o.txid(), brCode.copyAndPaste(o.txid(), o.amountCents()),
			o.paymentExpiresAt().toString(), o.paidAt() == null ? null : o.paidAt().toString(), o.e2eId(),
			o.approvedAt() == null ? null : o.approvedAt().toString(), o.approvedBy(), o.supportTicketId(),
			o.createdAt().toString());
	}

	private QuoteView view(Quote q) {
		return new QuoteView(q.amountCents(), q.feeCents(), q.netCents(), q.baseRateMicros(),
			q.effectiveRateMicros(), q.impactBps(), q.shareBps(), q.sparkAmountMf(), q.allowed());
	}

	private static String newTxid() {
		String alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
		SecureRandom random = new SecureRandom();
		StringBuilder value = new StringBuilder("CF");
		while (value.length() < 14) {
			value.append(alphabet.charAt(random.nextInt(alphabet.length())));
		}
		return value.toString();
	}

	private static String brl(long cents) {
		return String.format(Locale.ROOT, "R$ %d,%02d", cents / 100, Math.abs(cents % 100));
	}

	private static String faiscas(long mf) {
		return String.format(Locale.ROOT, "%.3f faíscas", mf / 1000.0);
	}
}

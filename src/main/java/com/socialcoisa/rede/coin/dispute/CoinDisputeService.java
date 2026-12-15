package com.socialcoisa.rede.coin.dispute;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.coin.application.port.out.CoinDisputeRepository;
import com.socialcoisa.rede.coin.application.port.out.CoinLedgerRepository;
import com.socialcoisa.rede.coin.domain.CoinAccount;
import com.socialcoisa.rede.coin.domain.CoinDispute;
import com.socialcoisa.rede.coin.domain.CoinEntry;
import com.socialcoisa.rede.coin.economy.fee.FeeStore;
import com.socialcoisa.rede.moderation.application.ModerationService;
import com.socialcoisa.rede.moderation.application.SanctionService;
import com.socialcoisa.rede.moderation.domain.ReportReason;
import com.socialcoisa.rede.moderation.domain.TargetType;
import com.socialcoisa.rede.notifications.application.NotificationService;
import com.socialcoisa.rede.profile.application.port.out.AccountIdentity;
import com.socialcoisa.rede.profile.application.port.out.UserProfileRepository;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.TextFieldLimit;

/**
 * Contestação de transferência (golpe): a vítima contesta dentro de 7 dias e a disputa
 * entra PELO MESMO FLUXO de denúncia (vira denúncia SCAM contra o receptor na fila de
 * moderação). Decisão:
 * <ul>
 *   <li><b>verdadeira</b> → a transferência é REVERTIDA no ledger (espelho), o golpista
 *   é restrito pela sanção da denúncia e a vítima recebe o valor de volta;</li>
 *   <li><b>falsa</b> → a sanção vai para QUEM CONTOU (contester de má-fé).</li>
 * </ul>
 *
 * <p>Antes de decidir, o admin abre a {@link #investigationView(String)} — só leitura — e pode
 * deixar a contestação em INVESTIGATING ({@link #investigate}) enquanto olha. Nenhuma decisão é
 * automática: a view mostra fatos e divergências objetivas, nunca um veredito.</p>
 */
@Service
public class CoinDisputeService {

	/** Janela para contestar: 7 dias (depois disso, o Pix-é-Pix). */
	public static final Duration CONTEST_WINDOW = Duration.ofDays(7);
	private final CoinDisputeRepository disputes;
	private final CoinLedgerRepository ledger;
	private final CoinService coins;
	private final ModerationService moderation;
	private final SanctionService sanctions;
	private final com.socialcoisa.rede.profile.application.port.out.UserProfileRepository profiles;
	private final com.socialcoisa.rede.notifications.application.NotificationService notifications;
	private final com.socialcoisa.rede.moderation.application.port.out.ReportRepository reportRepository;
	private final FeeStore fees;
	private final Clock clock;

	public CoinDisputeService(CoinDisputeRepository disputes, CoinLedgerRepository ledger, CoinService coins,
			ModerationService moderation, SanctionService sanctions,
			com.socialcoisa.rede.profile.application.port.out.UserProfileRepository profiles,
			com.socialcoisa.rede.notifications.application.NotificationService notifications,
			com.socialcoisa.rede.moderation.application.port.out.ReportRepository reportRepository, FeeStore fees,
			Clock clock) {
		this.disputes = disputes;
		this.ledger = ledger;
		this.coins = coins;
		this.moderation = moderation;
		this.sanctions = sanctions;
		this.profiles = profiles;
		this.notifications = notifications;
		this.reportRepository = reportRepository;
		this.fees = fees;
		this.clock = clock;
	}

	/** A vítima (remetente) contesta a transferência. */
	@Transactional
	public CoinDispute contest(String senderId, String entryRef, String reason, String description) {
		// Os tetos sao os das COLUNAS (`coin_disputes.reason varchar(400)`, `description varchar(1000)`).
		TextFieldLimit.check("DISPUTE_FIELD_TOO_LONG", "motivo", reason, 400);
		TextFieldLimit.check("DISPUTE_FIELD_TOO_LONG", "descricao", description, 1000);
		if (!StringUtils.hasText(reason) || !StringUtils.hasText(description) || description.trim().length() < 20) {
			throw new ApiException(400, "CONTESTATION_DETAILS_REQUIRED",
				"Explica o que aconteceu em pelo menos 20 caracteres.");
		}
		CoinEntry transfer = originalTransfer(senderId, entryRef);
		if (Duration.between(transfer.createdAt(), Instant.now(clock)).compareTo(CONTEST_WINDOW) > 0) {
			throw new ApiException(403, "CONTEST_WINDOW_CLOSED",
				"O prazo para contestar (7 dias) já fechou.");
		}
		if (disputes.existsByEntryRef(entryRef)) {
			throw new ApiException(409, "ALREADY_CONTESTED", "Esta transferência já foi contestada.");
		}
		long valorReal = Math.abs(transfer.amount());
		String receiverId = resolveReceiver(entryRef, senderId, valorReal);
		String reportDescription = "Contestação de transação (golpe): " + description.trim();
		var report = moderation.report(senderId, TargetType.USER, receiverId, ReportReason.SCAM, reportDescription);
		CoinDispute dispute = disputes.save(CoinDispute.open("cdisp_" + UUID.randomUUID().toString().replace("-", ""),
			entryRef, senderId, receiverId, valorReal, reason.trim(), description.trim(), report.id(),
			Instant.now(clock)));
		notifications.create(receiverId, "MODERACAO", senderId, "Transferência contestada",
			"Uma transferência que você recebeu foi contestada como golpe. Uma pessoa do time vai analisar os dois lados.",
			"/api/penalidades", "Ver");
		// O remetente também é avisado: a transferência só está "em análise" até alguém decidir — e ele
		// não pode supor que o valor já voltou (só o "procede" devolve).
		notifications.create(senderId, "MODERACAO", senderId, "Contestação registrada",
			"Recebemos a sua contestação. Ainda não há decisão: o valor continua com quem recebeu até a moderação analisar.",
			"/api/carteira", "Ver carteira");
		return dispute;
	}

	/** Decisão VERDADEIRA: reverte a transferência e restringe o golpista (pela denúncia). */
	@Transactional
	public CoinDispute uphold(String disputeId, String reviewerId, String note) {
		CoinDispute dispute = pending(disputeId);
		String noteTrimmed = requireDecisionNote(note);
		Instant now = Instant.now(clock);
		// O ref da reversão é o DA TRANSFERÊNCIA, não o da disputa: é dele que a taxa paga volta
		// junto. Duas decisões sobre a mesma transferência continuam barradas antes (a violação da
		// regra "uma contestação por transferência" derruba a segunda transação inteira).
		coins.reverseTransfer(dispute.receiverId(), dispute.senderId(), dispute.amount(), dispute.entryRef(),
			"Reversão por contestação aceita (" + dispute.id() + ")");
		CoinDispute saved = disputes.save(dispute.uphold(reviewerId, noteTrimmed, now));
		reportRepository.findById(dispute.reportId()).ifPresent(report ->
			sanctions.applyForReport(report, "Golpe confirmado por contestação de transação (" + dispute.id() + ")"));
		notifications.create(dispute.senderId(), "MODERACAO", reviewerId, "Contestação aceita",
			"A transferência contestada foi REVERTIDA e o valor voltou para a sua carteira.",
			"/api/carteira", "Ver carteira");
		return saved;
	}

	/** Decisão FALSA: a sanção vai para quem contestou de má-fé. */
	@Transactional
	public CoinDispute reject(String disputeId, String reviewerId, String note) {
		CoinDispute dispute = pending(disputeId);
		String noteTrimmed = requireDecisionNote(note);
		Instant now = Instant.now(clock);
		CoinDispute saved = disputes.save(dispute.reject(reviewerId, noteTrimmed, now));
		sanctions.restrictUser(dispute.senderId(), saved.id(),
			"Contestação de transação julgada FALSA pela moderação (" + dispute.id() + ")");
		notifications.create(dispute.senderId(), "SANCAO", reviewerId, "Contestação não procedeu",
			"A contestação foi analisada e julgada infundada. Sua conta foi restrita; se foi um erro, você pode recorrer.",
			"/api/penalidades", "Recorrer");
		return saved;
	}

	/**
	 * "Deixar em investigação": nada muda no dinheiro. Fica registrado QUEM pegou e DESDE QUANDO
	 * (a trilha), e a contestação continua na fila. Serve para o admin que só quer olhar depois.
	 */
	@Transactional
	public CoinDispute investigate(String disputeId, String adminId) {
		CoinDispute dispute = disputes.lockById(disputeId)
			.orElseThrow(() -> new ApiException(404, "DISPUTE_NOT_FOUND", "Contestação não encontrada."))
			.requireOpen();
		return disputes.save(dispute.investigate(adminId, Instant.now(clock)));
	}

	public List<CoinDispute> pending(int limit) {
		return disputes.findPending(limit);
	}

	public List<CoinDispute> bySender(String senderId) {
		return disputes.findBySender(senderId);
	}

	/**
	 * O retrato investigativo de UMA contestação. SÓ LEITURA: nada cria conta, crédito, sanção
	 * ou notificação. A ordem é: o registro da contestação, os dois lados, a transferência no
	 * ledger, a denúncia, o que a reversão exigiria e as divergências OBJETIVAS entre esses dados.
	 */
	@Transactional(readOnly = true)
	public DisputeInvestigationView investigationView(String disputeId) {
		CoinDispute d = disputes.findById(disputeId)
			.orElseThrow(() -> new ApiException(404, "DISPUTE_NOT_FOUND", "Contestação não encontrada."));
		Map<String, AccountIdentity> ids = profiles
			.identitiesOf(List.of(d.senderId(), d.receiverId())).stream()
			.collect(java.util.stream.Collectors.toMap(AccountIdentity::id, i -> i, (a, b) -> a));
		List<CoinDispute> senderList = disputes.findBySender(d.senderId());
		List<CoinDispute> receiverList = disputes.findByReceiver(d.receiverId());
		DisputeInvestigationView.Party sender = party(d.senderId(), ids.get(d.senderId()), senderList, receiverList);
		DisputeInvestigationView.Party receiver = party(d.receiverId(), ids.get(d.receiverId()), receiverList,
			senderList);
		DisputeInvestigationView.Transfer transfer = transfer(d);
		DisputeInvestigationView.ReportInfo report = report(d);
		DisputeInvestigationView.Reversal reversal = reversal(d, receiver);
		List<String> inconsistencies = inconsistencies(d, sender, receiver, transfer, report, reversal);
		return new DisputeInvestigationView(d.id(), d.state().name(), d.entryRef(), d.amount(), d.reason(),
			d.description(), iso(d.createdAt()), d.reviewNote(), d.reviewedBy(), iso(d.reviewedAt()), sender,
			receiver, transfer, report, summaries(senderList), summaries(receiverList), reversal, inconsistencies);
	}

	/** A view da disputa (para o app e a fila de moderação). */
	public static Map<String, Object> disputeView(CoinDispute d) {
		Map<String, Object> view = new LinkedHashMap<>();
		view.put("id", d.id());
		view.put("entryRef", d.entryRef());
		view.put("amount", d.amount());
		view.put("reason", d.reason());
		view.put("state", d.state().name());
		view.put("createdAt", d.createdAt().toString());
		if (d.reviewNote() != null) {
			view.put("reviewNote", d.reviewNote());
		}
		if (d.investigatingBy() != null) {
			view.put("investigatingBy", d.investigatingBy());
			view.put("investigatingSince", d.investigatingSince().toString());
		}
		return view;
	}

	// --- investigação -------------------------------------------------------

	private DisputeInvestigationView.Party party(String id, AccountIdentity identity, List<CoinDispute> opened,
			List<CoinDispute> received) {
		Optional<CoinAccount> account = ledger.findAccount(id);
		boolean restricted = sanctions.isRestricted(id);
		return new DisputeInvestigationView.Party(id, identity == null ? null : identity.username(),
			identity == null ? null : identity.name(), restricted, account.isPresent(),
			account.map(CoinAccount::balance).orElse(0L), ledger.balanceFromLedger(id), restricted ? 1 : 0,
			opened.size(), received.size(), count(opened, CoinDispute.State.UPHELD),
			count(opened, CoinDispute.State.REJECTED),
			count(opened, CoinDispute.State.OPEN) + count(opened, CoinDispute.State.INVESTIGATING));
	}

	private DisputeInvestigationView.Transfer transfer(CoinDispute d) {
		Optional<CoinEntry> out = ledger.findByAccountIdAndRefIdAndKind(d.senderId(), d.entryRef(),
			CoinEntry.Kind.TRANSFER_OUT);
		Optional<CoinEntry> in = ledger.findByRefIdAndKind(d.entryRef(), CoinEntry.Kind.TRANSFER_IN);
		List<CoinEntry> reversals = reversalEntries(d);
		long feeReturned = reversals.stream().filter(r -> feeReturnRef(d).equals(r.refId()))
			.mapToLong(CoinEntry::amount).sum();
		return new DisputeInvestigationView.Transfer(d.entryRef(),
			out.map(e -> Math.abs(e.amount())).orElse(0L), in.map(CoinEntry::amount).orElse(0L),
			out.map(CoinEntry::message).orElse(null), fees.event(d.entryRef()).map(FeeStore.FeeEventView::feeMf).orElse(0L),
			fees.event(d.entryRef()).map(FeeStore.FeeEventView::exempt).orElse(false), feeReturned > 0,
			!reversals.isEmpty(), out.map(e -> iso(e.createdAt())).orElse(null));
	}

	private DisputeInvestigationView.ReportInfo report(CoinDispute d) {
		return reportRepository.findById(d.reportId())
			.map(r -> new DisputeInvestigationView.ReportInfo(r.id(), r.reason().name(), r.status().name(),
				iso(r.createdAt())))
			.orElse(null);
	}

	private DisputeInvestigationView.Reversal reversal(CoinDispute d, DisputeInvestigationView.Party receiver) {
		// Reversão JÁ feita = o espelho do valor (o da taxa, `:taxa`, só vem junto com ele).
		boolean frozen = reversalEntries(d).stream().anyMatch(e -> d.entryRef().equals(e.refId()));
		long fee = fees.event(d.entryRef()).map(FeeStore.FeeEventView::feeMf).orElse(0L);
		long feeToReturn = frozen ? 0L : fee;
		// Mesma comparação de `CoinService.reverseTransfer`: o saldo que ela usa é o da conta (snapshot).
		boolean possible = !frozen && receiver.hasWallet() && receiver.balanceSnapshot() >= d.amount();
		return new DisputeInvestigationView.Reversal(possible, d.amount(), frozen, receiver.balanceSnapshot(),
			receiver.balanceLedger(), feeToReturn);
	}

	private List<DisputeInvestigationView.DisputeSummary> summaries(List<CoinDispute> list) {
		return list.stream()
			.map(x -> new DisputeInvestigationView.DisputeSummary(x.id(), x.state().name(), x.amount(), x.reason(),
				iso(x.createdAt())))
			.limit(20)
			.toList();
	}

	/**
	 * Divergências OBJETIVAS, cada uma uma frase de fato — nunca "provavelmente golpe" nem
	 * "provavelmente mentira". Lista vazia = os registros batem entre si, nada mais.
	 */
	private List<String> inconsistencies(CoinDispute d, DisputeInvestigationView.Party sender,
			DisputeInvestigationView.Party receiver, DisputeInvestigationView.Transfer t,
			DisputeInvestigationView.ReportInfo report, DisputeInvestigationView.Reversal reversal) {
		List<String> out = new ArrayList<>();
		if (!t.alreadyReversed() && !d.pending()) {
			out.add("A contestação está " + d.state().name() + " mas a reversão não existe no ledger.");
		}
		if (t.alreadyReversed() && d.pending()) {
			out.add("A reversão já existe no ledger mas a contestação está " + d.state().name() + ".");
		}
		if (t.senderAmount() != d.amount()) {			out.add("O valor debitado do remetente (" + t.senderAmount() + ") difere do contestado (" + d.amount() + ").");
		}
		if (t.receiverAmount() != d.amount()) {
			out.add("O valor creditado na conta que recebeu (" + t.receiverAmount() + ") difere do contestado ("
				+ d.amount() + ").");
		}
		if (t.senderAmount() > 0 && t.receiverAmount() > 0 && t.senderAmount() != t.receiverAmount()) {
			out.add("Remetente e receptor têm valores diferentes no mesmo ref.");
		}
		if (receiver.hasWallet() && receiver.balanceSnapshot() != receiver.balanceLedger()) {
			out.add("O saldo da conta que recebeu diverge do ledger (snapshot " + receiver.balanceSnapshot()
				+ " × reconstruído " + receiver.balanceLedger() + ").");
		}
		if (sender.hasWallet() && sender.balanceSnapshot() != sender.balanceLedger()) {
			out.add("O saldo do remetente diverge do ledger (snapshot " + sender.balanceSnapshot()
				+ " × reconstruído " + sender.balanceLedger() + ").");
		}
		if (!reversal.possible() && !reversal.frozen()) {
			out.add("A devolução não é possível agora: a conta que recebeu tem " + reversal.receiverBalance()
				+ " e o valor contestado é " + d.amount() + ".");
		}
		if (report == null) {
			out.add("A denúncia ligada à contestação não foi encontrada.");
		}
		else if ("DISMISSED".equals(report.status())) {
			out.add("A denúncia ligada à contestação foi arquivada.");
		}
		return out;
	}

	// --- auxiliares ----------------------------------------------------------

	/**
	 * A transferência REAL da vítima com este ref. O mesmo ledger guarda FEE_OUT com o mesmo ref, e
	 * os dois lançamentos caem no mesmo instante (~microssegundos): quem manda é o TIPO, não a hora.
	 * Ler só a linha mais antiga do ref devolvia o FEE_OUT na corrida e a contestação de uma
	 * transferência real virava 404.
	 */
	private CoinEntry originalTransfer(String senderId, String entryRef) {
		return ledger.findByAccountIdAndRefIdAndKind(senderId, entryRef, CoinEntry.Kind.TRANSFER_OUT)
			.orElseThrow(() -> new ApiException(404, "TRANSFER_NOT_FOUND",
				"Transferência não encontrada nessa conta."));
	}

	/**
	 * Os espelhos da reversão na conta do remetente com o ref da transferência (o valor) ou o ref
	 * da taxa (`:taxa`). Lê as últimas entradas da conta: no ref da transferência só existe
	 * TRANSFER_OUT antes da decisão, e os REVERSAL_IN depois dela.
	 */
	private List<CoinEntry> reversalEntries(CoinDispute d) {
		String feeRef = feeReturnRef(d);
		return ledger.recentEntries(d.senderId(), 100).stream()
			.filter(e -> e.kind() == CoinEntry.Kind.REVERSAL_IN)
			.filter(e -> d.entryRef().equals(e.refId()) || feeRef.equals(e.refId()))
			.toList();
	}

	/** `CoinService.reverseTransfer` devolve a taxa com ref própria: `<ref da transferência>:taxa`. */
	private static String feeReturnRef(CoinDispute d) {
		return d.entryRef() + ":taxa";
	}

	/**
	 * A contestação para decidir: travada (FOR UPDATE) e obrigatoriamente pendente. O lock serializa
	 * dois deferires simultâneos; o estado garante que deferir depois de rejeitar (ou rejeitar duas
	 * vezes) recusa com 409 em vez de reverter duas vezes a transferência.
	 */
	private CoinDispute pending(String id) {
		return disputes.lockById(id)
			.orElseThrow(() -> new ApiException(404, "DISPUTE_NOT_FOUND", "Contestação não encontrada."))
			.requireOpen();
	}

	/** A decisão é financeira e punitiva: sem nota, o histórico não explica nada a quem recorrer. */
	private static String requireDecisionNote(String note) {
		if (!StringUtils.hasText(note)) {
			throw new ApiException(400, "DECISION_NOTE_REQUIRED",
				"Escreve uma nota com a justificativa da decisão (o que pesou para deferir ou rejeitar).");
		}
		String trimmed = note.trim();
		TextFieldLimit.check("DISPUTE_FIELD_TOO_LONG", "nota", trimmed, 500);
		if (trimmed.length() < 10) {
			throw new ApiException(400, "DECISION_NOTE_REQUIRED",
				"A nota da decisão precisa explicar o motivo (pelo menos 10 caracteres).");
		}
		return trimmed;
	}

	/** O receptor da transferência: quem recebeu o TRANSFER_IN com o MESMO ref. */
	private String resolveReceiver(String entryRef, String senderId, long amount) {
		var inEntry = ledger.findByRefIdAndKind(entryRef, CoinEntry.Kind.TRANSFER_IN);
		return inEntry
			.filter(e -> e.amount() == amount && !e.accountId().equals(senderId))
			.map(CoinEntry::accountId)
			.orElseGet(() -> ledger.findByRefIdAndKind(entryRef, CoinEntry.Kind.ESCROW_IN)
				.filter(e -> !e.accountId().equals(senderId))
				.map(CoinEntry::accountId)
				.orElseThrow(() -> new ApiException(409, "RECEIVER_NOT_FOUND",
					"Não foi possível identificar quem recebeu esta transferência.")));
	}

	private static int count(List<CoinDispute> list, CoinDispute.State state) {
		return (int) list.stream().filter(x -> x.state() == state).count();
	}

	private static String iso(Instant at) {
		return at == null ? null : at.toString();
	}
}

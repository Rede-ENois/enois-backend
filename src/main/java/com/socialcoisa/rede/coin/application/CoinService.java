package com.socialcoisa.rede.coin.application;

import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.socialcoisa.rede.coin.application.port.out.CoinLedgerRepository;
import com.socialcoisa.rede.coin.application.port.out.UserStreakRepository;
import com.socialcoisa.rede.coin.domain.CoinAccount;
import com.socialcoisa.rede.coin.domain.CoinEntry;
import com.socialcoisa.rede.coin.economy.fee.FeePolicy;
import com.socialcoisa.rede.coin.economy.fee.FeeStore;
import com.socialcoisa.rede.coin.domain.CoinRate;
import com.socialcoisa.rede.coin.domain.CoinEntryPage;
import com.socialcoisa.rede.coin.domain.UserStreak;
import com.socialcoisa.rede.shared.security.ActionThrottle;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * A faísca: a moeda interna do Énóis.
 *
 * Supply FIXO definido no genesis (nunca há emissão posterior): a tesouraria nasce com um
 * volume interno fixo e é DELA que saem o airdrop (100 por conta) e os ganhos. Transferências
 * P2P movem faíscas entre contas sem criar nem queimar. Estilo Pix: instantânea, por chave
 * (username), irreversível — a moderação reverte com lançamento espelho, nunca DELETE.
 *
 * Integridade: ledger append-only com hash encadeado por conta + snapshot otimista +
 * idempotência por (conta, chave). O total da rede não é público.
 */
@Service
public class CoinService {

	private static final Logger LOG = LoggerFactory.getLogger(CoinService.class);

	public static final String TREASURY_ACCOUNT = "coin_tesouraria";
	/** Conta de RETENÇÃO do escrow: não pertence a ninguém; as faíscas ficam paradas aqui. */
	public static final String ESCROW_ACCOUNT = "coin_escrow";
	/** Menor gasto que um jogo pede: o teto que o pedido respeita (GameService). */
	public static final long MIN_GAME_SPEND = 20L;
	/** Taxa da plataforma sobre vendas (Fase 4/D1): 10% do preço, ida para a tesouraria. */
	public static final long MARKETPLACE_FEE_PERCENT = 10L;
	/**
	 * A faísca é FRACIONADA: o ledger inteiro conta MILÉSIMOS (1 faísca = 1.000 mf),
	 * como os centavos do real — inteiro no banco (sem float), decimal na tela. O
	 * fracionamento existe porque a cotação de referência pode dar centavos por faísca.
	 */
	public static final long SCALE = 1_000L;

	public static long FAIS(long f) {
		return f * SCALE;
	}

	/** Volume interno fixo do genesis. Não é público; nunca muda. */
	private static final long TREASURY_GENESIS = FAIS(2_000_000L);
	public static final long AIRDROP_PER_USER = FAIS(100L);
	/**
	 * Presença diária: 3/dia e bônus de 3 a cada 7 dias seguidos (dia 7, 14, 21...). Valores FIXOS
	 * em faíscas: recompensa passiva não é convertida pela cotação (só entrega paga por valor em
	 * reais se converte). Recompensas já pagas nunca são recalculadas.
	 */
	public static final long DAILY_PRESENCE = FAIS(3L);
	public static final long STREAK_BONUS = FAIS(3L);
	private static final int STREAK_BONUS_EVERY_DAYS = 7;
	/** Teto de envio para contas com menos de 7 dias. */
	private static final long NEW_ACCOUNT_DAILY_CAP = FAIS(500L);
	public static final Duration NEW_ACCOUNT_WINDOW = com.socialcoisa.rede.coin.domain.RewardEligibility.NEW_ACCOUNT_WINDOW;

	private final CoinLedgerRepository ledger;
	private final CoinRateService rateService;
	private final com.socialcoisa.rede.shared.security.SecretCipher cipher;
	private final ActionThrottle throttle;
	private final TransferDedupe dedupe;
	private final int transfersPerMinute;
	private final int transfersPerHour;
	private final Clock clock;
	private final UserStreakRepository streaks;
	private final TransactionTemplate presenceTransaction;
	private final java.util.concurrent.Executor presenceExecutor;
	private final FeeStore fees;

	public CoinService(CoinLedgerRepository ledger, CoinRateService rateService,
			com.socialcoisa.rede.shared.security.SecretCipher cipher, ActionThrottle throttle,
			TransferDedupe dedupe, Clock clock, UserStreakRepository streaks,
			PlatformTransactionManager transactionManager,
			@org.springframework.beans.factory.annotation.Qualifier("presenceExecutor")
			java.util.concurrent.Executor presenceExecutor,
			FeeStore fees,
			@Value("${rede.coin.transfer-per-minute:10}") int transfersPerMinute,
			@Value("${rede.coin.transfer-per-hour:60}") int transfersPerHour) {
		this.ledger = ledger;
		this.rateService = rateService;
		this.cipher = cipher;
		this.throttle = throttle;
		this.dedupe = dedupe;
		this.clock = clock;
		this.streaks = streaks;
		this.presenceTransaction = new TransactionTemplate(transactionManager);
		this.presenceTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		this.presenceExecutor = presenceExecutor;
		this.fees = fees;
		this.transfersPerMinute = Math.max(1, Math.min(transfersPerMinute, 1_000));
		this.transfersPerHour = Math.max(this.transfersPerMinute, Math.min(transfersPerHour, 10_000));
	}

	public record Wallet(long balance, String chave, long escala, long cotacaoBrlCents, long cotacaoBrlMicros,
			List<CoinEntry> entries, StreakView streak) {
	}

	/** Conta da moeda: cria a conta, executa o airdrop do genesis e marca a presença do dia. */
	@Transactional
	public Wallet wallet(String accountId, String username) {
		CoinAccount account = ensureAccount(accountId);
		ensureGenesis(accountId, username);
		ensureDailyPresence(accountId);
		List<CoinEntry> extrato = ledger.recentEntries(accountId, 50).stream()
			.map(e -> e.withMessage(decifrar(e.message())))
			.toList();
		return new Wallet(ensureAccount(accountId).balance(), username, SCALE,
			rateService.currentBrlCents(), rateService.currentBrlMicros(), extrato, streak(accountId));
	}

	/**
	 * Extrato para AUDITORIA (incidente/painel): lê o que existe e NÃO credita nada.
	 *
	 * O `wallet()` normal garante genesis e presença (efeito colateral de abrir a carteira) — numa
	 * auditoria isso criaria conta e airdrop para quem estava sendo investigado.
	 */
	public Wallet walletSnapshot(String accountId, String username, int limit) {
		var account = ledger.findAccount(accountId);
		long balance = account.map(CoinAccount::balance).orElse(0L);
		List<CoinEntry> entries = account.isEmpty() ? List.of()
			: ledger.recentEntries(accountId, Math.max(1, Math.min(limit, 200))).stream()
				.map(e -> e.withMessage(decifrar(e.message())))
				.toList();
		return new Wallet(balance, username, SCALE, rateService.currentBrlCents(),
			rateService.currentBrlMicros(), entries, null);
	}

	/**
	 * Converte um valor-base (definido na cotação inicial: 100 faíscas = R$ 1,00) para a cotação
	 * vigente, preservando o VALOR em reais.
	 *
	 * <p>NÃO é usada por recompensas passivas nem pela emissão automática (presença, sequência,
	 * respostas, bônus de microprojeto): essas têm valor fixo em faíscas. Jogos diários definem
	 * o prêmio em reais e usam a regra própria em {@code DailyGameRewardsService}, com teto de
	 * R$ 0,50 por faísca. Nunca < 1 milésimo.</p>
	 */
	public long scaledReward(long baseMf) {
		return scaleReward(baseMf, rateService.currentBrlMicros());
	}

	static long scaleReward(long baseMf, long brlMicros) {
		long safe = Math.max(CoinRate.MICROS_PER_CENT / 10, brlMicros);
		long scaled = (baseMf * CoinRate.INITIAL_BRL_MICROS + safe / 2) / safe;
		return Math.max(1L, scaled);
	}

	/** What the person sees about their streak; `lastFrozenDay` is null when no freeze was ever used. */
	public record StreakView(int currentDays, int longestDays, boolean todayDone, int freezesAvailable,
			LocalDate lastFrozenDay) {
	}

	/** Days of presence history read on the lazy first touch of a streak (see V212). */
	private static final int STREAK_BOOTSTRAP_DAYS = 60;

	/**
	 * A meaningful action happened (post, comment, reaction, daily game, message, joining a
	 * community or group): it counts as today's presence. Called by the application services AFTER
	 * the action; once the caller commits, it is handed to the presence executor (see
	 * PresenceExecutorConfig) and runs in its own transaction there, and it never throws. The
	 * presence is a side effect, never a reason for the action to fail (or to wait on the treasury
	 * row the caller's transaction may be holding).
	 */
	public void recordPresence(String userId) {
		if (userId == null || userId.isBlank()) {
			return;
		}
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCommit() {
					submitPresence(userId);
				}
			});
			return;
		}
		recordPresenceNow(userId);
	}

	private void submitPresence(String userId) {
		try {
			presenceExecutor.execute(() -> recordPresenceNow(userId));
		} catch (java.util.concurrent.RejectedExecutionException full) {
			LOG.warn("presence_record_dropped reason=queue_full");
		}
	}

	private void recordPresenceNow(String userId) {
		try {
			// Fast path: already counted today is one primary-key read, no transaction, no ledger.
			var known = streaks.find(userId);
			if (known.isPresent() && known.get().doneOn(UserStreak.today(clock))) {
				return;
			}
			presenceTransaction.executeWithoutResult(status -> ensureDailyPresence(userId));
		} catch (RuntimeException e) {
			LOG.warn("presence_record_failed error={}", e.getClass().getSimpleName());
		}
	}

	/** Current streak as of today (pending freeze or break applied, nothing written). */
	@Transactional(readOnly = true)
	public StreakView streak(String userId) {
		LocalDate today = UserStreak.today(clock);
		UserStreak s = streaks.find(userId).orElseGet(() -> bootstrapStreak(userId, today)).settle(today);
		return new StreakView(s.currentDays(), s.longestDays(), s.doneOn(today), s.freezesAvailable(today),
			s.lastFrozenDay());
	}

	/**
	 * Presença diária: +3 por dia; +3 de bônus a cada 7 dias seguidos de sequência
	 * (dia 7, 14, 21...), contados sobre a sequência guardada: o dia congelado não soma, então
	 * não antecipa nem pula o bônus. Idempotente por conta+dia (fuso de São Paulo). A sequência fica em `user_streaks`
	 * (com o congelamento semanal); os valores são fixos (sem cotação). A presença é uma emissão
	 * separada do RBU: o RBU credita sozinho, a presença só com atividade.
	 */
	private void ensureDailyPresence(String accountId) {
		LocalDate today = UserStreak.today(clock);
		UserStreak before = streaks.find(accountId).orElseGet(() -> bootstrapStreak(accountId, today));
		if (before.doneOn(today)) {
			return;
		}
		UserStreak after = before.touch(today);
		streaks.save(after);
		String ref = "presenca:" + accountId + ":" + today;
		if (ledger.existsByKindAndRefId(CoinEntry.Kind.REWARD, ref)) {
			return;
		}
		Instant now = Instant.now(clock);
		long amount = DAILY_PRESENCE;
		String message = "Presença diária";
		if (after.currentDays() % STREAK_BONUS_EVERY_DAYS == 0) {
			amount += STREAK_BONUS;
			message = "Presença diária (bônus de " + after.currentDays() + " dias seguidos)";
		}
		ensureTreasury();
		grant(TREASURY_ACCOUNT, -amount, CoinEntry.Kind.GENESIS_TREASURY, "presenca-tesouraria:" + ref,
			message, now);
		grant(accountId, amount, CoinEntry.Kind.REWARD, ref, message, now,
			com.socialcoisa.rede.coin.domain.EmissionSource.PRESENCE);
	}

	/** Streak of someone without a `user_streaks` row yet: rebuilt from recent presence rewards. */
	private UserStreak bootstrapStreak(String accountId, LocalDate today) {
		String prefix = "presenca:" + accountId + ":";
		LocalDate oldest = today.minusDays(STREAK_BOOTSTRAP_DAYS);
		List<LocalDate> days = ledger.refIdsOf(accountId, CoinEntry.Kind.REWARD).stream()
			.filter(ref -> ref.startsWith(prefix))
			.map(ref -> LocalDate.parse(ref.substring(prefix.length())))
			.filter(day -> !day.isBefore(oldest) && !day.isAfter(today))
			.toList();
		return UserStreak.fromPresenceDays(accountId, days);
	}

	/**
	 * Garante conta e airdrop de quem nunca abriu a carteira: um pagamento (escrow da mentoria,
	 * por exemplo) não pode falhar só porque a pessoa ainda não passou pela tela da moeda.
	 */
	@Transactional
	public void ensureGenesisFor(String accountId) {
		ensureGenesis(accountId, accountId);
	}

	/** Airdrop idempotente: 100 faíscas da tesouraria, uma vez por conta. Sem exceção por username. */
	private void ensureGenesis(String accountId, String username) {
		if (ledger.existsByKindAndRefId(com.socialcoisa.rede.coin.domain.CoinEntry.Kind.AIRDROP,
				"airdrop:" + accountId)) {
			return;
		}
		ensureTreasury();
		long amount = AIRDROP_PER_USER;
		grant(TREASURY_ACCOUNT, -amount, CoinEntry.Kind.GENESIS_TREASURY, "airdrop-tesouraria:" + accountId,
			"Distribuição inicial", Instant.now(clock));
		grant(accountId, amount, CoinEntry.Kind.AIRDROP, "airdrop:" + accountId, "Distribuição inicial",
			Instant.now(clock), com.socialcoisa.rede.coin.domain.EmissionSource.AIRDROP);
	}

	/** Conta da tesouraria: nasce com o volume fixo do genesis na primeira vez que é tocada. */
	private CoinAccount ensureTreasury() {
		CoinAccount treasury = ledger.findAccount(TREASURY_ACCOUNT)
			.orElseGet(() -> {
				CoinAccount created = ledger.insertAccount(CoinAccount.create(TREASURY_ACCOUNT, 0, Instant.now(clock)));
				grant(TREASURY_ACCOUNT, TREASURY_GENESIS, CoinEntry.Kind.GENESIS_TREASURY, "genesis:tesouraria",
					"Gênese da faísca (supply fixo)", Instant.now(clock));
				return ledger.findAccount(TREASURY_ACCOUNT).orElse(created);
			});
		return treasury;
	}

	private CoinAccount ensureAccount(String accountId) {
		return ledger.findAccount(accountId)
			.orElseGet(() -> ledger.insertAccount(CoinAccount.create(accountId, 0, Instant.now(clock))));
	}

	/**
	 * Lança uma entrada na conta (débito se amount &lt; 0) atualizando o snapshot com hash encadeado.
	 *
	 * <p>Idempotente por (conta, kind:ref) para quem já checou a existência antes (presença, airdrop,
	 * recompensas) — a checagem é só uma otimização, a garantia é a chave única do banco.</p>
	 *
	 * <p>Para quem NÃO tem como checar antes (transferência sem ref pré-existente, reversão), o
	 * duplicado é um {@link CoinLedgerRepository.DuplicateEntry} que sobe: devolver a linha antiga
	 * como se fosse nova deixava o saldo sem o débito correspondente (o bug da reversão dobrada).</p>
	 */
	private CoinEntry grant(String accountId, long amount, CoinEntry.Kind kind, String refId, String message,
			Instant now) {
		return grant(accountId, amount, kind, refId, message, now, null);
	}

	private CoinEntry grant(String accountId, long amount, CoinEntry.Kind kind, String refId, String message,
			Instant now, com.socialcoisa.rede.coin.domain.EmissionSource source) {
		return grant(accountId, amount, kind, refId, message, now, source, null);
	}

	/**
	 * O lançamento com chave de idempotência PRÓPRIA ({@code idempotencyKey}): é o que um retry
	 * do mesmo pedido encontra pelo lado do pagador. Sem ela, a chave é a natural (kind:ref).
	 */
	private CoinEntry grantWithKey(String accountId, long amount, CoinEntry.Kind kind, String refId, String message,
			Instant now, String idempotencyKey) {
		return grant(accountId, amount, kind, refId, message, now, null, idempotencyKey);
	}

	private CoinEntry grant(String accountId, long amount, CoinEntry.Kind kind, String refId, String message,
			Instant now, com.socialcoisa.rede.coin.domain.EmissionSource source, String idempotencyKey) {
		ensureAccount(accountId);
		CoinAccount account = ledger.lockAccount(accountId)
			.orElseThrow(() -> new ApiException(500, "COIN_ACCOUNT_MISSING", "Conta da moeda nao encontrada."));
		if (amount < 0 && account.balance() + amount < 0) {
			throw new ApiException(400, "INSUFFICIENT_SPARKS", "Faíscas insuficientes.");
		}
		CoinEntry last = ledger.lastEntry(accountId).orElse(null);
		String prevHash = last != null ? last.hash() : "0".repeat(64);
		String idem = idempotencyKey != null ? idempotencyKey : kind.name().toLowerCase(Locale.ROOT) + ":" + refId;
		String hash = hashOf(prevHash, accountId, amount, kind, refId, idem);
		CoinEntry entry = CoinEntry.create("cent_" + UUID.randomUUID().toString().replace("-", ""), accountId,
			amount, kind, refId, cifrar(message), idem, prevHash, hash, now).withSource(source);
		CoinEntry saved = ledger.append(entry);
		long nextBalance = account.balance() + amount;
		CoinAccount updated = ledger.updateBalance(accountId, nextBalance, account.version(), account.version() + 1);
		if (updated == null) {
			throw new ApiException(409, "COIN_CONCURRENCY", "Movimentação concorrente; tente de novo.");
		}
		return saved;
	}


	private static final String ENC_PREFIX = "enc:v1:";

	/** A mensagem da transferência é DADO PESSOAL: cifra em repouso (AES-GCM) quando a chave existe. */
	private String cifrar(String message) {
		if (message == null || message.isBlank() || !cipher.isEnabled()) {
			return message;
		}
		return ENC_PREFIX + cipher.encrypt(message);
	}

	private String decifrar(String message) {
		if (message == null || !message.startsWith(ENC_PREFIX)) {
			return message;
		}
		if (!cipher.isEnabled()) {
			return "[mensagem protegida]";
		}
		try {
			return cipher.decrypt(message.substring(ENC_PREFIX.length()));
		} catch (RuntimeException e) {
			return "[mensagem protegida]";
		}
	}

	private String hashOf(String prevHash, String accountId, long amount, CoinEntry.Kind kind, String refId,
			String idem) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			String payload = prevHash + "|" + accountId + "|" + amount + "|" + kind + "|" + refId + "|" + idem;
			return HexFormat.of().formatHex(digest.digest(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
		}
		catch (Exception impossible) {
			throw new IllegalStateException("SHA-256 indisponível");
		}
	}

	/** O que a transferência fez com as faíscas, para a tela mostrar o valor de verdade. */
	public record TransferResult(CoinEntry out, CoinEntry feeEntry, long amountMf, long feeMf, long amountDebitedMf,
			long amountReceivedMf, String reason) {
	}

	/**
	 * Cotação da taxa ANTES de confirmar: mesmo cálculo da transferência (mesma franquia do
	 * mês, já consumida ou não), sem tocar em nada. É o número que a tela mostra no aviso.
	 */
	public TransferQuote quoteTransfer(String fromAccountId, long amountMf, boolean tip) {
		if (amountMf <= 0) {
			throw new ApiException(400, "INVALID_AMOUNT", "O valor precisa ser maior que zero.");
		}
		Instant now = clock.instant();
		FeePolicy policy = fees.currentPolicy(now);
		String period = fees.period(now);
		long used = fees.franchise(fromAccountId, period).usedMf();
		FeePolicy.FeeDecision decision = policy.decide(amountMf, used, tip);
		return new TransferQuote(amountMf, decision.feeMf(), amountMf + decision.feeMf(), amountMf, decision.exempt(),
			decision.exemption().name(), decision.franchiseUsedMf(), policy.revision(),
			Math.max(0, policy.franchiseMf() - used - decision.taxableMf()), policy.feeBps(),
			policy.tipExemptMaxMf());
	}

	/**
	 * @param amountMf            valor que CHEGA ao destinatário
	 * @param feeMf               2% sobre o que o remetente envia além da franquia mensal (0 quando isento)
	 * @param amountDebitedMf     valor + taxa, o que sai da conta de quem envia
	 * @param franchiseUsedMf     parcela desta transferência coberta pela franquia do mês
	 * @param franchiseLeftMf     quanto da franquia mensal sobra depois desta transferência
	 * @param gorjetaMaxMf        acima deste valor o envio não é gorjeta (a tela decide o pedido com ele)
	 */
	public record TransferQuote(long amountMf, long feeMf, long amountDebitedMf, long amountReceivedMf, boolean exempt,
			String reason, long franchiseUsedMf, int policyRevision, long franchiseLeftMf, int feeBps,
			long gorjetaMaxMf) {
	}

	/**
	 * Transferência P2P estilo Pix: por username, instantânea, irreversível.
	 *
	 * <p>A TAXA entra na MESMA transação do valor: quem envia paga valor + taxa (2% sobre o que
	 * passa da franquia mensal; gorjeta até 10 faíscas e o que cabe na franquia são isentos),
	 * quem recebe recebe cheio e a taxa vai para a tesouraria (FEE_IN). A franquia é consumida
	 * com a linha do pagador travada ({@code FeeStore.usedMf}), então dois envios simultâneos da
	 * mesma pessoa não usam o mesmo trecho dela duas vezes. Se qualquer lançamento falhar, a
	 * transação inteira volta — não fica metade do envio nem taxa sem valor.</p>
	 */
	public TransferResult transfer(String fromAccountId, String toUsername, long amount, String message,
			String toUserId, String toUsernameResolved) {
		return transfer(fromAccountId, toUsername, amount, message, toUserId, toUsernameResolved, false, null);
	}

	/** Transferência com a chave de idempotência do pedido: retry com a mesma chave devolve a original. */
	@Transactional
	public TransferResult transfer(String fromAccountId, String toUsername, long amount, String message,
			String toUserId, String toUsernameResolved, boolean tip, String idempotencyKey) {
		if (amount <= 0) {
			throw new ApiException(400, "INVALID_AMOUNT", "O valor precisa ser maior que zero.");
		}
		if (fromAccountId.equals(toUserId)) {
			throw new ApiException(400, "SELF_TRANSFER", "Não dá para transferir para você mesmo.");
		}
		ensureGenesis(fromAccountId, fromAccountId);
		CoinAccount from = ensureAccount(fromAccountId);
		ensureAccount(toUserId);
		Instant now = clock.instant();
		FeePolicy policy = fees.currentPolicy(now);
		String period = fees.period(now);
		// Trava a linha da franquia do mês: envios simultâneos da mesma pessoa enfileiram aqui.
		// Retry do mesmo Pix (mesma chave de idempotência) não recalcula nem consome de novo: a
		// cotação da primeira vez é a que vale e o evento já gravado devolve taxa e ref.
		String requestHash = idempotencyKey == null ? null : "p2p-req:" + idempotencyKey;
		if (requestHash != null) {
			java.util.Optional<CoinEntry> previousOut = ledger.findByIdempotencyKey(fromAccountId, requestHash);
			if (previousOut.isPresent()) {
				CoinEntry out = previousOut.get();
				FeeStore.FeeEventView previous = fees.event(out.refId()).orElse(null);
				long previousFee = previous == null ? 0L : previous.feeMf();
				return new TransferResult(out, null, amount, previousFee, amount + previousFee, amount,
					previous == null ? null : (previous.exempt() ? "ISENTA" : "TAXADA"));
			}
		}
		long used = fees.usedMf(fromAccountId, period, now);
		FeePolicy.FeeDecision decision = policy.decide(amount, used, tip);
		long fee = decision.feeMf();
		long debited = amount + fee;
		// Teto de conta nova: os primeiros 7 dias enviam até 500/dia — a taxa entra no que sai.
		if (isNewAccount(from)) {
			Instant start = LocalDate.now(clock).atStartOfDay().toInstant(ZoneOffset.UTC);
			long sentToday = ledger.transferredOn(fromAccountId, start, start.plus(Duration.ofDays(1)));
			if (sentToday + debited > NEW_ACCOUNT_DAILY_CAP) {
				throw new ApiException(403, "NEW_ACCOUNT_LIMIT",
					"Contas novas enviam até " + (NEW_ACCOUNT_DAILY_CAP / SCALE)
						+ " faíscas por dia nos primeiros 7 dias.");
			}
		}
		if (from.balance() < debited) {
			throw new ApiException(400, "INSUFFICIENT_SPARKS", "Faíscas insuficientes" + (fee > 0
				? " para o valor com a taxa de " + (fee / SCALE) + " faíscas." : "."));
		}
		// O MESMO Pix repetido em segundos (duplo clique/retry) encontra o original já commitado
		// logo no início (pela chave de idempotência). Se ele ainda está EM ANDAMENTO, o claim
		// abaixo recusa com 409 — sem enviar de novo nem cobrar a taxa de novo.
		CoinEntry repetida = dedupe.recent(fromAccountId, toUserId, amount, message);
		if (repetida != null) {
			LOG.info("faisca: transferencia repetida ignorada de {} para {} de {} mf (ref {})",
				fromAccountId, toUserId, amount, repetida.refId());
			FeeStore.FeeEventView previous = fees.event(repetida.refId()).orElse(null);
			long previousFee = previous == null ? 0L : previous.feeMf();
			return new TransferResult(repetida, null, amount, previousFee, amount + previousFee, amount,
				previous == null ? null : (previous.exempt() ? "ISENTA" : "TAXADA"));
		}
		// Teto por conta: 141 POSTs em rajada (incidente 22/10) param aqui, antes do ledger.
		throttle.exigePermitido("transferencia-minuto", fromAccountId, transfersPerMinute, Duration.ofMinutes(1));
		throttle.exigePermitido("transferencia-hora", fromAccountId, transfersPerHour, Duration.ofHours(1));

		// Reserva a chave ANTES do ledger: dois pedidos idênticos simultâneos não passam os dois.
		if (!dedupe.claim(fromAccountId, toUserId, amount, message)) {
			throw new ApiException(409, "TRANSFER_DUPLICATE",
				"Esse mesmo envio está sendo processado agora. Aguarde alguns segundos.");
		}
		boolean claimed = true;
		try {
			String transferRef = "p2p_" + UUID.randomUUID().toString().replace("-", "");
			CoinEntry out = grant(fromAccountId, -amount, CoinEntry.Kind.TRANSFER_OUT, transferRef,
				message == null ? "" : message, now);
			CoinEntry feeEntry = null;
			if (fee > 0) {
				feeEntry = grantWithKey(fromAccountId, -fee, CoinEntry.Kind.FEE_OUT, transferRef,
					"Taxa de transferência", now, requestHash);
				ensureTreasury();
				grant(TREASURY_ACCOUNT, fee, CoinEntry.Kind.FEE_IN, transferRef, "Taxa de transferência", now);
			}
			grant(toUserId, amount, CoinEntry.Kind.TRANSFER_IN, transferRef, message == null ? "" : message, now);
			fees.record(transferRef, fromAccountId, toUserId, amount, decision, period, policy.id(), now);
			// O lembrete roda DEPOIS do commit: a entrada que o retry recebe já existe no ledger.
			rememberAfterCommit(fromAccountId, toUserId, amount, message, out);
			claimed = false;
			// Auditoria do dinheiro: sem a mensagem (dado pessoal), com o suficiente para reconstruir
			// o que aconteceu quando os logs estiverem sendo guardados de verdade.
			LOG.info("faisca: transferencia de {} para {} de {} mf (taxa {} mf, ref {})", fromAccountId, toUserId,
				amount, fee, transferRef);
			return new TransferResult(out, feeEntry, amount, fee, debited, amount, decision.exemption().name());
		}
		finally {
			if (claimed) {
				dedupe.release(fromAccountId, toUserId, amount, message);
			}
		}
	}

	private void rememberAfterCommit(String fromAccountId, String toUserId, long amount, String message,
			CoinEntry out) {
		if (!TransactionSynchronizationManager.isSynchronizationActive()) {
			dedupe.remember(fromAccountId, toUserId, amount, message, out);
			return;
		}
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				dedupe.remember(fromAccountId, toUserId, amount, message, out);
			}
		});
	}

	/**
	 * Escrow (marketplace/serviços): as faíscas SAEM do comprador e ficam RETIDAS na conta de
	 * escrow — não gastas, não sacáveis por ninguém até a decisão (liberação ou reembolso).
	 */
	@Transactional
	public CoinEntry escrowHold(String buyerAccountId, long amount, String purchaseRef, String message) {
		if (amount <= 0) {
			throw new ApiException(400, "INVALID_AMOUNT", "O preço precisa ser positivo.");
		}
		Instant now = clock.instant();
		CoinEntry out = grant(buyerAccountId, -amount, CoinEntry.Kind.ESCROW_OUT, purchaseRef,
			message == null ? "" : message, now);
		grant(ESCROW_ACCOUNT, amount, CoinEntry.Kind.ESCROW_HOLD, purchaseRef, message == null ? "" : message, now);
		return out;
	}

	/**
	 * Liberação do escrow: vendedor recebe preço − 10% de taxa; a taxa volta para a
	 * tesouraria (o supply não muda — as faíscas só mudam de conta).
	 */
	@Transactional
	public void escrowRelease(String sellerAccountId, long amount, String purchaseRef, String message) {
		if (amount <= 0) {
			throw new ApiException(400, "INVALID_AMOUNT", "O preço precisa ser positivo.");
		}
		Instant now = clock.instant();
		long fee = amount * MARKETPLACE_FEE_PERCENT / 100;
		long net = amount - fee;
		if (settledInEscrow(purchaseRef)) {
			return;
		}
		grant(ESCROW_ACCOUNT, -amount, CoinEntry.Kind.ESCROW_RELEASE, purchaseRef, message == null ? "" : message, now);
		grant(sellerAccountId, net, CoinEntry.Kind.ESCROW_IN, purchaseRef, message == null ? "" : message, now);
		if (fee > 0) {
			ensureTreasury();
			grant(TREASURY_ACCOUNT, fee, CoinEntry.Kind.FEE_IN, purchaseRef, "Taxa de marketplace", now);
		}
	}

	/**
	 * O escrow desta compra já foi decidido (liberado ou reembolsado)? A chave (escrow,
	 * ESCROW_RELEASE/ref) é a única do ledger: quem já decidiu não decide de novo. Antes, a
	 * segunda decisão vencia a checagem de saldo e lançava o crédito de novo — o duplicado do
	 * ledger era engolido e o vendedor/comprador recebia duas vezes.
	 */
	private boolean settledInEscrow(String purchaseRef) {
		return ledger.findByAccountIdAndRefIdAndKind(ESCROW_ACCOUNT, purchaseRef, CoinEntry.Kind.ESCROW_RELEASE)
			.isPresent();
	}

	/** Reembolso do escrow: volta INTEGRAL para o comprador. */
	@Transactional
	public void escrowRefund(String buyerAccountId, long amount, String purchaseRef, String message) {
		if (amount <= 0) {
			throw new ApiException(400, "INVALID_AMOUNT", "O preço precisa ser positivo.");
		}
		Instant now = clock.instant();
		// A saida do escrow usa o MESMO ref da liberacao (escrowRelease): a chave de idempotencia
		// (kind:ref, unica por conta) fica igual nos dois caminhos, e o banco recusa o segundo.
		// Com refs diferentes, liberar e reembolsar a mesma compra ao mesmo tempo (o comprador
		// pedindo reembolso enquanto o job libera, ou aceitar e recusar em duas abas) pagava o
		// vendedor E devolvia ao comprador, tirando do escrow o dinheiro de outras compras.
		if (settledInEscrow(purchaseRef)) {
			return;
		}
		grant(ESCROW_ACCOUNT, -amount, CoinEntry.Kind.ESCROW_RELEASE, purchaseRef,
			message == null ? "" : message, now);
		grant(buyerAccountId, amount, CoinEntry.Kind.REFUND_IN, purchaseRef + ":refund",
			message == null ? "" : message, now);
	}

	/**
	 * Compra na LOJA da plataforma (plano C3): o valor sai do comprador e VOLTA para a
	 * tesouraria — o supply não muda, a faísca só circula de volta. Idempotente por ref
	 * (a mesma compra nunca duplica; quem já tem o item não paga duas vezes).
	 */
	@Transactional
	public void purchase(String accountId, long amount, String ref, String message) {
		if (amount <= 0) {
			throw new ApiException(400, "INVALID_AMOUNT", "O preço precisa ser positivo.");
		}
		if (ledger.existsByKindAndRefId(CoinEntry.Kind.PURCHASE, ref)) {
			return;
		}
		ensureTreasury();
		Instant now = Instant.now(clock);
		grant(accountId, -amount, CoinEntry.Kind.PURCHASE, ref, message, now);
		grant(TREASURY_ACCOUNT, amount, CoinEntry.Kind.GENESIS_TREASURY, "loja-tesouraria:" + ref, message, now);
	}

	/**
	 * A conta que compra uma {@code ref} e a que recebe (tesouraria) são a primeira coisa que o
	 * lançamento trava: checar o saldo por fora e debitar depois era corrida — dois clientes do
	 * mesmo dono pediam dois gastos, os dois passavam na conferência e o segundo morria em
	 * `INSUFFICIENT_SPARKS` no meio da transação. Aqui a conferência e o débito acontecem com as
	 * contas travadas, e a conferência é sobre o valor pedido — não só o piso: um pedido de 100 com
	 * saldo 50 é recusado aqui, não no débito depois do lock. Sem `@Transactional` aqui: o lock vivo
	 * até o commit do chamador (o gasto) é o desejado.
	 */
	public void requireBalanceToPurchase(String accountId, long amount) {
		ensureTreasury();
		CoinAccount account = ledger.lockAccount(accountId)
			// Saldo zero é saldo: a conta só nasce no débito, e conta sem linha não tem faísca.
			.orElseGet(() -> CoinAccount.create(accountId, 0, Instant.now(clock)));
		if (amount <= 0) {
			throw new ApiException(400, "INVALID_AMOUNT", "O preço precisa ser positivo.");
		}
		// A falta de faísca sai como 400 `INSUFFICIENT_SPARKS`, o código que a plataforma já usa em
		// toda compra; o 402 não serve porque este app o reserva para pagamento exigido (#1413).
		if (account.balance() < amount) {
			throw new ApiException(400, "INSUFFICIENT_SPARKS", "Faíscas insuficientes.");
		}
	}

	/** Recompensas do mês por prefixo (teto mensal do earned, ex.: microprojetos 3/mês). */
	public long rewardCountByPrefix(String prefix) {
		return ledger.countRewardsByRefPrefix(prefix);
	}

	/**
	 * Prêmio concedido por papel com permissão (plano C2: prêmios de evento/comunidade —
	 * auditado: cada grant vira lançamento do ledger com o motivo). Sai da tesouraria;
	 * supply fixo preservado.
	 */
	@Transactional
	public void grantPrize(String accountId, long amount, String ref, String message) {
		if (amount <= 0) {
			throw new ApiException(400, "INVALID_AMOUNT", "O valor precisa ser positivo.");
		}
		if (ledger.existsByKindAndRefId(CoinEntry.Kind.REWARD, ref)) {
			return;
		}
		ensureTreasury();
		Instant now = Instant.now(clock);
		grant(TREASURY_ACCOUNT, -amount, CoinEntry.Kind.GENESIS_TREASURY, "premio-tesouraria:" + ref, message, now);
		grant(accountId, amount, CoinEntry.Kind.REWARD, ref, message, now);
	}

	/**
	 * Reserva de emissão: o valor sai do cofre para a conta de reserva do RBU. Idempotente por
	 * {@code ref} (uma reserva nunca é lançada duas vezes para o mesmo dia).
	 */
	@Transactional
	public void reserve(String reserveAccount, long amount, String ref, String message) {
		if (amount <= 0) {
			return;
		}
		if (ledger.existsByKindAndRefId(CoinEntry.Kind.RESERVE_IN, ref)) {
			return;
		}
		ensureTreasury();
		Instant now = Instant.now(clock);
		grant(TREASURY_ACCOUNT, -amount, CoinEntry.Kind.GENESIS_TREASURY, "reserva-tesouraria:" + ref,
			"Reserva de emissão", now);
		grant(reserveAccount, amount, CoinEntry.Kind.RESERVE_IN, ref, message, now);
	}

	/** Devolve à tesouraria o que foi reservado e não virou crédito. Idempotente por {@code ref}. */
	@Transactional
	public void release(String reserveAccount, long amount, String ref) {
		if (amount <= 0) {
			return;
		}
		if (ledger.existsByKindAndRefId(CoinEntry.Kind.RESERVE_OUT, ref)) {
			return;
		}
		Instant now = Instant.now(clock);
		grant(reserveAccount, -amount, CoinEntry.Kind.RESERVE_OUT, ref, "Liberação de reserva", now);
		grant(TREASURY_ACCOUNT, amount, CoinEntry.Kind.GENESIS_TREASURY, "liberacao-tesouraria:" + ref,
			"Liberação de reserva", now);
	}

	/**
	 * Emissão RESERVADA: o crédito sai da reserva (não do cofre) e o dispara numa transação só
	 * com o {@code bookkeeping} do chamador (o recibo do RBU, por exemplo). Ou o dinheiro chegou e
	 * o recibo existe, ou nada aconteceu.
	 *
	 * <p>Recompensa já lançada com o mesmo {@code ref} (execução anterior incompleta): o
	 * bookkeeping roda de novo, o crédito NÃO se repete — a chave única do ledger é a garantia.</p>
	 */
	@Transactional
	public void rewardFromReserve(String reserveAccount, String accountId, long amount, String ref, String message,
			com.socialcoisa.rede.coin.domain.EmissionSource source, Runnable bookkeeping) {
		if (amount <= 0) {
			throw new ApiException(400, "INVALID_AMOUNT", "O valor precisa ser positivo.");
		}
		if (!ledger.existsByKindAndRefId(CoinEntry.Kind.REWARD, ref)) {
			Instant now = Instant.now(clock);
			grant(reserveAccount, -amount, CoinEntry.Kind.RESERVE_OUT, ref, "Emissão distribuída", now);
			grant(accountId, amount, CoinEntry.Kind.REWARD, ref, message, now, source);
		}
		bookkeeping.run();
	}

	/**
	 * O crédito de uma operação numa transação só, aberta pelo chamador (o RPA: reserva → conta
	 * do autor). Dois lançamentos na reserva não podem aparecer sem o crédito.
	 */
	@Transactional
	public void grantFromReserve(String reserveAccount, String accountId, long amount, String ref, String message,
			com.socialcoisa.rede.coin.domain.EmissionSource source) {
		Instant now = Instant.now(clock);
		grant(reserveAccount, -amount, CoinEntry.Kind.RESERVE_OUT, ref, "Emissão distribuída", now);
		grant(accountId, amount, CoinEntry.Kind.REWARD, ref, message, now, source);
	}

	/** Quanto já entrou na reserva de emissão desde {@code from}. */
	@Transactional(readOnly = true)
	public long reservedSince(Instant from) {
		return ledger.sumAmountByKindBetween(CoinEntry.Kind.RESERVE_IN, from, Instant.now(clock));
	}

	/** A conta já ganhou essa recompensa? (idempotência legível para os hooks do earned) */
	public boolean hasReward(String ref) {
		return ledger.existsByKindAndRefId(CoinEntry.Kind.REWARD, ref);
	}

	/**
	 * Recompensa de earned (plano C2): sai da tesouraria, entra na conta — supply fixo
	 * preservado. Idempotente por ref (a mesma recompensa nunca duplica).
	 */
	@Transactional
	public void reward(String accountId, long amount, String ref, String message) {
		reward(accountId, amount, ref, message, com.socialcoisa.rede.coin.domain.EmissionSource.ofRewardRef(ref));
	}

	/**
	 * Igual ao {@link #reward(String, long, String, String)}, declarando a ORIGEM da emissão
	 * (RBU, RPA...). A origem vai no ledger junto com o crédito: o histórico antigo não muda.
	 */
	@Transactional
	public void reward(String accountId, long amount, String ref, String message,
			com.socialcoisa.rede.coin.domain.EmissionSource source) {
		if (amount <= 0) {
			throw new ApiException(400, "INVALID_AMOUNT", "O valor precisa ser positivo.");
		}
		if (ledger.existsByKindAndRefId(CoinEntry.Kind.REWARD, ref)) {
			return;
		}
		ensureTreasury();
		Instant now = Instant.now(clock);
		grant(TREASURY_ACCOUNT, -amount, CoinEntry.Kind.GENESIS_TREASURY, "reward-tesouraria:" + ref, message, now);
		grant(accountId, amount, CoinEntry.Kind.REWARD, ref, message, now, source);
	}

	/**
	 * Devolve faíscas da conta ao cofre (perda em brincadeira): débito na conta + crédito espelho
	 * no cofre, na mesma transação. Nunca deixa o saldo negativo — se a pessoa tem menos que o
	 * pedido, sai o que existe. Quem chama garante a idempotência pela referência.
	 */
	@Transactional
	public long loseToTreasury(String accountId, long amount, String ref, String message) {
		if (amount <= 0) {
			return 0L;
		}
		ensureAccount(accountId);
		ensureTreasury();
		CoinAccount locked = ledger.lockAccount(accountId)
			.orElseThrow(() -> new ApiException(500, "COIN_ACCOUNT_MISSING", "Conta da moeda nao encontrada."));
		long actual = Math.min(locked.balance(), amount);
		if (actual <= 0) {
			return 0L;
		}
		Instant now = Instant.now(clock);
		grant(accountId, -actual, CoinEntry.Kind.GAME_LOSS, ref, message, now);
		grant(TREASURY_ACCOUNT, actual, CoinEntry.Kind.GENESIS_TREASURY, "perda-jogo-tesouraria:" + ref, message, now);
		return actual;
	}

	/** Valor já devolvido ao cofre por uma perda (para retry idempotente da mesma rodada). */
	public long lossOf(String accountId, String ref) {
		return ledger.findByAccountIdAndRefIdAndKind(accountId, ref, CoinEntry.Kind.GAME_LOSS)
			.map(entry -> Math.max(0L, -entry.amount()))
			.orElse(0L);
	}

	/**
	 * REVERSÃO de transferência (contestation de golpe, decisão da moderação): espelho no
	 * ledger — o receptor devolve e o remetente recebe de volta. Append-only: nada de
	 * UPDATE/DELETE; os lançamentos espelho contam com o motivo.
	 */
	@Transactional
	public void reverseTransfer(String receiverId, String senderId, long amount, String originalRef, String reason) {
		if (amount <= 0) {
			throw new ApiException(400, "INVALID_AMOUNT", "O valor da reversão precisa ser positivo.");
		}
		Instant now = Instant.now(clock);
		String key = CoinEntry.Kind.REVERSAL_IN.name().toLowerCase(Locale.ROOT) + ":" + originalRef;
		boolean alreadyReversed = ledger.findByAccountIdAndRefIdAndKind(senderId, originalRef, CoinEntry.Kind.REVERSAL_IN)
			.filter(e -> e.idempotencyKey().equals(key))
			.isPresent();
		if (alreadyReversed) {
			return;
		}
		// A taxa paga pelo remetente (quando houve) volta junto: o cofre devolve ao remetente.
		// Lido do registro da taxa pela ref da transferência original — retrocompatível com as
		// transferências anteriores à taxa (não existe registro, nada a devolver).
		long fee = fees.event(originalRef).map(FeeStore.FeeEventView::feeMf).orElse(0L);
		// Ordem receptor → remetente: o REVERSAL_IN do remetente é o marcador de "já revertida".
		// Receptor sem saldo para o estorno é recusado ANTES de lançar: a reversão fica pendente
		// para o suporte e o ledger não fica com metade do espelho.
		CoinAccount receiver = ensureAccount(receiverId);
		if (receiver.balance() < amount) {
			throw new ApiException(409, "REVERSAL_NOT_POSSIBLE",
				"Quem recebeu não tem mais saldo para devolver esta transferência; a reversão fica com o suporte.");
		}
		grant(receiverId, -amount, CoinEntry.Kind.REVERSAL_OUT, originalRef, reason, now);
		grant(senderId, amount, CoinEntry.Kind.REVERSAL_IN, originalRef, reason, now);
		if (fee > 0) {
			ensureTreasury();
			// Ref própria para a devolução da taxa: o marcador de "já revertida" é o
			// REVERSAL_IN do VALOR na conta do remetente, e não pode dividir a chave com ela.
			String feeRef = originalRef + ":taxa";
			grant(TREASURY_ACCOUNT, -fee, CoinEntry.Kind.REVERSAL_OUT, feeRef, "Devolução da taxa", now);
			grant(senderId, fee, CoinEntry.Kind.REVERSAL_IN, feeRef, "Devolução da taxa de transferência", now);
		}
	}

	/** Garante que o cofre do gênese existe antes de uma cotação/compra (idempotente). */
	@Transactional
	public void ensureTreasuryReady() {
		ensureTreasury();
	}

	/**
	 * Venda de faíscas do cofre para uma pessoa (compra com Pix confirmada): o cofre perde e a
	 * pessoa recebe, sem emitir faísca nova. Idempotente pelo ref (a mesma compra nunca credita
	 * duas vezes). Não existe operação inversa de compra pela plataforma: gasto interno devolve
	 * faíscas ao cofre via {@link #purchase}, mas não devolve dinheiro.
	 */
	@Transactional
	public void sellSparks(String accountId, long amount, String ref, String message) {
		if (amount <= 0) {
			throw new ApiException(400, "INVALID_AMOUNT", "O valor precisa ser positivo.");
		}
		if (ledger.existsByKindAndRefId(CoinEntry.Kind.SPARK_PURCHASE, ref)) {
			return;
		}
		ensureTreasury();
		CoinAccount treasury = ledger.lockAccount(TREASURY_ACCOUNT)
			.orElseThrow(() -> new ApiException(500, "COIN_TREASURY_MISSING", "Cofre da moeda não encontrado."));
		if (treasury.balance() < amount) {
			throw new ApiException(409, "COIN_TREASURY_INSUFFICIENT",
				"O cofre não tem faíscas suficientes para esta compra agora.");
		}
		Instant now = Instant.now(clock);
		grant(TREASURY_ACCOUNT, -amount, CoinEntry.Kind.GENESIS_TREASURY, "compra-faisca-tesouraria:" + ref,
			"Venda de faíscas", now);
		grant(accountId, amount, CoinEntry.Kind.SPARK_PURCHASE, ref, message, now,
			com.socialcoisa.rede.coin.domain.EmissionSource.PURCHASE);
	}

	/** Visão de supply: total fixo do gênese, o que ficou no cofre e o que circula. */
	public record SupplyView(long total, long cofre, long circulacao, long somaSaldos, boolean coerente) {
	}

	/**
	 * A soma de todos os saldos TEM que ser igual ao total do gênese: nada cria faíscas, tudo gira
	 * do valor que já existe. Divergência é bug ou fraude — o painel mostra e a investigação vem.
	 */
	@Transactional(readOnly = true)
	public SupplyView supply() {
		long total = TREASURY_GENESIS;
		var tesouraria = ledger.findAccount(TREASURY_ACCOUNT);
		long cofre = tesouraria.map(CoinAccount::balance).orElse(0L);
		long soma = ledger.totalBalance();
		// Pré-gênese (nenhuma carteira acessada ainda) não é divergência: só é alarme quando a
		// tesouraria existe e a soma dos saldos não fecha com o total.
		boolean coerente = tesouraria.isPresent() ? soma == total : soma == 0;
		return new SupplyView(total, cofre, total - cofre, soma, coerente);
	}

	/**
	 * Reconciliação (plano C4): o LEDGER é a verdade — reconstrói o saldo de cada conta
	 * somando os lançamentos e compara com o snapshot. Divergência LOGA ALERTA (nada de
	 * auto-correção silenciosa: a investigação vem primeiro). Roda de madrugada.
	 */
	@Scheduled(cron = "0 17 4 * * *", scheduler = "agendadorManutencao")
	@Transactional(readOnly = true)
	public void reconcile() {
		// Um SUM agrupado reconstrói o ledger INTEIRO em uma consulta; o laço antigo dava uma
		// ida ao banco por carteira (findAll + um SUM por conta) numa tabela append-only.
		var rebuiltByAccount = ledger.balancesFromLedger();
		for (CoinAccount account : ledger.allAccounts()) {
			long rebuilt = rebuiltByAccount.getOrDefault(account.accountId(), 0L);
			if (rebuilt != account.balance()) {
				LOG.error("coin_reconciliation_divergence accountId={} snapshot={} ledger={}", account.accountId(),
					account.balance(), rebuilt);
			}
		}
	}

	private boolean isNewAccount(CoinAccount account) {
		return Duration.between(account.createdAt(), clock.instant()).compareTo(NEW_ACCOUNT_WINDOW) < 0;
	}

	/** A mensagem de um lançamento como o dono a vê: decifrada (dado pessoal em repouso). */
	public String messageOf(CoinEntry entry) {
		return decifrar(entry.message());
	}

	@Transactional(readOnly = true)
	public long balance(String accountId) {
		return ensureAccount(accountId).balance();
	}

	@Transactional(readOnly = true)
	public List<CoinEntry> entries(String accountId, int limit) {
		return ledger.recentEntries(accountId, limit);
	}

	@Transactional(readOnly = true)
	public CoinEntryPage extract(String accountId, int page, int size, Instant from, Instant to) {
		var result = ledger.entryPage(accountId, page, size, from, to);
		return new CoinEntryPage(result.entries().stream()
				.map(e -> e.withMessage(decifrar(e.message()))).toList(), result.hasNext());
	}
}

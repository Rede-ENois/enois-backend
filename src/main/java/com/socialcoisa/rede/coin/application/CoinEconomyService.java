package com.socialcoisa.rede.coin.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.coin.application.port.out.CoinEconomyStateRepository;
import com.socialcoisa.rede.coin.application.port.out.CoinLedgerRepository;
import com.socialcoisa.rede.coin.domain.CoinEconomyState;
import com.socialcoisa.rede.coin.domain.CoinEntry;

/**
 * Reavalia a cotação de REFERÊNCIA da faísca a partir do uso real.
 *
 * <p>Fontes (janela configurável, padrão 30 dias): escrow de marketplace/serviços
 * ({@code ESCROW_HOLD}), transferências P2P ({@code TRANSFER_IN}) e emissão automática
 * ({@code REWARD}). A fórmula vive no {@link CoinEconomyCalculator}; aqui só se buscam as
 * métricas no ledger, se evolui o piso (com reforço temporário ao encostar em R$ 1,00) e se
 * publica o resultado no histórico da cotação.</p>
 *
 * <p>Salvaguardas: passo máximo por execução (assimétrico: +8%/−5% por padrão a cada 6 h), piso
 * evolutivo (5% do pico histórico, nunca abaixo de R$ 0,01), piso reforçado de R$ 0,10 por 30
 * dias quando a cotação atinge R$ 1,00, teto de R$ 1,00 e peso menor para P2P. Se não houver
 * circulação, nada muda. Uma vez por mês a rodada COMPLETA recalcula o preço do zero (âncora ×
 * índice, sem partir do último valor e sem o limite de passo), respeitando o piso vigente. A
 * emissão automática (presença, sequência, jogos, respostas) NÃO usa a cotação: tem valor fixo
 * em faíscas.</p>
 */
@Service
public class CoinEconomyService {

	private static final Logger LOG = LoggerFactory.getLogger(CoinEconomyService.class);

	/**
	 * @param elapsedFraction quanto do período já passou desde a última publicação (1.0 = período
	 * completo); é só informativo — o passo é sempre o do período inteiro
	 * @param due o período já fechou, então a próxima avaliação pode publicar agora; fica falso
	 * assim que uma publicação acontece, até o período seguinte fechar
	 * @param nextEvaluationAt quando a próxima publicação pode acontecer
	 * @param floor piso normal/efetivo, pico histórico e reforço temporário
	 */
	public record Summary(int windowDays, CoinEconomyCalculator.Metrics metrics,
			CoinEconomyCalculator.Result result, long previousMicros, long currentMicros, boolean published,
			double elapsedFraction, boolean due, Instant nextEvaluationAt, FloorView floor) {
	}

	/** Leitura do piso para o painel: normal (evolutivo), efetivo agora, pico e reforço. */
	public record FloorView(long normalMicros, long effectiveMicros, long peakMicros, boolean boosted,
			Instant boostedUntil) {
	}

	private final CoinLedgerRepository ledger;
	private final CoinRateService rates;
	private final CoinService coins;
	private final CoinEconomyStateRepository economyStates;
	private final Clock clock;
	private final boolean enabled;
	private final CoinEconomyCalculator.Params params;
	/** Período de referência de uma reavaliação suave (o cron é de 6h em 6h). */
	private final Duration period;
	/** Âncora do cálculo completo mensal: o preço de referência multiplicado pelo índice. */
	private final long anchorMicros;

	public CoinEconomyService(CoinLedgerRepository ledger, CoinRateService rates, CoinService coins,
			CoinEconomyStateRepository economyStates, Clock clock,
			@Value("${rede.coin.economy.enabled:true}") boolean enabled,
			@Value("${rede.coin.economy.period-hours:6}") int periodHours,
			@Value("${rede.coin.economy.anchor-micros:10000}") long anchorMicros,
			@Value("${rede.coin.economy.window-days:30}") int windowDays,
			@Value("${rede.coin.economy.target-turnover:0.05}") double targetTurnover,
			@Value("${rede.coin.economy.p2p-weight:0.5}") double p2pWeight,
			@Value("${rede.coin.economy.max-usage-ratio:1.0}") double maxUsageRatio,
			@Value("${rede.coin.economy.scarcity-weight:0.5}") double scarcityWeight,
			@Value("${rede.coin.economy.sensitivity:0.5}") double sensitivity,
			@Value("${rede.coin.economy.max-up-step:0.08}") double maxUpStep,
			@Value("${rede.coin.economy.max-down-step:0.05}") double maxDownStep,
			@Value("${rede.coin.economy.min-micros:10000}") long minMicros,
			@Value("${rede.coin.economy.max-micros:1000000}") long maxMicros,
			@Value("${rede.coin.economy.floor-fraction:0.05}") double floorFraction,
			@Value("${rede.coin.economy.boost-trigger-micros:1000000}") long boostTriggerMicros,
			@Value("${rede.coin.economy.boost-floor-micros:100000}") long boostFloorMicros,
			@Value("${rede.coin.economy.boost-days:30}") int boostDays) {
		this.ledger = ledger;
		this.rates = rates;
		this.coins = coins;
		this.economyStates = economyStates;
		this.clock = clock;
		this.enabled = enabled;
		this.period = Duration.ofHours(Math.max(1, periodHours));
		this.anchorMicros = Math.max(1, anchorMicros);
		this.params = new CoinEconomyCalculator.Params(windowDays, targetTurnover, p2pWeight, maxUsageRatio,
			scarcityWeight, sensitivity, maxUpStep, maxDownStep, minMicros, maxMicros, floorFraction,
			boostTriggerMicros, boostFloorMicros, boostDays);
	}

	/** Execução periódica (a cada 6 horas por padrão): publica a nova cotação quando mudou. */
	@Scheduled(cron = "${rede.coin.economy.cron:0 10 */6 * * *}",
		zone = "${rede.coin.economy.zone:America/Sao_Paulo}",
			scheduler = "agendadorManutencao")
	public void scheduledRecalculate() {
		if (!enabled) {
			return;
		}
		try {
			Summary summary = recalculate();
			if (summary.published()) {
				LOG.info("coin_economy quote_micros={} previous={} usage={} issuance={} circulation={} floor={} boosted={}",
					summary.result().suggestedMicros(), summary.previousMicros(),
					summary.metrics().escrowUsage() + summary.metrics().p2pUsage(),
					summary.metrics().issuance(), summary.metrics().circulation(),
					summary.floor().effectiveMicros(), summary.floor().boosted());
			}
		}
		catch (RuntimeException failure) {
			LOG.warn("coin_economy_failed error={}", failure.getMessage());
		}
	}

	/**
	 * A rodada mensal COMPLETA (1º de cada mês, no fuso configurado): recalcula o preço DO ZERO —
	 * âncora × índice da janela de 30 dias — sem partir do último valor publicado e sem o limite
	 * de passo. É a validação de referência da cotação: o controle de passo curto pode se
	 * acumular fora do rumo, e a rodada mensal corrige o preço inteiro de uma vez (piso/teto
	 * continuam valendo). Publica mesmo que o período suave não tenha fechado — a trava do
	 * período é do controle suave, não da validação mensal.
	 */
	@Scheduled(cron = "${rede.coin.economy.monthly-cron:0 40 3 1 * *}",
		zone = "${rede.coin.economy.zone:America/Sao_Paulo}",
			scheduler = "agendadorManutencao")
	public void scheduledMonthlyRecalculate() {
		if (!enabled) {
			return;
		}
		try {
			Summary summary = monthlyRecalculate();
			if (summary.published()) {
				LOG.info("coin_economy_monthly quote_micros={} previous={} index={} floor={}",
					summary.result().suggestedMicros(), summary.previousMicros(),
					summary.result().index(), summary.floor().effectiveMicros());
			}
		}
		catch (RuntimeException failure) {
			LOG.warn("coin_economy_monthly_failed error={}", failure.getMessage());
		}
	}

	/** A mesma conta da rodada mensal, chamada na mão (testes e administração). */
	public synchronized Summary monthlyRecalculate() {
		var latest = rates.latest();
		long current = latest.brlMicros();
		Instant now = clock.instant();
		CoinEconomyCalculator.Metrics metrics = metrics();
		CoinEconomyCalculator.FloorState floor = floorState(current, now);
		long effectiveFloor = CoinEconomyCalculator.effectiveFloor(floor, now, params);
		CoinEconomyCalculator.Result result = CoinEconomyCalculator.absoluteEvaluate(anchorMicros, metrics,
			params, effectiveFloor);
		CoinEconomyCalculator.FloorUpdate update = CoinEconomyCalculator.updateFloor(floor,
			result.suggestedMicros(), now, params);
		result = withSuggested(result, update.effectiveFloorMicros());
		boolean published = false;
		if (enabled && result.suggestedMicros() != current) {
			rates.publish(result.suggestedMicros(), monthlyNote(metrics, result));
			published = true;
		}
		if (enabled && (published || !update.state().equals(floor))) {
			persistFloor(update, now);
		}
		return new Summary(params.windowDays(), metrics, result, current,
			published ? result.suggestedMicros() : current, published,
			elapsedFraction(latest.effectiveAt(), now), isOpen(nextEvaluationAt(latest.effectiveAt(), now), now),
			nextEvaluationAt(latest.effectiveAt(), now), floorView(update));
	}

	private String monthlyNote(CoinEconomyCalculator.Metrics metrics,
			CoinEconomyCalculator.Result result) {
		return "Cotação completa do mês (referência, calculada do zero): giro "
			+ faiscas(metrics.escrowUsage() + metrics.p2pUsage())
			+ ", retorno ao cofre " + faiscas(metrics.treasuryInflow()) + ", emissão "
			+ faiscas(metrics.issuance()) + ", cofre " + faiscas(metrics.treasuryBalance())
			+ ", índice " + String.format(java.util.Locale.ROOT, "%.2f", result.index());
	}

	/**
	 * Publica a cotação do período, se o período já fechou. A cadência é a mesma para o cron e
	 * para o botão: **no máximo uma publicação por período** (6h por padrão). Clicar várias vezes
	 * no botão não move a cotação — só devolve o cálculo do momento e quando é a próxima avaliação.
	 *
	 * <p>Não é `@Transactional` de propósito: a transação da publicação tem que commitar ANTES de
	 * liberar a trava, senão quem entrasse logo depois ainda leria a cotação anterior (READ
	 * COMMITTED não vê o commit alheio) e publicaria de novo. Quem publica é
	 * {@link CoinRateService#publish}, com transação própria.</p>
	 */
	public synchronized Summary recalculate() {
		var latest = rates.latest();
		long previous = latest.brlMicros();
		Instant lastAt = latest.effectiveAt();
		Instant now = clock.instant();
		Instant next = nextEvaluationAt(lastAt, now);
		CoinEconomyCalculator.Metrics metrics = metrics();
		CoinEconomyCalculator.FloorState floor = floorState(previous, now);
		long effectiveFloor = CoinEconomyCalculator.effectiveFloor(floor, now, params);
		CoinEconomyCalculator.Result result = CoinEconomyCalculator.evaluate(previous, metrics, params,
			effectiveFloor);
		CoinEconomyCalculator.FloorUpdate update = CoinEconomyCalculator.updateFloor(floor,
			result.suggestedMicros(), now, params);
		result = withSuggested(result, update.effectiveFloorMicros());
		double elapsed = elapsedFraction(lastAt, now);
		boolean due = isOpen(next, now);
		boolean published = false;
		if (due && enabled) {
			boolean stateChanged = !update.state().equals(floor);
			if (result.suggestedMicros() != previous) {
				rates.publish(result.suggestedMicros(), note(metrics, result, update));
				published = true;
				next = now.plus(period);
			}
			if (stateChanged || published) {
				persistFloor(update, now);
			}
		}
		return new Summary(params.windowDays(), metrics, result, previous,
			published ? result.suggestedMicros() : previous, published, elapsed, isOpen(next, now), next,
			floorView(update));
	}

	/**
	 * O saldo do cofre AGORA (o lastro que o RBU dinâmico consulta). Sem `snapshot()`: a conta
	 * do RBU não precisa do giro da janela, e um SELECT no cofre é barato; já o snapshot mexe em
	 * várias leituras e publica efeito colateral de cotação.
	 */
	public long treasuryBalanceMf() {
		return coins.supply().cofre();
	}

	/**
	 * Leitura para o painel: as mesmas métricas, sem publicar nada. A sugestão é o passo que a
	 * próxima publicação vai aplicar (o cálculo é o mesmo do cron, com o movimento da janela).
	 */
	@Transactional
	public Summary snapshot() {
		var latest = rates.latest();
		long previous = latest.brlMicros();
		Instant now = clock.instant();
		Instant lastAt = latest.effectiveAt();
		double elapsed = elapsedFraction(lastAt, now);
		CoinEconomyCalculator.Metrics metrics = metrics();
		CoinEconomyCalculator.FloorState floor = floorState(previous, now);
		long effectiveFloor = CoinEconomyCalculator.effectiveFloor(floor, now, params);
		CoinEconomyCalculator.Result result = CoinEconomyCalculator.evaluate(previous, metrics, params,
			effectiveFloor);
		CoinEconomyCalculator.FloorUpdate update = CoinEconomyCalculator.updateFloor(floor,
			result.suggestedMicros(), now, params);
		result = withSuggested(result, update.effectiveFloorMicros());
		Instant next = nextEvaluationAt(lastAt, now);
		return new Summary(params.windowDays(), metrics, result, previous, previous, false, elapsed,
			isOpen(next, now), next, floorView(update));
	}

	private CoinEconomyCalculator.FloorState floorState(long currentMicros, Instant now) {
		return economyStates.find()
			.map(state -> new CoinEconomyCalculator.FloorState(state.floorMicros(), state.peakMicros(),
				state.boostUntil()))
			.orElseGet(() -> new CoinEconomyCalculator.FloorState(params.minMicros(),
				Math.max(params.minMicros(), currentMicros), null));
	}

	private void persistFloor(CoinEconomyCalculator.FloorUpdate update, Instant now) {
		CoinEconomyCalculator.FloorState state = update.state();
		economyStates.save(new CoinEconomyState(state.floorMicros(), state.peakMicros(),
			state.boostUntil(), now));
	}

	private static FloorView floorView(CoinEconomyCalculator.FloorUpdate update) {
		CoinEconomyCalculator.FloorState state = update.state();
		return new FloorView(state.floorMicros(), update.effectiveFloorMicros(), state.peakMicros(),
			update.boostActive(), state.boostUntil());
	}

	private CoinEconomyCalculator.Result withSuggested(CoinEconomyCalculator.Result result,
			long effectiveFloor) {
		long clamped = Math.max(Math.max(params.minMicros(), effectiveFloor),
			Math.min(result.suggestedMicros(), params.maxMicros()));
		return new CoinEconomyCalculator.Result(result.usage(), result.effectiveUsage(), result.scarcity(),
			result.index(), clamped);
	}

	/** O período já fechou: uma avaliação neste instante pode publicar. */
	private static boolean isOpen(Instant nextEvaluationAt, Instant now) {
		return !now.isBefore(nextEvaluationAt);
	}

	/** Quando o período fecha: `lastAt + período`; sem publicação anterior, agora. */
	private Instant nextEvaluationAt(Instant lastPublishedAt, Instant now) {
		return lastPublishedAt == null ? now : lastPublishedAt.plus(period);
	}

	/** Fração do período já decorrida desde a última publicação, limitada a [0, 1]. */
	double elapsedFraction(Instant lastPublishedAt, Instant now) {
		if (lastPublishedAt == null) {
			return 1.0;
		}
		long seconds = Duration.between(lastPublishedAt, now).getSeconds();
		if (seconds <= 0) {
			return 0.0;
		}
		return Math.min(1.0, seconds / (double) period.toSeconds());
	}

	private CoinEconomyCalculator.Metrics metrics() {
		Instant to = clock.instant();
		Instant from = to.minus(Duration.ofDays(params.windowDays()));
		long escrow = ledger.sumAmountByKindBetween(CoinEntry.Kind.ESCROW_HOLD, from, to);
		// P2P medido pelo DÉBITO do remetente (valor bruto): a paridade TRANSFER_OUT/TRANSFER_IN é
		// só a dos lançamentos antigos. A taxa P2P sai da mesma conta (estorna uma parte do IN na
		// mesma transação), então somar o IN por conta de "giro" punha a taxa em uso E em retorno.
		long p2p = Math.max(0, -ledger.sumAmountByKindBetween(CoinEntry.Kind.TRANSFER_OUT, from, to));
		// Emissão = todo crédito REWARD; o débito espelho da tesouraria (GENESIS_TREASURY não é
		// incluído), RBU/RPA/passivos entram todos aqui.
		long issuance = ledger.sumAmountByKindBetween(CoinEntry.Kind.REWARD, from, to);
		// Retorno ao cofre: compras da loja (PURCHASE sai do comprador e volta para a tesouraria) e
		// TAXAS na conta do cofre (FEE_IN: marketplace E, desde a taxa de transferência, o 2% P2P).
		// Este é o ÚNICO lugar onde a taxa entra no cálculo; no giro ela não é somada de novo.
		long store = Math.max(0, -ledger.sumAmountByKindBetween(CoinEntry.Kind.PURCHASE, from, to));
		long fees = Math.max(0, ledger.sumAmountByKindBetween(CoinEntry.Kind.FEE_IN, from, to));
		long inflow = saturatingAdd(store, fees);
		// Compras com Pix: cada compra tira faíscas do cofre e vira procura por utilidade.
		long purchases = Math.max(0, ledger.sumAmountByKindBetween(CoinEntry.Kind.SPARK_PURCHASE, from, to));
		var supply = coins.supply();
		return new CoinEconomyCalculator.Metrics(escrow, p2p, inflow, issuance, supply.circulacao(),
			supply.cofre(), purchases, store);
	}

	private String note(CoinEconomyCalculator.Metrics metrics, CoinEconomyCalculator.Result result,
			CoinEconomyCalculator.FloorUpdate update) {
		return "Reavaliação automática por uso: giro " + faiscas(metrics.escrowUsage() + metrics.p2pUsage())
			+ ", retorno ao cofre " + faiscas(metrics.treasuryInflow())
			+ ", emissão " + faiscas(metrics.issuance()) + ", cofre " + faiscas(metrics.treasuryBalance())
			+ ", índice " + String.format(java.util.Locale.ROOT, "%.2f", result.index())
			+ ", piso " + faiscas(update.effectiveFloorMicros())
			+ (update.boostActive() ? " (reforçado)" : "");
	}

	private static long saturatingAdd(long a, long b) {
		long sum = a + b;
		return sum < 0 ? Long.MAX_VALUE : sum;
	}

	private static String faiscas(long mf) {
		return java.math.BigDecimal.valueOf(mf, 3).stripTrailingZeros().toPlainString();
	}
}

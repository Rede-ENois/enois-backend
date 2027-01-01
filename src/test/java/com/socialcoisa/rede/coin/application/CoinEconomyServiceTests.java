package com.socialcoisa.rede.coin.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.coin.application.port.out.CoinEconomyStateRepository;
import com.socialcoisa.rede.coin.application.port.out.CoinLedgerRepository;
import com.socialcoisa.rede.coin.domain.CoinEconomyState;
import com.socialcoisa.rede.coin.domain.CoinEntry;
import org.junit.jupiter.api.Tag;
import com.socialcoisa.rede.coin.domain.CoinRate;

/**
 * O botão "Recalcular agora" rodava a mesma conta do cron e publicava uma cotação nova a cada
 * clique — no histórico da QA isso virou uma publicação por segundo, mexendo no mercado. Agora a
 * publicação é, no máximo, uma por período (24h): spam no botão não move o preço.
 */

@Tag("critico")
class CoinEconomyServiceTests {

	private static final Instant START = Instant.parse("2026-10-01T03:10:00Z");

	private final AtomicReference<CoinRate> latest =
		new AtomicReference<>(new CoinRate("rate_1", 1, 20_000, null, START.minus(Duration.ofDays(2))));

	private final AtomicReference<CoinEconomyState> floorState = new AtomicReference<>();

	private final AtomicReference<Instant> now = new AtomicReference<>(START);

	/** Cada serviço ganha o SEU mock de cotação: re-trocar stub num mock compartilhado executa
	 * o answer antigo com o argumento do matcher (0) — daí o "cotação precisa ser positiva". */
	private CoinRateService rates;

	private final Clock clock = new Clock() {

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now.get();
		}
	};

	@Test
	void spamNoBotaoPublicaUmaVezSo() {
		CoinEconomyService service = service();

		var first = service.recalculate();
		assertThat(first.published()).isTrue();
		assertThat(first.currentMicros()).isEqualTo(19_000);
		assertThat(first.due()).isFalse();

		// O caso do histórico da QA: uma publicação por segundo, cada clique mexendo no mercado.
		for (int click = 0; click < 50; click++) {
			now.set(now.get().plus(Duration.ofSeconds(1)));
			var again = service.recalculate();
			assertThat(again.published()).isFalse();
			assertThat(again.currentMicros()).isEqualTo(19_000);
			assertThat(again.due()).isFalse();
		}
		verify(rates, times(1)).publish(anyLong(), anyString());
	}

	@Test
	void depoisDeUmPeriodoInteiroOPassoVoltaACheio() {
		CoinEconomyService service = service();
		service.recalculate();

		now.set(now.get().plus(Duration.ofHours(24)));
		assertThat(service.snapshot().due()).isTrue();
		var next = service.recalculate();

		assertThat(next.elapsedFraction()).isEqualTo(1.0);
		assertThat(next.published()).isTrue();
		assertThat(next.currentMicros()).isEqualTo(18_050);
		assertThat(next.due()).isFalse();
	}

	@Test
	void cronDepoisDePublicarNaoPublicaDeNovoNoMesmoDia() {
		CoinEconomyService service = service();
		service.recalculate();

		now.set(now.get().plus(Duration.ofHours(24)));
		service.scheduledRecalculate();
		service.scheduledRecalculate();
		service.scheduledRecalculate();

		// A do primeiro dia + a do dia seguinte; o resto do dia não publica nada.
		verify(rates, times(2)).publish(anyLong(), anyString());
	}

	@Test
	void painelMostraOPassoQueVaiSerPublicado() {
		CoinEconomyService service = service();
		service.recalculate();

		// Meio período depois o painel já antecipa o passo cheio do fechamento do dia.
		now.set(now.get().plus(Duration.ofHours(12)));
		var snapshot = service.snapshot();

		assertThat(snapshot.published()).isFalse();
		assertThat(snapshot.currentMicros()).isEqualTo(19_000);
		assertThat(snapshot.elapsedFraction()).isEqualTo(0.5);
		assertThat(snapshot.result().suggestedMicros()).isEqualTo(18_050);
		assertThat(snapshot.due()).isFalse();
		assertThat(snapshot.nextEvaluationAt()).isEqualTo(now.get().plus(Duration.ofHours(12)));
	}

	@Test
	void cronAntesDoPeriodoFecharNaoPublica() {
		CoinEconomyService service = service();
		service.recalculate();

		now.set(now.get().plus(Duration.ofHours(20)));
		service.scheduledRecalculate();

		verify(rates, times(1)).publish(anyLong(), anyString());
	}

	// ===== A rodada mensal COMPLETA: recalcula do zero e ignora a trava do período suave.

	@Test
	void aRodadaMensalPublicaMesmoComOPeriodoDe3hEmAberto() {
		// Giro 1,6× a meta com escassez 1,25 → índice 2 → cálculo completo: 10.000 × 2 = 20.000.
		CoinEconomyService service = service(80_000_000L);
		service.recalculate();

		// 1 hora depois do passo suave o período de 3h ainda está em aberto, mas a validação
		// mensal é de referência: recalcula e publica do mesmo jeito.
		now.set(now.get().plus(Duration.ofHours(1)));
		var monthly = service.monthlyRecalculate();

		assertThat(monthly.published()).isTrue();
		// 20.200 → 20.000 não é o passo de 1% do controle suave: é o preço completo recalculado.
		assertThat(monthly.result().suggestedMicros()).isEqualTo(20_000);
		verify(rates, times(2)).publish(anyLong(), anyString());
	}

	@Test
	void aRodadaMensalNaoParteDoUltimoValor() {
		// A cotação vigente está em 90.000 (histórico qualquer); o cálculo completo com as
		// métricas atuais tem que devolver o MESMO preço que devolveria se a vigente fosse 1.000.
		latest.set(new CoinRate("rate_2", 1, 90_000, null, START.minus(Duration.ofDays(1))));
		CoinEconomyService service = service(80_000_000L);
		var deUmaVigenciaAlta = service.monthlyRecalculate();

		latest.set(new CoinRate("rate_3", 1, 1_000, null, START.minus(Duration.ofDays(1))));
		CoinEconomyService outro = service(80_000_000L);
		var deUmaVigenciaBaixa = outro.monthlyRecalculate();

		assertThat(deUmaVigenciaAlta.result().suggestedMicros()).isEqualTo(20_000);
		assertThat(deUmaVigenciaAlta.result().suggestedMicros())
			.isEqualTo(deUmaVigenciaBaixa.result().suggestedMicros());
	}

	@Test
	void aRodadaMensalSemMudancaNadaPublica() {
		// Giro 0,8× a meta com escassez 1,25 → índice 1 → o completo reproduz a âncora 10.000,
		// que é exatamente a cotação vigente: repetir o mês não publica linha nova.
		latest.set(new CoinRate("rate_1", 1, 10_000, null, START.minus(Duration.ofDays(1))));
		CoinEconomyService service = service(40_000_000L);

		var monthly = service.monthlyRecalculate();

		assertThat(monthly.published()).isFalse();
		verify(rates, times(0)).publish(anyLong(), anyString());
	}

	@Test
	void aoAtingirUmRealPublicaNoTetoEAtivaOPisoReforcadoPor30Dias() {
		latest.set(new CoinRate("rate_1", 98, 980_000, null, START.minus(Duration.ofDays(2))));
		CoinEconomyService service = service(200_000_000L);

		var result = service.recalculate();

		assertThat(result.published()).isTrue();
		assertThat(result.currentMicros()).isEqualTo(1_000_000);
		assertThat(result.floor().boosted()).isTrue();
		assertThat(result.floor().effectiveMicros()).isEqualTo(100_000);
		assertThat(result.floor().normalMicros()).isEqualTo(50_000);
		assertThat(result.floor().peakMicros()).isEqualTo(1_000_000);
		assertThat(floorState.get()).isNotNull();
		assertThat(floorState.get().boostUntil()).isEqualTo(START.plus(Duration.ofDays(30)));
		assertThat(floorState.get().floorMicros()).isEqualTo(50_000);
	}

	@Test
	void pisoReforcadoSeguraAQuedaAteExpirarEVoltaAoPisoEvolutivo() {
		floorState.set(new CoinEconomyState(50_000, 1_000_000,
			START.plus(Duration.ofDays(10)), START.minus(Duration.ofDays(1))));
		latest.set(new CoinRate("rate_1", 1, 102_000, null, START.minus(Duration.ofDays(2))));
		CoinEconomyService service = service(0L);

		var held = service.recalculate();
		assertThat(held.published()).isTrue();
		// 102.000 × 0,95 = 96.900, mas o piso reforçado de R$ 0,10 segura em 100.000.
		assertThat(held.currentMicros()).isEqualTo(100_000);
		assertThat(held.floor().boosted()).isTrue();
		assertThat(held.floor().effectiveMicros()).isEqualTo(100_000);

		// 11 dias depois o reforço de 30 dias expirou: vale o piso evolutivo normal (5% do pico).
		now.set(START.plus(Duration.ofDays(11)));
		latest.set(new CoinRate("rate_2", 1, 102_000, null, now.get().minus(Duration.ofDays(2))));
		var free = service.recalculate();
		assertThat(free.published()).isTrue();
		assertThat(free.currentMicros()).isEqualTo(96_900);
		assertThat(free.floor().boosted()).isFalse();
		assertThat(free.floor().normalMicros()).isEqualTo(50_000);
		assertThat(free.floor().peakMicros()).isEqualTo(1_000_000);
		assertThat(floorState.get().boostUntil()).isNull();
	}

	@Test
	void pisoEvoluiComOPicoESalvaOEstado() {
		latest.set(new CoinRate("rate_1", 100, 500_000, null, START.minus(Duration.ofDays(2))));
		CoinEconomyService service = service(0L);

		var result = service.recalculate();

		assertThat(result.published()).isTrue();
		assertThat(result.currentMicros()).isEqualTo(475_000);
		assertThat(result.floor().normalMicros()).isEqualTo(25_000);
		assertThat(result.floor().peakMicros()).isEqualTo(500_000);
		assertThat(result.floor().effectiveMicros()).isEqualTo(25_000);
		assertThat(floorState.get().floorMicros()).isEqualTo(25_000);
		assertThat(floorState.get().peakMicros()).isEqualTo(500_000);
	}

	private CoinEconomyService service() {
		return service(0L);
	}

	/** O giro P2P é lido do DÉBITO do remetente (TRANSFER_OUT negativo: o mock devolve a soma crua). */
	private CoinEconomyService service(long escrowUsage) {
		return service(escrowUsage, 0L);
	}

	private CoinEconomyService service(long escrowUsage, long p2pUsage) {

		rates = mock(CoinRateService.class);
		CoinLedgerRepository ledger = mock(CoinLedgerRepository.class);
		// O stub específico do escrow vem DEPOIS do coringa: no Mockito o último stub que casa
		// vence — assim só o ESCROW_HOLD se move e emissão/P2P/taxas ficam zeradas (um stub
		// coringa sozinho devolveria o mesmo valor para TODOS os tipos e estragaria a conta).
		when(ledger.sumAmountByKindBetween(any(), any(), any())).thenReturn(0L);
		when(ledger.sumAmountByKindBetween(eq(CoinEntry.Kind.ESCROW_HOLD), any(), any()))
			.thenReturn(escrowUsage);
		when(ledger.sumAmountByKindBetween(eq(CoinEntry.Kind.TRANSFER_OUT), any(), any()))
			.thenReturn(-p2pUsage);

		when(rates.latest()).thenAnswer(invocation -> latest.get());
		when(rates.publish(anyLong(), anyString())).thenAnswer(invocation -> {
			CoinRate rate = CoinRate.create(invocation.getArgument(0), invocation.getArgument(1), now.get());
			latest.set(rate);
			return rate;
		});

		CoinService coins = mock(CoinService.class);
		when(coins.supply())
			.thenReturn(new CoinService.SupplyView(2_000_000_000, 1_000_000_000, 1_000_000_000,
				1_000_000_000, true));

		CoinEconomyStateRepository states = mock(CoinEconomyStateRepository.class);
		when(states.find()).thenAnswer(invocation -> Optional.ofNullable(floorState.get()));
		when(states.save(any())).thenAnswer(invocation -> {
			CoinEconomyState state = invocation.getArgument(0);
			floorState.set(state);
			return state;
		});

		return new CoinEconomyService(ledger, rates, coins, states, clock, true, 24, 10_000, 30,
			0.05, 0.5, 1.0, 0.5, 0.5, 0.08, 0.05, 10_000, 1_000_000, 0.05, 1_000_000, 100_000, 30);
	}

}
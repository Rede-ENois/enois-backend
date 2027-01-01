package com.socialcoisa.rede.dailygames;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import com.socialcoisa.rede.coin.application.CoinRateService;
import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.coin.domain.CoinRate;
import com.socialcoisa.rede.notifications.application.NotificationService;
import com.socialcoisa.rede.profile.application.port.out.UserProfileRepository;
import com.socialcoisa.rede.profile.domain.UserProfile;

class DailyGameRewardsDoubleTests {

	@Test
	void apostaDuplaVencidaPagaODobroDeFaiscas() {
		LocalDate day = LocalDate.of(2026, 10, 16);
		Instant start = Instant.parse("2026-10-16T03:00:00Z");
		CoinService coins = mock(CoinService.class);
		CoinRateService rates = mock(CoinRateService.class);
		when(rates.currentBrlMicros()).thenReturn(CoinRate.INITIAL_BRL_MICROS);
		NotificationService notifications = mock(NotificationService.class);
		UserProfileRepository profiles = mock(UserProfileRepository.class);
		DailyWordService words = mock(DailyWordService.class);
		DailyMazeService maze = mock(DailyMazeService.class);
		DailyBlocksService blocks = mock(DailyBlocksService.class);
		when(words.payoutOrder(day)).thenReturn(List.of("winner"));
		when(words.doubleBonus(day, "winner")).thenReturn(true);
		when(maze.payoutOrder(day)).thenReturn(List.of());
		when(blocks.payoutOrder(day)).thenReturn(List.of());
		UserProfile winner = mock(UserProfile.class);
		when(winner.id()).thenReturn("winner");
		when(winner.identityVerified()).thenReturn(true);
		when(winner.createdAt()).thenReturn(start.minus(Duration.ofDays(30)));
		when(profiles.findAllByIds(anyCollection())).thenAnswer(call -> List.of(winner));

		var rewards = new DailyGameRewardsService(coins, rates, notifications, profiles,
			Clock.fixed(Instant.parse("2026-10-20T12:00:00Z"), ZoneOffset.UTC),
			mock(PlatformTransactionManager.class), words, maze, blocks);

		org.assertj.core.api.Assertions.assertThat(rewards.settle(day)).isEqualTo(1);
		long doubledPrize = rewards.prizeFor(1) * 2;
		verify(coins).reward(eq("winner"), eq(doubledPrize),
			eq("jogos:palavras:2026-10-16:winner"), startsWith("Jogo diário"));
	}

	@Test
	void acheFacilVencidoPagaODobroDoDobrarAposta() {
		LocalDate day = LocalDate.of(2026, 10, 16);
		Instant start = Instant.parse("2026-10-16T03:00:00Z");
		CoinService coins = mock(CoinService.class);
		CoinRateService rates = mock(CoinRateService.class);
		when(rates.currentBrlMicros()).thenReturn(CoinRate.INITIAL_BRL_MICROS);
		NotificationService notifications = mock(NotificationService.class);
		UserProfileRepository profiles = mock(UserProfileRepository.class);
		DailyWordService words = mock(DailyWordService.class);
		DailyMazeService maze = mock(DailyMazeService.class);
		DailyBlocksService blocks = mock(DailyBlocksService.class);
		when(words.payoutOrder(day)).thenReturn(List.of("winner"));
		when(words.acheFacilBonus(day, "winner")).thenReturn(true);
		when(words.doubleBonus(day, "winner")).thenReturn(true);
		when(maze.payoutOrder(day)).thenReturn(List.of());
		when(blocks.payoutOrder(day)).thenReturn(List.of());
		UserProfile winner = mock(UserProfile.class);
		when(winner.id()).thenReturn("winner");
		when(winner.identityVerified()).thenReturn(true);
		when(winner.createdAt()).thenReturn(start.minus(Duration.ofDays(30)));
		when(profiles.findAllByIds(anyCollection())).thenAnswer(call -> List.of(winner));

		var rewards = new DailyGameRewardsService(coins, rates, notifications, profiles,
			Clock.fixed(Instant.parse("2026-10-20T12:00:00Z"), ZoneOffset.UTC),
			mock(PlatformTransactionManager.class), words, maze, blocks);

		org.assertj.core.api.Assertions.assertThat(rewards.settle(day)).isEqualTo(1);
		long quadrupledPrize = rewards.prizeFor(1) * 4;
		verify(coins).reward(eq("winner"), eq(quadrupledPrize),
			eq("jogos:palavras:2026-10-16:winner"), startsWith("Jogo diário"));
	}

	@SuppressWarnings("unchecked")
	private static <T> java.util.Collection<T> anyCollection() {
		return org.mockito.ArgumentMatchers.any();
	}
}

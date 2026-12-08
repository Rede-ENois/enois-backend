package com.socialcoisa.rede.coin.economy;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

/**
 * O relógio da plataforma para a economia: o dia e o mês são os de São Paulo, o mesmo fuso da
 * presença e da sequência. "Hoje" é sempre o dia de São Paulo — um usuário não ganha dois RBU
 * por estar no fuso de Tóquio, nem perde o de ontem por ter atravessado meia-noite local.
 */
public final class PlatformClock {

	/** Fuso da plataforma (o mesmo do extrato, da presença e da sequência). */
	public static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");

	/** Tamanho do lote de emissão (concorrência do distribuidor: poucas transações grandes). */
	public static final int BATCH = 200;

	private final Clock clock;

	public PlatformClock(Clock clock) {
		this.clock = clock;
	}

	public LocalDate today() {
		return LocalDate.now(clock.withZone(ZONE));
	}

	public YearMonth month() {
		return YearMonth.from(today());
	}

	public Instant startOfDay(LocalDate day) {
		return day.atStartOfDay(ZONE).toInstant();
	}

	public Instant startOfNextDay(LocalDate day) {
		return day.plusDays(1).atStartOfDay(ZONE).toInstant();
	}

	public Instant now() {
		return Instant.now(clock);
	}

	/** Dias corridos entre {@code from} e {@code to} (inclusive dos dois lados); 0 se invertido. */
	public static long daysInclusive(LocalDate from, LocalDate to) {
		if (to.isBefore(from)) {
			return 0;
		}
		return ChronoUnit.DAYS.between(from, to) + 1;
	}
}
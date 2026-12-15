package com.socialcoisa.rede.dailygames;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import com.socialcoisa.rede.coin.application.CoinService;
import com.socialcoisa.rede.dailygames.blocks.BlocksEngine;

/**
 * The state reveals a short window of upcoming pieces, and the window follows the game. The replay
 * follows the actions, not the clock: a player whose moves arrive late or in a burst sees the same
 * board they saw on their own screen (issue #1357).
 */
class DailyBlocksServiceTest {

	private static final long SEED = 1;

	@Test
	void revealsOnlyTheNextWindowOfPieces() {
		var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
		new ResourceDatabasePopulator(new ClassPathResource("db/migration/V120__daily_blocks_games.sql")).execute(ds);
		JdbcTemplate jdbc = new JdbcTemplate(ds);
		MutableClock clock = new MutableClock(Instant.parse("2026-10-18T12:00:00Z"));
		var service = new DailyBlocksService(jdbc, clock, mock(CoinService.class));

		// The design system refills below 20 queued pieces (REFILL_THRESHOLD); the window stays above it.
		assertTrue(DailyBlocksService.PIECES_AHEAD > 20);
		var started = service.start("u1");
		long seed = jdbc.queryForObject("select seed from daily_blocks_challenges", Long.class);
		assertEquals(DailyBlocksService.PIECES_AHEAD, started.pieces().size());
		assertEquals(BlocksEngine.pieceSequence(seed, DailyBlocksService.PIECES_AHEAD, 1), started.pieces());

		clock.advance(Duration.ofMillis(200));
		var dropped = service.action("u1", "HARD_DROP", "request_0001", null);
		assertEquals("PLAYING", dropped.status());
		assertEquals(BlocksEngine.pieceSequence(seed, DailyBlocksService.PIECES_AHEAD, 2), dropped.pieces());
	}

	@Test
	void replayFollowsTheActionsNotTheArrivalTime() {
		var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
		new ResourceDatabasePopulator(new ClassPathResource("db/migration/V120__daily_blocks_games.sql")).execute(ds);
		JdbcTemplate jdbc = new JdbcTemplate(ds);
		MutableClock clock = new MutableClock(Instant.parse("2026-10-18T12:00:00Z"));
		var service = new DailyBlocksService(jdbc, clock, mock(CoinService.class));

		service.start("u1");
		// Fixed seed so the sequence under test is the same on every run.
		jdbc.update("update daily_blocks_challenges set seed=?", SEED);
		int target = jdbc.queryForObject("select target_lines from daily_blocks_challenges", Integer.class);

		// What the player saw: one key press per client tick (100 ms), soft drops and locks included —
		// the client never puts two actions on the same tick.
		List<String> actions = new ArrayList<>();
		var local = run(SEED, target, List.of());
		int gravityTick = 5;
		while (local.status() == BlocksEngine.Status.PLAYING && local.elapsedTicks() < 5_000) {
			if (local.elapsedTicks() < gravityTick - 1) {
				actions.add("SOFT_DROP");
			} else {
				actions.add("HARD_DROP");
				gravityTick += 5;
			}
			local = run(SEED, target, actions);
		}
		assertEquals(BlocksEngine.Status.LOST, local.status());

		// What the server received: the player renders slower than the server clock (one client tick
		// per nine actions). The old replay ran gravity on arrival ticks, so the piece dropped on the
		// server landed on a different tick, or, last, after the player's own end of the match.
		clock.advance(Duration.ofMillis(100));
		for (int i = 0; i < actions.size(); i++) {
			clock.advance(Duration.ofMillis(i % 9 == 8 ? 190 : 81));
			var after = service.action("u1", actions.get(i), String.format("request_%04d", i), null);
			if (!"PLAYING".equals(after.status())) return;
		}
		// The last submitted action ended the match: the state must be the board the player saw.
		var state = service.state("u1", null);
		assertEquals(local.status().name(), state.status());
		assertEquals(local.score(), state.score());
		assertEquals(local.board(), state.board());
		assertEquals(local.activeCells(), state.activeCells());
	}

	/**
	 * The piece the player steers keeps its row between moves even though the client sends a
	 * {@code SOFT_DROP} on every tick: the client's gravity runs on its own tick, not inside the
	 * key press, so the server's board must keep the piece where the player moved it (#1357).
	 */
	@Test
	void softDropDoesNotFallOutsideTheGravityTick() {
		var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
		new ResourceDatabasePopulator(new ClassPathResource("db/migration/V120__daily_blocks_games.sql")).execute(ds);
		JdbcTemplate jdbc = new JdbcTemplate(ds);
		MutableClock clock = new MutableClock(Instant.parse("2026-10-18T12:00:00Z"));
		var service = new DailyBlocksService(jdbc, clock, mock(CoinService.class));

		service.start("u1");
		jdbc.update("update daily_blocks_challenges set seed=?", SEED);
		int spawnedRow = BlocksEngine.replay(SEED, 3, List.of()).activeCells().get(0).y();

		clock.advance(Duration.ofMillis(200));
		var afterOne = service.action("u1", "SOFT_DROP", "request_0001", null);
		clock.advance(Duration.ofMillis(200));
		var afterTwo = service.action("u1", "SOFT_DROP", "request_0002", null);

		assertEquals(spawnedRow, afterOne.activeCells().stream().mapToInt(BlocksEngine.Cell::y).min().orElseThrow());
		assertEquals(spawnedRow, afterTwo.activeCells().stream().mapToInt(BlocksEngine.Cell::y).min().orElseThrow());
		assertEquals(BlocksEngine.RULES_VERSION, afterTwo.rulesVersion());
	}

	private static BlocksEngine.Result run(long seed, int target, List<String> actions) {
		return BlocksEngine.replay(seed, target, actions.stream().map(BlocksEngine.Action::valueOf).toList());
	}
}

package com.socialcoisa.rede.edraw;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import com.socialcoisa.rede.shared.audit.AuditTrail;
import com.socialcoisa.rede.shared.security.ActionThrottle;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * Núcleo do Édraw: canvas 3840x2160, leitura por chunks, energia autoritativa (1 pixel/hora,
 * teto 50), pintura idempotente e recursos de engajamento (histórico, ranking, conquistas,
 * eventos, galeria e linha do tempo).
 */
@Service
public class EdrawCanvasService {

	public static final int WIDTH = 3840;
	public static final int HEIGHT = 2160;
	public static final int CHUNK_SIZE = 256;
	public static final int CHUNK_COLS = (WIDTH + CHUNK_SIZE - 1) / CHUNK_SIZE;
	public static final int CHUNK_ROWS = (HEIGHT + CHUNK_SIZE - 1) / CHUNK_SIZE;
	public static final int BOOSTER_PIXELS = 2500;
	public static final long BOOSTER_PRICE_CENTS = 10_000L;
	public static final int ENERGY_MAX = 50;
	public static final int ENERGY_INITIAL = 1;
	public static final Duration ENERGY_INTERVAL = Duration.ofHours(1);
	private static final int MAX_BATCH = 64;
	private static final ZoneId BR = ZoneId.of("America/Sao_Paulo");
	private static final String DEFAULT_COLOR = "#FFFFFF";

	private final JdbcTemplate jdbc;
	private final Clock clock;
	private final ActionThrottle throttle;
	private final AuditTrail audit;

	public EdrawCanvasService(JdbcTemplate jdbc, Clock clock, ActionThrottle throttle, AuditTrail audit) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.throttle = throttle;
		this.audit = audit;
	}

	public record PixelInput(int x, int y, String colorHex) {}
	private record PrevPixel(int colorRgb, String colorHex, String userId, String origin, Timestamp changedAt) {}
	private record UndoRequest(String requestId, int hourlySpent, int boosterSpent, Timestamp createdAt) {}
	private record UndoPixel(int x, int y, String paintedColorHex, Timestamp paintedAt, Integer prevColorRgb,
			String prevColorHex, String prevUserId, String prevOrigin, Timestamp prevChangedAt) {}
	public record PixelView(int x, int y, int colorRgb, String colorHex, String userId, String username,
			String origin, Instant changedAt) {}
	public record ChunkView(int cx, int cy, int size, List<PixelView> pixels) {}
	public record EnergyView(int available, int boosterPixels, int max, Instant nextRegenAt) {}
	public record PaintResult(EnergyView energy, List<PixelView> pixels, boolean alreadyApplied,
			List<String> unlockedAchievements) {}
	public record UndoResult(EnergyView energy, List<PixelView> pixels) {}
	public record HistoryEntry(long id, int x, int y, int colorRgb, String colorHex, String oldColorHex,
			String userId, String username, String origin, Instant changedAt) {}
	public record PixelInfo(int x, int y, int colorRgb, String colorHex, String userId, String username,
			String origin, Instant changedAt, boolean painted, List<HistoryEntry> history) {}
	public record TimelinePoint(LocalDate day, int pixels, int contributors) {}
	public record RankingEntry(int rank, String userId, String username, String name, long pixelsPainted,
			long pixelsKept, long colors, int chunks) {}
	public record AchievementView(String code, String label, Instant unlockedAt) {}
	public record UserStats(String userId, String username, String name, EnergyView energy, long pixelsPainted,
			long pixelsKept, long colors, int chunks, int rank, List<AchievementView> achievements) {}
	public record EventView(String id, String title, String description, int targetPixels, Integer regionX,
			Integer regionY, Integer regionW, Integer regionH, Instant startsAt, Instant endsAt,
			String state, long paintedPixels, int contributors) {}
	public record HighlightView(String id, String title, String description, int x, int y, int w, int h,
			String createdBy, Instant createdAt) {}
	public record RegionView(int chunkX, int chunkY, int x, int y, int w, int h, long pixels, long authors) {}
	public record GalleryView(List<HighlightView> highlights, List<RegionView> topRegions) {}
	public record StateView(int width, int height, int chunkSize, int chunkCols, int chunkRows, int boosterPixels,
			long boosterPriceCents, int energyMax, int energyInitial, int energyIntervalSeconds) {}

	public StateView state() {
		return new StateView(WIDTH, HEIGHT, CHUNK_SIZE, CHUNK_COLS, CHUNK_ROWS, BOOSTER_PIXELS,
			BOOSTER_PRICE_CENTS, ENERGY_MAX, ENERGY_INITIAL, (int) ENERGY_INTERVAL.toSeconds());
	}

	private static String hexOf(int rgb) {
		return String.format("#%06X", rgb & 0xFFFFFF);
	}

	private static int rgbOf(String hex) {
		return Integer.parseInt(hex.substring(1), 16);
	}

	private static String normalizeColor(String raw) {
		if (raw == null) {
			throw new ApiException(400, "EDRAW_INVALID_COLOR", "Informe uma cor hexadecimal #RRGGBB.");
		}
		String value = raw.trim();
		if (!value.matches("#[0-9A-Fa-f]{6}")) {
			throw new ApiException(400, "EDRAW_INVALID_COLOR", "Informe uma cor hexadecimal #RRGGBB.");
		}
		return value.toUpperCase(Locale.ROOT);
	}

	private static void validateCoordinate(int x, int y) {
		if (x < 0 || x >= WIDTH || y < 0 || y >= HEIGHT) {
			throw new ApiException(400, "EDRAW_OUT_OF_BOUNDS", "Coordenada fora do canvas.");
		}
	}

	public EnergyView energy(String userId) {
		return refreshEnergy(userId);
	}

	private EnergyView refreshEnergy(String userId) {
		Instant now = clock.instant();
		Timestamp nowTs = Timestamp.from(now);
		jdbc.update("insert into edraw_energy (user_id,available,booster_pixels,last_regen_at,updated_at) values (?,?,0,?,?) "
			+ "on duplicate key update user_id=user_id", userId, ENERGY_INITIAL, nowTs, nowTs);
		var row = jdbc.queryForMap("select available,booster_pixels,last_regen_at from edraw_energy where user_id=?", userId);
		int available = ((Number) row.get("available")).intValue();
		int boosterPixels = ((Number) row.get("booster_pixels")).intValue();
		Instant last = ((Timestamp) row.get("last_regen_at")).toInstant();
		Energy updated = settleEnergy(available, last, now);
		jdbc.update("update edraw_energy set available=?,last_regen_at=?,updated_at=? where user_id=?",
			updated.available(), Timestamp.from(updated.last()), nowTs, userId);
		return new EnergyView(updated.available(), boosterPixels, ENERGY_MAX,
			updated.available() >= ENERGY_MAX ? null : updated.last().plus(ENERGY_INTERVAL));
	}

	/** Credita o pacote de pixels de um Booster aprovado na conta do comprador. */
	@Transactional
	public EnergyView creditBoosterPixels(String userId, int amount) {
		if (amount < 1) {
			return energy(userId);
		}
		Instant now = clock.instant();
		Timestamp nowTs = Timestamp.from(now);
		jdbc.update("insert into edraw_energy (user_id,available,booster_pixels,last_regen_at,updated_at) values (?,?,0,?,?) "
			+ "on duplicate key update user_id=user_id", userId, ENERGY_INITIAL, nowTs, nowTs);
		var row = jdbc.queryForMap("select available,booster_pixels,last_regen_at from edraw_energy where user_id=? for update", userId);
		int available = ((Number) row.get("available")).intValue();
		int boosterPixels = ((Number) row.get("booster_pixels")).intValue();
		Instant last = ((Timestamp) row.get("last_regen_at")).toInstant();
		Energy settled = settleEnergy(available, last, now);
		jdbc.update("update edraw_energy set available=?,booster_pixels=?,last_regen_at=?,updated_at=? where user_id=?",
			settled.available(), boosterPixels + amount, Timestamp.from(settled.last()), nowTs, userId);
		return new EnergyView(settled.available(), boosterPixels + amount, ENERGY_MAX,
			settled.available() >= ENERGY_MAX ? null : settled.last().plus(ENERGY_INTERVAL));
	}

	private record Energy(int available, Instant last) {}

	private static Energy settleEnergy(int available, Instant last, Instant now) {
		int value = Math.max(0, Math.min(ENERGY_MAX, available));
		Instant base = last;
		if (value >= ENERGY_MAX) {
			return new Energy(ENERGY_MAX, now);
		}
		if (now.isAfter(last)) {
			long periods = Duration.between(last, now).toSeconds() / ENERGY_INTERVAL.toSeconds();
			if (periods > 0) {
				int next = (int) Math.min(ENERGY_MAX, value + periods);
				if (next >= ENERGY_MAX) {
					return new Energy(ENERGY_MAX, now);
				}
				value = next;
				base = last.plusSeconds(periods * ENERGY_INTERVAL.toSeconds());
			}
		}
		return new Energy(value, base);
	}

	private String usernameOf(String userId) {
		if (userId == null) {
			return null;
		}
		List<String> values = jdbc.query("select username from users where id=?", (r, n) -> r.getString(1), userId);
		return values.isEmpty() ? null : values.get(0);
	}

	@Transactional
	public PaintResult paint(String userId, String requestId, List<PixelInput> requested) {
		if (requestId == null || !requestId.matches("[A-Za-z0-9_-]{8,80}")) {
			throw new ApiException(400, "INVALID_REQUEST_ID", "Identificador de pintura inválido.");
		}
		if (requested == null || requested.isEmpty() || requested.size() > MAX_BATCH) {
			throw new ApiException(400, "EDRAW_INVALID_PIXELS", "Envie entre 1 e 64 pixels por pintura.");
		}
		throttle.exigePermitido("edraw-paint", userId, 240, Duration.ofMinutes(5));

		LinkedHashMap<Long, PixelInput> unique = new LinkedHashMap<>();
		for (PixelInput input : requested) {
			if (input == null) {
				throw new ApiException(400, "EDRAW_INVALID_PIXELS", "Pixel inválido.");
			}
			validateCoordinate(input.x(), input.y());
			String hex = normalizeColor(input.colorHex());
			unique.put((((long) input.y()) << 32) | (input.x() & 0xffffffffL),
				new PixelInput(input.x(), input.y(), hex));
		}
		List<PixelInput> pixels = new ArrayList<>(unique.values());

		Instant now = clock.instant();
		Timestamp nowTs = Timestamp.from(now);
		String hash = hashPixels(pixels);

		// Serializa por conta: uma linha de energia por usuário é o lock natural para impedir
		// gasto duplo concorrente sem bloquear o canvas inteiro.
		jdbc.update("insert into edraw_energy (user_id,available,booster_pixels,last_regen_at,updated_at) values (?,?,0,?,?) "
			+ "on duplicate key update user_id=user_id", userId, ENERGY_INITIAL, nowTs, nowTs);
		var row = jdbc.queryForMap(
			"select available,booster_pixels,last_regen_at from edraw_energy where user_id=? for update", userId);
		List<Map<String, Object>> prior = jdbc.queryForList(
			"select payload_hash from edraw_paint_requests where user_id=? and request_id=?", userId, requestId);
		if (!prior.isEmpty()) {
			if (!hash.equals(String.valueOf(prior.get(0).get("payload_hash")))) {
				throw new ApiException(409, "IDEMPOTENCY_CONFLICT", "Identificador já usado com outro conteúdo.");
			}
			EnergyView energy = refreshEnergyViewLocked(userId, row, now, nowTs);
			return new PaintResult(energy, pixelViews(pixels), true, List.of());
		}

		int available = ((Number) row.get("available")).intValue();
		int boosterPixels = ((Number) row.get("booster_pixels")).intValue();
		Instant last = ((Timestamp) row.get("last_regen_at")).toInstant();
		Energy settled = settleEnergy(available, last, now);
		if (settled.available() + boosterPixels < pixels.size()) {
			throw new ApiException(409, "EDRAW_NO_ENERGY",
				"Você não tem pixels suficientes. Cada pixel volta em 1 hora (máximo 50) ou use um Booster.");
		}
		int takeBooster = Math.min(boosterPixels, pixels.size());
		int takeHourly = pixels.size() - takeBooster;
		if (takeHourly > settled.available()) {
			takeHourly = settled.available();
			takeBooster = pixels.size() - takeHourly;
		}
		int remainingBooster = boosterPixels - takeBooster;
		int remaining = settled.available() - takeHourly;
		Instant nextRegen = settled.available() >= ENERGY_MAX && takeHourly > 0 ? now : settled.last();
		jdbc.update("update edraw_energy set available=?,booster_pixels=?,last_regen_at=?,updated_at=? where user_id=?",
			remaining, remainingBooster, Timestamp.from(nextRegen), nowTs, userId);
		jdbc.update("insert into edraw_paint_requests (user_id,request_id,payload_hash,pixels_count,created_at,"
			+ "hourly_spent,booster_spent) values (?,?,?,?,?,?,?)",
			userId, requestId, hash, pixels.size(), nowTs, takeHourly, takeBooster);

		for (PixelInput pixel : pixels) {
			List<PrevPixel> previous = jdbc.query(
				"select color_rgb,color_hex,user_id,origin,changed_at from edraw_pixels where x=? and y=?",
				(rs, n) -> new PrevPixel(rs.getInt("color_rgb"), rs.getString("color_hex"),
					rs.getString("user_id"), rs.getString("origin"), rs.getTimestamp("changed_at")),
				pixel.x(), pixel.y());
			PrevPixel before = previous.isEmpty() ? null : previous.get(0);
			String oldHex = before == null ? null : before.colorHex();
			jdbc.update("insert into edraw_paint_request_pixels (user_id,request_id,x,y,painted_color_hex,painted_at,"
				+ "prev_color_rgb,prev_color_hex,prev_user_id,prev_origin,prev_changed_at) values (?,?,?,?,?,?,?,?,?,?,?)",
				userId, requestId, pixel.x(), pixel.y(), pixel.colorHex(), nowTs,
				before == null ? null : before.colorRgb(), before == null ? null : before.colorHex(),
				before == null ? null : before.userId(), before == null ? null : before.origin(),
				before == null ? null : before.changedAt());
			int rgb = rgbOf(pixel.colorHex());
			int cx = pixel.x() / CHUNK_SIZE;
			int cy = pixel.y() / CHUNK_SIZE;
			jdbc.update("insert into edraw_pixels (x,y,chunk_x,chunk_y,color_rgb,color_hex,user_id,origin,changed_at) "
				+ "values (?,?,?,?,?,?,?,'USER',?) on duplicate key update color_rgb=?,color_hex=?,user_id=?,origin='USER',changed_at=?",
				pixel.x(), pixel.y(), cx, cy, rgb, pixel.colorHex(), userId, nowTs,
				rgb, pixel.colorHex(), userId, nowTs);
			jdbc.update("insert into edraw_pixel_history (x,y,chunk_x,chunk_y,color_rgb,color_hex,old_color_hex,user_id,origin,booster_id,changed_at) "
				+ "values (?,?,?,?,?,?,?,?,'USER',null,?)",
				pixel.x(), pixel.y(), cx, cy, rgb, pixel.colorHex(), oldHex, userId, nowTs);
		}

		List<String> unlocked = awardAchievements(userId, nowTs);
		EnergyView energy = new EnergyView(remaining, remainingBooster, ENERGY_MAX,
			remaining >= ENERGY_MAX ? null : nextRegen.plus(ENERGY_INTERVAL));
		return new PaintResult(energy, pixelViews(pixels), false, unlocked);
	}

	/**
	 * Desfaz a última pintura da conta feita nos últimos 5 minutos: restaura cada pixel ao estado
	 * anterior, marca o pedido como desfeito e devolve à conta os pixels gastos (comuns e Booster).
	 * Se alguém alterou o pixel depois, recusa sem mexer em nada.
	 */
	@Transactional
	public UndoResult undoLastPaint(String userId) {
		Instant now = clock.instant();
		Timestamp nowTs = Timestamp.from(now);
		jdbc.update("insert into edraw_energy (user_id,available,booster_pixels,last_regen_at,updated_at) values (?,?,0,?,?) "
			+ "on duplicate key update user_id=user_id", userId, ENERGY_INITIAL, nowTs, nowTs);
		Map<String, Object> energyRow = jdbc.queryForMap(
			"select available,booster_pixels,last_regen_at from edraw_energy where user_id=? for update", userId);
		int available = ((Number) energyRow.get("available")).intValue();
		int boosterPixels = ((Number) energyRow.get("booster_pixels")).intValue();
		Instant last = ((Timestamp) energyRow.get("last_regen_at")).toInstant();
		Energy settled = settleEnergy(available, last, now);

		Timestamp cutoff = Timestamp.from(now.minus(Duration.ofMinutes(5)));
		List<UndoRequest> requests = jdbc.query(
			"select request_id,hourly_spent,booster_spent,created_at from edraw_paint_requests "
				+ "where user_id=? and undone_at is null and created_at>=? order by created_at desc limit 1",
			(rs, n) -> new UndoRequest(rs.getString("request_id"), rs.getInt("hourly_spent"),
				rs.getInt("booster_spent"), rs.getTimestamp("created_at")),
			userId, cutoff);
		if (requests.isEmpty()) {
			throw new ApiException(409, "EDRAW_UNDO_UNAVAILABLE",
				"Não há pintura para desfazer nos últimos 5 minutos.");
		}
		UndoRequest request = requests.get(0);
		List<UndoPixel> pixels = jdbc.query(
			"select x,y,painted_color_hex,painted_at,prev_color_rgb,prev_color_hex,prev_user_id,prev_origin,"
				+ "prev_changed_at from edraw_paint_request_pixels where user_id=? and request_id=? order by x,y",
			(rs, n) -> {
				Object prevRgb = rs.getObject("prev_color_rgb");
				return new UndoPixel(rs.getInt("x"), rs.getInt("y"), rs.getString("painted_color_hex"),
					rs.getTimestamp("painted_at"), prevRgb == null ? null : ((Number) prevRgb).intValue(),
					rs.getString("prev_color_hex"), rs.getString("prev_user_id"), rs.getString("prev_origin"),
					rs.getTimestamp("prev_changed_at"));
			}, userId, request.requestId());
		if (pixels.isEmpty()) {
			throw new ApiException(409, "EDRAW_UNDO_UNAVAILABLE", "Esta pintura não pode mais ser desfeita.");
		}
		for (UndoPixel pixel : pixels) {
			Integer matches = jdbc.queryForObject(
				"select count(*) from edraw_pixels where x=? and y=? and user_id=? and color_hex=? and changed_at=?",
				Integer.class, pixel.x(), pixel.y(), userId, pixel.paintedColorHex(), request.createdAt());
			if (matches == null || matches == 0) {
				throw new ApiException(409, "EDRAW_UNDO_CONFLICT",
					"Esse pixel já foi alterado depois; não dá para desfazer.");
			}
			int cx = pixel.x() / CHUNK_SIZE;
			int cy = pixel.y() / CHUNK_SIZE;
			if (pixel.prevColorHex() == null) {
				jdbc.update("delete from edraw_pixels where x=? and y=?", pixel.x(), pixel.y());
				jdbc.update("insert into edraw_pixel_history (x,y,chunk_x,chunk_y,color_rgb,color_hex,old_color_hex,"
					+ "user_id,origin,booster_id,changed_at) values (?,?,?,?,?,'#FFFFFF',?,null,'UNDO',null,?)",
					pixel.x(), pixel.y(), cx, cy, 0xFFFFFF, pixel.paintedColorHex(), nowTs);
			}
			else {
				int prevRgb = pixel.prevColorRgb() == null ? rgbOf(pixel.prevColorHex()) : pixel.prevColorRgb();
				String prevOrigin = pixel.prevOrigin() == null ? "CANVAS" : pixel.prevOrigin();
				Timestamp prevChanged = pixel.prevChangedAt() == null ? nowTs : pixel.prevChangedAt();
				jdbc.update("update edraw_pixels set color_rgb=?,color_hex=?,chunk_x=?,chunk_y=?,user_id=?,origin=?,"
					+ "changed_at=? where x=? and y=?", prevRgb, pixel.prevColorHex(), cx, cy,
					pixel.prevUserId(), prevOrigin, prevChanged, pixel.x(), pixel.y());
				jdbc.update("insert into edraw_pixel_history (x,y,chunk_x,chunk_y,color_rgb,color_hex,old_color_hex,"
					+ "user_id,origin,booster_id,changed_at) values (?,?,?,?,?,?,?,?,'UNDO',null,?)",
					pixel.x(), pixel.y(), cx, cy, prevRgb, pixel.prevColorHex(), pixel.paintedColorHex(),
					pixel.prevUserId(), nowTs);
			}
		}
		int undone = jdbc.update("update edraw_paint_requests set undone_at=? where user_id=? and request_id=? "
			+ "and undone_at is null", nowTs, userId, request.requestId());
		if (undone == 0) {
			throw new ApiException(409, "EDRAW_UNDO_UNAVAILABLE", "Esta pintura não pode mais ser desfeita.");
		}
		int newAvailable = Math.min(ENERGY_MAX, settled.available() + request.hourlySpent());
		int newBooster = boosterPixels + request.boosterSpent();
		Instant nextRegen = newAvailable >= ENERGY_MAX ? now : settled.last();
		jdbc.update("update edraw_energy set available=?,booster_pixels=?,last_regen_at=?,updated_at=? where user_id=?",
			newAvailable, newBooster, Timestamp.from(nextRegen), nowTs, userId);
		audit.record(userId, "EDRAW_UNDO", request.requestId(),
			"{\"pixels\":" + pixels.size() + ",\"hourlySpent\":" + request.hourlySpent()
				+ ",\"boosterSpent\":" + request.boosterSpent() + "}");
		List<PixelView> restored = pixels.stream().map(p -> pixelView(p.x(), p.y())).toList();
		EnergyView energy = new EnergyView(newAvailable, newBooster, ENERGY_MAX,
			newAvailable >= ENERGY_MAX ? null : nextRegen.plus(ENERGY_INTERVAL));
		return new UndoResult(energy, restored);
	}

	private EnergyView refreshEnergyViewLocked(String userId, Map<String, Object> row, Instant now, Timestamp nowTs) {
		int available = ((Number) row.get("available")).intValue();
		int boosterPixels = ((Number) row.get("booster_pixels")).intValue();
		Instant last = ((Timestamp) row.get("last_regen_at")).toInstant();
		Energy updated = settleEnergy(available, last, now);
		jdbc.update("update edraw_energy set available=?,last_regen_at=?,updated_at=? where user_id=?",
			updated.available(), Timestamp.from(updated.last()), nowTs, userId);
		return new EnergyView(updated.available(), boosterPixels, ENERGY_MAX,
			updated.available() >= ENERGY_MAX ? null : updated.last().plus(ENERGY_INTERVAL));
	}

	private static String hashPixels(List<PixelInput> pixels) {
		try {
			StringBuilder canonical = new StringBuilder();
			for (PixelInput pixel : pixels) {
				canonical.append(pixel.x()).append(':').append(pixel.y()).append(':').append(pixel.colorHex())
					.append(';');
			}
			byte[] digest = MessageDigest.getInstance("SHA-256")
				.digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
			StringBuilder hex = new StringBuilder(digest.length * 2);
			for (byte b : digest) {
				hex.append(String.format("%02x", b));
			}
			return hex.toString();
		}
		catch (Exception failure) {
			throw new IllegalStateException(failure);
		}
	}

	private List<PixelView> pixelViews(List<PixelInput> pixels) {
		List<PixelView> result = new ArrayList<>();
		for (PixelInput input : pixels) {
			result.add(pixelView(input.x(), input.y()));
		}
		return result;
	}

	private PixelView pixelView(int x, int y) {
		List<PixelView> found = jdbc.query("select p.x,p.y,p.color_rgb,p.color_hex,p.user_id,u.username,p.origin,p.changed_at "
			+ "from edraw_pixels p left join users u on u.id=p.user_id where p.x=? and p.y=?",
			(rs, n) -> pixelView(rs), x, y);
		return found.isEmpty() ? new PixelView(x, y, 0xFFFFFF, DEFAULT_COLOR, null, null, "CANVAS", null)
			: found.get(0);
	}

	private static PixelView pixelView(ResultSet rs) throws SQLException {
		Timestamp ts = rs.getTimestamp("changed_at");
		return new PixelView(rs.getInt("x"), rs.getInt("y"), rs.getInt("color_rgb"), rs.getString("color_hex"),
			rs.getString("user_id"), rs.getString("username"), rs.getString("origin"),
			ts == null ? null : ts.toInstant());
	}

	@Transactional(readOnly = true)
	public List<ChunkView> chunks(List<int[]> requested) {
		if (requested == null || requested.isEmpty()) {
			throw new ApiException(400, "EDRAW_INVALID_CHUNKS", "Informe ao menos um chunk.");
		}
		if (requested.size() > MAX_BATCH) {
			throw new ApiException(400, "EDRAW_TOO_MANY_CHUNKS", "Máximo de 64 chunks por requisição.");
		}
		Set<Long> seen = new LinkedHashSet<>();
		List<ChunkView> result = new ArrayList<>();
		for (int[] coord : requested) {
			int cx = coord[0];
			int cy = coord[1];
			if (cx < 0 || cx >= CHUNK_COLS || cy < 0 || cy >= CHUNK_ROWS) {
				throw new ApiException(400, "EDRAW_INVALID_CHUNKS", "Chunk fora do canvas.");
			}
			if (!seen.add((((long) cy) << 32) | (cx & 0xffffffffL))) {
				continue;
			}
			List<PixelView> pixels = jdbc.query("select p.x,p.y,p.color_rgb,p.color_hex,p.user_id,u.username,p.origin,p.changed_at "
				+ "from edraw_pixels p left join users u on u.id=p.user_id "
				+ "where p.chunk_x=? and p.chunk_y=? order by p.y,p.x", (rs, n) -> pixelView(rs), cx, cy);
			result.add(new ChunkView(cx, cy, CHUNK_SIZE, pixels));
		}
		return result;
	}

	@Transactional(readOnly = true)
	public PixelInfo pixelInfo(int x, int y) {
		validateCoordinate(x, y);
		PixelView current = pixelView(x, y);
		List<HistoryEntry> history = jdbc.query("select h.id,h.x,h.y,h.color_rgb,h.color_hex,h.old_color_hex,h.user_id,u.username,h.origin,h.changed_at "
			+ "from edraw_pixel_history h left join users u on u.id=h.user_id where h.x=? and h.y=? "
			+ "order by h.changed_at desc,h.id desc limit 30", (rs, n) -> historyEntry(rs), x, y);
		return new PixelInfo(x, y, current.colorRgb(), current.colorHex(), current.userId(), current.username(),
			current.origin(), current.changedAt(), current.changedAt() != null, history);
	}

	private static HistoryEntry historyEntry(ResultSet rs) throws SQLException {
		return new HistoryEntry(rs.getLong("id"), rs.getInt("x"), rs.getInt("y"), rs.getInt("color_rgb"),
			rs.getString("color_hex"), rs.getString("old_color_hex"), rs.getString("user_id"),
			rs.getString("username"), rs.getString("origin"), rs.getTimestamp("changed_at").toInstant());
	}

	@Transactional(readOnly = true)
	public List<HistoryEntry> recentHistory(int limit) {
		int size = Math.max(1, Math.min(limit, 200));
		return jdbc.query("select h.id,h.x,h.y,h.color_rgb,h.color_hex,h.old_color_hex,h.user_id,u.username,h.origin,h.changed_at "
			+ "from edraw_pixel_history h left join users u on u.id=h.user_id "
			+ "order by h.changed_at desc,h.id desc limit ?", (rs, n) -> historyEntry(rs), size);
	}

	@Transactional(readOnly = true)
	public List<TimelinePoint> timeline(int days) {
		int window = Math.max(1, Math.min(days, 90));
		Instant since = clock.instant().minus(Duration.ofDays(window));
		List<Map<String, Object>> rows = jdbc.queryForList(
			"select changed_at,user_id from edraw_pixel_history where changed_at>=? order by changed_at desc limit 20000",
			Timestamp.from(since));
		Map<LocalDate, Set<String>> contributors = new HashMap<>();
		Map<LocalDate, Integer> counts = new HashMap<>();
		for (Map<String, Object> row : rows) {
			Instant at = ((Timestamp) row.get("changed_at")).toInstant();
			LocalDate day = LocalDate.ofInstant(at, BR);
			counts.merge(day, 1, Integer::sum);
			if (row.get("user_id") != null) {
				contributors.computeIfAbsent(day, ignored -> new HashSet<>()).add(String.valueOf(row.get("user_id")));
			}
		}
		return counts.entrySet().stream()
			.sorted(Map.Entry.<LocalDate, Integer>comparingByKey(Comparator.reverseOrder()))
			.map(e -> new TimelinePoint(e.getKey(), e.getValue(), contributors.getOrDefault(e.getKey(), Set.of()).size()))
			.toList();
	}

	@Transactional(readOnly = true)
	public List<RankingEntry> ranking(int limit) {
		return rankingUpTo(limit, 100);
	}

	private List<RankingEntry> rankingUpTo(int limit, int cap) {
		int size = Math.max(1, Math.min(limit, cap));
		List<Map<String, Object>> rows = jdbc.queryForList(
			"select h.user_id,u.username,u.name,count(*) painted,count(distinct h.color_hex) colors,"
				+ "count(distinct concat(h.chunk_x,':',h.chunk_y)) chunks "
				+ "from edraw_pixel_history h join users u on u.id=h.user_id "
				+ "where h.origin='USER' and h.user_id is not null "
				+ "group by h.user_id,u.username,u.name order by painted desc,u.username asc limit ?", size);
		Map<String, Long> kept = new HashMap<>();
		for (Map<String, Object> row : jdbc.queryForList(
			"select user_id,count(*) kept from edraw_pixels where origin='USER' and user_id is not null group by user_id")) {
			kept.put(String.valueOf(row.get("user_id")), ((Number) row.get("kept")).longValue());
		}
		List<RankingEntry> result = new ArrayList<>();
		int rank = 1;
		for (Map<String, Object> row : rows) {
			String id = String.valueOf(row.get("user_id"));
			result.add(new RankingEntry(rank++, id, String.valueOf(row.get("username")),
				String.valueOf(row.get("name")), ((Number) row.get("painted")).longValue(),
				kept.getOrDefault(id, 0L), ((Number) row.get("colors")).longValue(),
				((Number) row.get("chunks")).intValue()));
		}
		return result;
	}

	private static final Map<String, String> ACHIEVEMENT_LABELS = Map.of(
		"FIRST_PIXEL", "Primeiro pixel",
		"PIXEL_10", "10 pixels pintados",
		"PIXEL_100", "100 pixels pintados",
		"PIXEL_1000", "1000 pixels pintados",
		"COLORS_5", "5 cores diferentes",
		"EXPLORER_3", "3 regiões exploradas",
		"COLLABORATOR", "Colaborou em evento comunitário");

	private List<String> awardAchievements(String userId, Timestamp now) {
		long painted = countLong("select count(*) from edraw_pixel_history where user_id=? and origin='USER'", userId);
		long colors = countLong("select count(distinct color_hex) from edraw_pixel_history where user_id=? and origin='USER'", userId);
		long chunks = countLong("select count(distinct concat(chunk_x,':',chunk_y)) from edraw_pixel_history where user_id=? and origin='USER'", userId);
		long inEvents = countLong("select count(*) from edraw_pixel_history h join edraw_events e "
			+ "on h.changed_at between e.starts_at and e.ends_at "
			+ "where h.user_id=? and h.origin='USER' and (e.region_x is null or (h.x between e.region_x and e.region_x+e.region_w-1 and h.y between e.region_y and e.region_y+e.region_h-1))",
			userId);
		List<String> codes = new ArrayList<>();
		if (painted >= 1) codes.add("FIRST_PIXEL");
		if (painted >= 10) codes.add("PIXEL_10");
		if (painted >= 100) codes.add("PIXEL_100");
		if (painted >= 1000) codes.add("PIXEL_1000");
		if (colors >= 5) codes.add("COLORS_5");
		if (chunks >= 3) codes.add("EXPLORER_3");
		if (inEvents >= 1) codes.add("COLLABORATOR");
		List<String> unlocked = new ArrayList<>();
		for (String code : codes) {
			int inserted = jdbc.update("insert into edraw_achievements (user_id,code,unlocked_at) values (?,?,?) "
				+ "on duplicate key update user_id=user_id", userId, code, now);
			if (inserted > 0) {
				unlocked.add(code);
			}
		}
		return unlocked;
	}

	private long countLong(String sql, Object... args) {
		Long value = jdbc.queryForObject(sql, Long.class, args);
		return value == null ? 0L : value;
	}

	@Transactional(readOnly = true)
	public UserStats stats(String userId) {
		List<Map<String, Object>> users = jdbc.queryForList("select username,name from users where id=?", userId);
		String username = users.isEmpty() ? null : String.valueOf(users.get(0).get("username"));
		String name = users.isEmpty() ? null : String.valueOf(users.get(0).get("name"));
		long painted = countLong("select count(*) from edraw_pixel_history where user_id=? and origin='USER'", userId);
		long kept = countLong("select count(*) from edraw_pixels where user_id=? and origin='USER'", userId);
		long colors = countLong("select count(distinct color_hex) from edraw_pixel_history where user_id=? and origin='USER'", userId);
		long chunks = countLong("select count(distinct concat(chunk_x,':',chunk_y)) from edraw_pixel_history where user_id=? and origin='USER'", userId);
		int rank = 1;
		for (RankingEntry entry : rankingUpTo(100_000, 100_000)) {
			if (entry.userId().equals(userId)) {
				rank = entry.rank();
				break;
			}
		}
		List<AchievementView> achievements = jdbc.query(
			"select code,unlocked_at from edraw_achievements where user_id=? order by unlocked_at,code",
			(rs, n) -> new AchievementView(rs.getString("code"), ACHIEVEMENT_LABELS.getOrDefault(rs.getString("code"), rs.getString("code")),
				rs.getTimestamp("unlocked_at").toInstant()), userId);
		return new UserStats(userId, username, name, new EnergyView(0, 0, ENERGY_MAX, null), painted, kept, colors,
			(int) chunks, rank, achievements);
	}

	@Transactional
	public UserStats statsWithEnergy(String userId) {
		EnergyView energy = refreshEnergy(userId);
		UserStats base = stats(userId);
		return new UserStats(base.userId(), base.username(), base.name(), energy, base.pixelsPainted(),
			base.pixelsKept(), base.colors(), base.chunks(), base.rank(), base.achievements());
	}

	@Transactional(readOnly = true)
	public UserStats publicStats(String userId) {
		UserStats base = stats(userId);
		return new UserStats(base.userId(), base.username(), base.name(), null, base.pixelsPainted(),
			base.pixelsKept(), base.colors(), base.chunks(), base.rank(), base.achievements());
	}

	@Transactional
	public List<EventView> events() {
		ensureDefaultEvent();
		Instant now = clock.instant();
		return jdbc.query("select * from edraw_events order by starts_at desc", (rs, n) -> eventView(rs, now));
	}

	private void ensureDefaultEvent() {
		Integer count = jdbc.queryForObject("select count(*) from edraw_events", Integer.class);
		if (count != null && count > 0) {
			return;
		}
		Instant now = clock.instant();
		jdbc.update("insert into edraw_events (id,title,description,target_pixels,region_x,region_y,region_w,region_h,starts_at,ends_at,created_by,created_at) "
			+ "values (?,?,?,?,?,?,?,?,?,?,?,?) on duplicate key update id=id",
			"evt_mosaico_comunidade", "Mosaico da comunidade",
			"Objetivo coletivo: pintar 5.000 pixels juntos no Édraw.",
			5000, null, null, null, null, Timestamp.from(now.minus(Duration.ofDays(7))),
			Timestamp.from(now.plus(Duration.ofDays(30))), "system", Timestamp.from(now));
	}

	private EventView eventView(ResultSet rs, Instant now) throws SQLException {
		String id = rs.getString("id");
		Integer rx = (Integer) rs.getObject("region_x");
		Integer ry = (Integer) rs.getObject("region_y");
		Integer rw = (Integer) rs.getObject("region_w");
		Integer rh = (Integer) rs.getObject("region_h");
		Instant starts = rs.getTimestamp("starts_at").toInstant();
		Instant ends = rs.getTimestamp("ends_at").toInstant();
		String sql = "select count(*) total,count(distinct user_id) contributors from edraw_pixel_history "
			+ "where origin='USER' and changed_at between ? and ?"
			+ (rx == null ? "" : " and x between ? and ? and y between ? and ?");
		Object[] args = rx == null
			? new Object[] { Timestamp.from(starts), Timestamp.from(ends) }
			: new Object[] { Timestamp.from(starts), Timestamp.from(ends), rx, rx + rw - 1, ry, ry + rh - 1 };
		Map<String, Object> progress = jdbc.queryForMap(sql, args);
		String state = now.isBefore(starts) ? "UPCOMING" : now.isAfter(ends) ? "ENDED" : "ACTIVE";
		return new EventView(id, rs.getString("title"), rs.getString("description"), rs.getInt("target_pixels"),
			rx, ry, rw, rh, starts, ends, state, ((Number) progress.get("total")).longValue(),
			((Number) progress.get("contributors")).intValue());
	}

	@Transactional
	public EventView createEvent(String adminId, String title, String description, int targetPixels, Integer x,
			Integer y, Integer w, Integer h, Instant startsAt, Instant endsAt) {
		if (!StringUtils.hasText(title) || title.trim().length() > 160) {
			throw new ApiException(400, "EDRAW_EVENT_INVALID", "Informe um título de até 160 caracteres.");
		}
		if (targetPixels < 1 || startsAt == null || endsAt == null || !endsAt.isAfter(startsAt)) {
			throw new ApiException(400, "EDRAW_EVENT_INVALID", "Evento com objetivo ou datas inválidas.");
		}
		if (x != null && (x < 0 || y == null || y < 0 || w == null || h == null || w < 1 || h < 1
				|| x + w > WIDTH || y + h > HEIGHT)) {
			throw new ApiException(400, "EDRAW_EVENT_INVALID", "Região do evento fora do canvas.");
		}
		String id = "evt_" + UUID.randomUUID().toString().replace("-", "");
		Instant now = clock.instant();
		jdbc.update("insert into edraw_events (id,title,description,target_pixels,region_x,region_y,region_w,region_h,starts_at,ends_at,created_by,created_at) "
			+ "values (?,?,?,?,?,?,?,?,?,?,?,?)", id, title.trim(),
			description == null ? "" : description.trim(), targetPixels, x, y, w, h, Timestamp.from(startsAt),
			Timestamp.from(endsAt), adminId, Timestamp.from(now));
		audit.record(adminId, "EDRAW_EVENT_CREATED", id, "{\"title\":\"" + title.trim().replace("\"", "\\\"") + "\"}");
		return jdbc.query("select * from edraw_events where id=?", (rs, n) -> eventView(rs, now), id).get(0);
	}

	@Transactional(readOnly = true)
	public GalleryView gallery() {
		List<HighlightView> highlights = jdbc.query(
			"select * from edraw_highlights order by created_at desc limit 30", (rs, n) -> new HighlightView(
				rs.getString("id"), rs.getString("title"), rs.getString("description"), rs.getInt("region_x"),
				rs.getInt("region_y"), rs.getInt("region_w"), rs.getInt("region_h"), rs.getString("created_by"),
				rs.getTimestamp("created_at").toInstant()));
		List<RegionView> top = jdbc.query(
			"select chunk_x,chunk_y,count(*) pixels,count(distinct user_id) authors from edraw_pixels "
				+ "where origin='USER' group by chunk_x,chunk_y order by authors desc,pixels desc limit 12",
			(rs, n) -> {
				int cx = rs.getInt("chunk_x");
				int cy = rs.getInt("chunk_y");
				int x = cx * CHUNK_SIZE;
				int y = cy * CHUNK_SIZE;
				return new RegionView(cx, cy, x, y, Math.min(CHUNK_SIZE, WIDTH - x),
					Math.min(CHUNK_SIZE, HEIGHT - y), rs.getLong("pixels"), rs.getLong("authors"));
			});
		return new GalleryView(highlights, top);
	}

	@Transactional
	public HighlightView createHighlight(String adminId, String title, String description, int x, int y, int w,
			int h) {
		if (!StringUtils.hasText(title) || x < 0 || y < 0 || w < 1 || h < 1 || x + w > WIDTH || y + h > HEIGHT) {
			throw new ApiException(400, "EDRAW_HIGHLIGHT_INVALID", "Destaque com título ou região inválidos.");
		}
		String id = "hl_" + UUID.randomUUID().toString().replace("-", "");
		Instant now = clock.instant();
		jdbc.update("insert into edraw_highlights (id,title,description,region_x,region_y,region_w,region_h,created_by,created_at) "
			+ "values (?,?,?,?,?,?,?,?,?)", id, title.trim(), description == null ? "" : description.trim(), x, y, w, h,
			adminId, Timestamp.from(now));
		audit.record(adminId, "EDRAW_HIGHLIGHT_CREATED", id, "{\"title\":\"" + title.trim().replace("\"", "\\\"") + "\"}");
		return new HighlightView(id, title.trim(), description == null ? "" : description.trim(), x, y, w, h,
			adminId, now);
	}

	public boolean isInsideCanvas(int x, int y) {
		return x >= 0 && x < WIDTH && y >= 0 && y < HEIGHT;
	}

	public String currentUsername(String userId) {
		return usernameOf(userId);
	}
}

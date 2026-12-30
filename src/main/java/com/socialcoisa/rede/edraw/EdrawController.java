package com.socialcoisa.rede.edraw;

import java.util.ArrayList;
import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.edraw.EdrawBoosterService.BoosterView;
import com.socialcoisa.rede.edraw.EdrawBoosterService.SupportTicketResult;
import com.socialcoisa.rede.edraw.EdrawCanvasService.ChunkView;
import com.socialcoisa.rede.edraw.EdrawCanvasService.EventView;
import com.socialcoisa.rede.edraw.EdrawCanvasService.GalleryView;
import com.socialcoisa.rede.edraw.EdrawCanvasService.HistoryEntry;
import com.socialcoisa.rede.edraw.EdrawCanvasService.PaintResult;
import com.socialcoisa.rede.edraw.EdrawCanvasService.PixelInfo;
import com.socialcoisa.rede.edraw.EdrawCanvasService.RankingEntry;
import com.socialcoisa.rede.edraw.EdrawCanvasService.StateView;
import com.socialcoisa.rede.edraw.EdrawCanvasService.TimelinePoint;
import com.socialcoisa.rede.edraw.EdrawCanvasService.UndoResult;
import com.socialcoisa.rede.edraw.EdrawCanvasService.UserStats;
import com.socialcoisa.rede.profile.application.port.out.UserProfileRepository;
import com.socialcoisa.rede.profile.domain.UserProfile;
import com.socialcoisa.rede.shared.web.ApiException;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;

/** API pública e autenticada do Édraw. */
@RestController
@RequestMapping("/edraw")
public class EdrawController {

	private final EdrawCanvasService canvas;
	private final EdrawBoosterService boosters;
	private final CurrentUserResolver users;
	private final UserProfileRepository profiles;

	public EdrawController(EdrawCanvasService canvas, EdrawBoosterService boosters, CurrentUserResolver users,
			UserProfileRepository profiles) {
		this.canvas = canvas;
		this.boosters = boosters;
		this.users = users;
		this.profiles = profiles;
	}

	@GetMapping("/state")
	public StateView state() {
		return canvas.state();
	}

	@GetMapping("/chunks")
	public List<ChunkView> chunks(@RequestParam(required = false) String chunks,
			@RequestParam(required = false) Integer cx, @RequestParam(required = false) Integer cy) {
		List<int[]> parsed = new ArrayList<>();
		if (chunks != null && !chunks.isBlank()) {
			for (String raw : chunks.split("[;|]")) {
				String item = raw.trim();
				if (item.isEmpty()) {
					continue;
				}
				String[] parts = item.split(",");
				if (parts.length != 2) {
					throw new ApiException(400, "EDRAW_INVALID_CHUNKS", "Use chunks=cx,cy;cx,cy.");
				}
				try {
					parsed.add(new int[] { Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim()) });
				}
				catch (NumberFormatException failure) {
					throw new ApiException(400, "EDRAW_INVALID_CHUNKS", "Coordenada de chunk inválida.");
				}
			}
		}
		else if (cx != null && cy != null) {
			parsed.add(new int[] { cx, cy });
		}
		return canvas.chunks(parsed);
	}

	@GetMapping("/pixels/{x}/{y}")
	public PixelInfo pixel(@PathVariable int x, @PathVariable int y) {
		return canvas.pixelInfo(x, y);
	}

	@GetMapping("/history")
	public List<HistoryEntry> history(@RequestParam(defaultValue = "50") int limit) {
		return canvas.recentHistory(limit);
	}

	@GetMapping("/timeline")
	public List<TimelinePoint> timeline(@RequestParam(defaultValue = "30") int days) {
		return canvas.timeline(days);
	}

	@GetMapping("/ranking")
	public List<RankingEntry> ranking(@RequestParam(defaultValue = "50") int limit) {
		return canvas.ranking(limit);
	}

	@GetMapping("/gallery")
	public GalleryView gallery() {
		return canvas.gallery();
	}

	@GetMapping("/events")
	public List<EventView> events() {
		return canvas.events();
	}

	@GetMapping("/users/{username}/stats")
	public UserStats publicStats(@PathVariable String username) {
		UserProfile profile = profiles.findByUsername(username == null ? "" : username.trim())
			.or(() -> profiles.findByUsername(username == null ? "" : username.trim().toLowerCase(java.util.Locale.ROOT)))
			.orElseThrow(() -> new ApiException(404, "USER_NOT_FOUND", "Usuário não encontrado."));
		return canvas.publicStats(profile.id());
	}

	@GetMapping("/energy")
	public EdrawCanvasService.EnergyView energy(
			@RequestHeader(value = "X-Session-Token", required = false) String token) {
		CurrentUser user = users.resolve(token);
		return canvas.energy(user.id().value());
	}

	@GetMapping("/me/stats")
	public UserStats myStats(@RequestHeader(value = "X-Session-Token", required = false) String token) {
		CurrentUser user = users.resolve(token);
		return canvas.statsWithEnergy(user.id().value());
	}

	@PostMapping("/paint")
	public PaintResult paint(@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody PaintRequest request) {
		CurrentUser user = users.resolve(token);
		if (request == null) {
			throw new ApiException(400, "EDRAW_INVALID_PIXELS", "Envie os pixels para pintar.");
		}
		return canvas.paint(user.id().value(), request.requestId(), request.pixels());
	}

	/** Desfaz a última pintura da conta feita nos últimos 5 minutos e devolve a energia gasta. */
	@PostMapping("/undo")
	public UndoResult undo(@RequestHeader(value = "X-Session-Token", required = false) String token) {
		CurrentUser user = users.resolve(token);
		return canvas.undoLastPaint(user.id().value());
	}

	@PostMapping("/boosters")
	public BoosterView createBooster(@RequestHeader(value = "X-Session-Token", required = false) String token) {
		CurrentUser user = users.resolve(token);
		return boosters.create(user.id().value());
	}

	@GetMapping("/boosters/quote")
	public EdrawBoosterService.SparkQuote quoteBooster(@RequestParam(defaultValue = "2500") int pixels) {
		return boosters.quoteSparks(pixels);
	}

	@PostMapping("/boosters/sparks")
	public BoosterView buyBoosterWithSparks(
			@RequestHeader(value = "X-Session-Token", required = false) String token,
			@RequestBody SparkBoosterRequest request) {
		CurrentUser user = users.resolve(token);
		if (request == null) {
			throw new ApiException(400, "EDRAW_PIXELS_REQUIRED", "Informe a quantidade de pixels.");
		}
		return boosters.buyWithSparks(user.id().value(), request.pixels(), request.amountMf(), request.requestId());
	}

	@GetMapping("/boosters/mine")
	public List<BoosterView> myBoosters(@RequestHeader(value = "X-Session-Token", required = false) String token) {
		CurrentUser user = users.resolve(token);
		return boosters.mine(user.id().value());
	}

	@PostMapping("/boosters/{id}/support")
	public SupportTicketResult openBoosterSupport(
			@RequestHeader(value = "X-Session-Token", required = false) String token, @PathVariable String id,
			@RequestBody SupportRequest request) {
		CurrentUser user = users.resolve(token);
		return boosters.openSupportTicket(user.id().value(), id, request == null ? null : request.proof(),
			request == null ? null : request.imageUrl());
	}

	public record PaintRequest(String requestId, List<EdrawCanvasService.PixelInput> pixels) {}

	public record SupportRequest(String proof, String imageUrl) {}

	public record SparkBoosterRequest(Integer pixels, Long amountMf, String requestId) {}
}

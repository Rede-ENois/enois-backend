package com.socialcoisa.rede.feed.adapters.in.web;

import java.time.Instant;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * "Voce esta em dia": the front calls this after the person scrolled past the newest posts. The marker
 * only moves forward and never into the future, so a stale tab or a skewed device clock cannot hide
 * posts that have not been seen yet.
 */
@RestController
class FeedSeenController {

	private final ConsultaFeedHttp feed;

	FeedSeenController(ConsultaFeedHttp feed) {
		this.feed = feed;
	}

	record SeenRequest(Instant seenUntil) {
	}

	@PostMapping("/feed/seen")
	ResponseEntity<Void> seen(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@RequestBody(required = false) SeenRequest request) {
		feed.marcarVisto(sessionToken, request == null ? null : request.seenUntil());
		return ResponseEntity.noContent().build();
	}
}

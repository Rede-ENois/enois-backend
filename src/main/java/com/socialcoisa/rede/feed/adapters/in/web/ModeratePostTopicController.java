package com.socialcoisa.rede.feed.adapters.in.web;

import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.socialcoisa.rede.feed.application.port.in.ModeratePostTopicUseCase;
import com.socialcoisa.rede.shared.web.CurrentUser;
import com.socialcoisa.rede.shared.web.CurrentUserResolver;
import com.socialcoisa.rede.shared.web.ModeratorGuard;

/** Endpoint de moderação para corrigir o assunto de uma publicação avulsa. */
@RestController
class ModeratePostTopicController {

	private final ModeratePostTopicUseCase topics;
	private final CurrentUserResolver currentUserResolver;
	private final ModeratorGuard moderatorGuard;

	ModeratePostTopicController(ModeratePostTopicUseCase topics, CurrentUserResolver currentUserResolver,
			ModeratorGuard moderatorGuard) {
		this.topics = topics;
		this.currentUserResolver = currentUserResolver;
		this.moderatorGuard = moderatorGuard;
	}

	@PatchMapping("/moderation/posts/{postId}/topic")
	TopicResponse change(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
			@PathVariable String postId, @RequestBody(required = false) ChangeTopicRequest request) {
		CurrentUser user = currentUserResolver.resolve(sessionToken);
		moderatorGuard.requireModerator(user);
		var result = topics.changeTopic(new ModeratePostTopicUseCase.Command(postId,
			request == null ? null : request.topic(), user.id().value()));
		return new TopicResponse(result.postId(), result.topic());
	}

	record ChangeTopicRequest(String topic) {
	}

	record TopicResponse(String postId, String topic) {
	}
}

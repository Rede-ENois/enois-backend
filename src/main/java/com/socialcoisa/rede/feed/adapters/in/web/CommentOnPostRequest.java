package com.socialcoisa.rede.feed.adapters.in.web;

import java.util.List;

public record CommentOnPostRequest(String parentCommentId, String content, List<String> mediaIds,
		List<String> mentionedUserIds, Boolean mediaSpoiler,
		/** Campo-armadilha do {@code HoneypotGuard}: humano não preenche; o interceptor trata. */
		String website) {
}

package com.socialcoisa.rede.feed.application;

import java.time.Instant;
import java.util.Optional;

import com.socialcoisa.rede.feed.domain.ProfileTab;
import com.socialcoisa.rede.feed.domain.UserId;

/**
 * `primeiraPagina` = o chamador nao mandou cursor: e so nela que o post fixado vai pro topo do
 * perfil (#1139 do app) — nas seguintes ele se repetiria e bagunçaria o cursor.
 */
public record GetProfilePostsQuery(UserId viewerId, String username, Optional<Instant> before, int limit, ProfileTab tab,
		boolean primeiraPagina) {
}

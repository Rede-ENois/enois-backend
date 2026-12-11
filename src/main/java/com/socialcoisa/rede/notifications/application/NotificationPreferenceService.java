package com.socialcoisa.rede.notifications.application;

import java.time.Clock;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.socialcoisa.rede.notifications.application.port.out.NotificationPreferenceRepository;
import com.socialcoisa.rede.notifications.domain.NotificationPreferences;

/** Push categories, weekly digest, the opt-in notices and the reaction/comment silence (GET/PUT /me/notification-preferences). */
@Service
public class NotificationPreferenceService {

	private final NotificationPreferenceRepository repository;
	private final Clock clock;

	public NotificationPreferenceService(NotificationPreferenceRepository repository, Clock clock) {
		this.repository = repository;
		this.clock = clock;
	}

	public NotificationPreferences of(String userId) {
		return repository.find(userId).orElse(NotificationPreferences.DEFAULTS);
	}

	@Transactional
	public NotificationPreferences update(String userId, Boolean weeklyDigest, Boolean pushSocial,
			Boolean pushMessages, Boolean pushGroups, Boolean pushJobs, Boolean pushSystem, Boolean communityProjects,
			Boolean muteReactions, Boolean mutePostComments, Boolean favoriteCommunityPosts) {
		repository.lockForUpdate(userId);
		NotificationPreferences updated = of(userId).with(weeklyDigest, pushSocial, pushMessages, pushGroups,
			pushJobs, pushSystem, communityProjects, muteReactions, mutePostComments, favoriteCommunityPosts,
			clock.instant());
		repository.save(userId, updated);
		return updated;
	}

	public boolean allowsPush(String userId, String kind) {
		return of(userId).allowsPush(kind);
	}

	/** O aviso nem nasce: vale para a caixa e para o push. */
	public boolean silences(String userId, String kind) {
		return of(userId).silences(kind);
	}
}

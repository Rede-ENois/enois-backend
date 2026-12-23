package com.socialcoisa.rede.profile.adapters.out.persistence;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.hibernate.annotations.BatchSize;

import com.socialcoisa.rede.profile.domain.UserProfile;
import com.socialcoisa.rede.shared.geo.CityState;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;

@Entity
@Table(name = "users", indexes = @Index(name = "idx_users_name", columnList = "name"))
public class UserProfileJpaEntity {

	@Id
	private String id;

	/** O id da conta (chave da linha); usado por quem lê em lote, como o RBU. */
	public String id() {
		return id;
	}

	@Column(nullable = false, unique = true, length = 80)
	private String username;

	@Column(nullable = false, length = 160)
	private String name;

	@Column(length = 180)
	private String headline;

	@Column(name = "avatar_frame", length = 40)
	private String avatarFrame;

	@Column(name = "name_font", length = 32)
	private String nameFont;

	@Column(name = "name_theme", length = 24)
	private String nameTheme;

	@Column(name = "name_color", length = 7)
	private String nameColor;

	@Column(name = "contributor_tag_color", length = 7)
	private String contributorTagColor;

	@Column(name = "card_theme", length = 64)
	private String cardTheme;

	@Column(name = "nameplate", length = 64)
	private String nameplate;

	@Column(name = "banner_item", length = 64)
	private String bannerItem;

	@Column(name = "profile_effect", length = 64)
	private String profileEffect;

	/** O que o look vestido tirou de cada espaço; lido ao desequipar (ver UserProfile). */
	@Column(name = "look_banner_item", length = 128)
	private String lookBannerItem;

	@Column(name = "look_banner_html", columnDefinition = "longtext")
	private String lookBannerHtml;

	@Column(name = "look_card_theme", length = 64)
	private String lookCardTheme;

	@Column(name = "look_nameplate", length = 64)
	private String lookNameplate;

	@Column(name = "look_profile_effect", length = 64)
	private String lookProfileEffect;

	/** Aparência da vitrine (social + profissional) em JSON; null = padrão da plataforma. */
	@Column(name = "profile_appearance", columnDefinition = "longtext")
	private String profileAppearance;

	@Column(name = "garden_style", length = 64)
	private String gardenStyle;

	@Column(name = "status_text", length = 60)
	private String statusText;

	@Column(name = "status_icon", length = 32)
	private String statusIcon;

	@Column(nullable = false, unique = true)
	private String email;

	@Column(length = 160)
	private String company;

	@Column(length = 160)
	private String location;

	@Column(length = 80)
	private String city;

	@Column(length = 2)
	private String state;

	/** Cidade sem acento e minuscula (ver CityState.key). */
	@Column(name = "city_key", length = 80)
	private String cityKey;

	@Column(name = "show_city", nullable = false)
	private boolean showCity;

	@Column(length = 500)
	private String avatar;

	@Column(length = 500)
	private String banner;

	/** Emblema ao lado do nome (URL da midia, igual avatar e banner). */
	@Column(length = 500)
	private String badge;

	@Column(length = 1024)
	private String bio;

	/** Bio em HTML/CSS, ja sanitizada (ver SafeHtml). */
	@Column(name = "bio_html", columnDefinition = "longtext")
	private String bioHtml;

	/** Capa em HTML/CSS, ja sanitizada: ocupa o lugar da imagem da capa quando existe. */
	@Column(name = "banner_html", columnDefinition = "longtext")
	private String bannerHtml;

	@BatchSize(size = 32)
	@ElementCollection(fetch = FetchType.EAGER)
	@CollectionTable(name = "user_skills", joinColumns = @JoinColumn(name = "user_id"))
	@Column(name = "skill", nullable = false, length = 1600)
	private List<String> skills = new ArrayList<>();

	@BatchSize(size = 32)
	@ElementCollection(fetch = FetchType.EAGER)
	@CollectionTable(name = "user_goals", joinColumns = @JoinColumn(name = "user_id"))
	@Column(name = "goal", nullable = false, length = 1600)
	private List<String> goals = new ArrayList<>();

	@Column(length = 160)
	private String availability;

	@Column(length = 500)
	private String portfolio;

	@BatchSize(size = 32)
	@ElementCollection(fetch = FetchType.EAGER)
	@CollectionTable(name = "user_external_links", joinColumns = @JoinColumn(name = "user_id"))
	@Column(name = "external_link", nullable = false, length = 500)
	private List<String> externalLinks = new ArrayList<>();

	@Column(name = "open_to_work", nullable = false)
	private boolean openToWork;

	@Column(name = "is_mentor", nullable = false)
	private boolean mentor;

	/** Declaracao do perfil, nao papel administrativo (ver UserProfile#recruiter). */
	@Column(name = "is_recruiter", nullable = false)
	private boolean recruiter;

	@Column(nullable = false)
	private int reputation;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Column(name = "terms_accepted_at")
	private Instant termsAcceptedAt;

	@Column(name = "email_verified_at")
	private Instant emailVerifiedAt;

	@Column(name = "onboarding_completed_at")
	private Instant onboardingCompletedAt;

	@Column(name = "show_ranking", nullable = false)
	private boolean showRanking = true;

	/** Papel administrativo imutável (V170): não vem de e-mail/username mutáveis. */
	@Column(name = "is_admin", nullable = false)
	private boolean isAdmin;

	@Column(name = "totp_enabled_at")
	private Instant totpEnabledAt;

	@Column(name = "email_otp_enabled_at")
	private Instant emailOtpEnabledAt;

	@Column(name = "nickname", length = 60)
	private String nickname;

	/** Ate 5 URLs de emblema, uma por linha (URL nao tem quebra de linha). */
	@Column(name = "badges", columnDefinition = "text")
	private String badges;

	@Column(name = "social_name", length = 160)
	private String socialName;

	@Column(name = "pronouns", length = 60)
	private String pronouns;

	@Column(name = "aka", length = 60)
	private String aka;

	@Column(name = "resume_url", length = 500)
	private String resumeUrl;

	@Column(name = "resume_name", length = 200)
	private String resumeName;

	@Column(name = "federated_second_factor_at")
	private Instant federatedSecondFactorAt;

	/** ECA Digital: data de nascimento declarada (null = ainda nao regularizou). */
	@Column(name = "birth_date")
	private java.time.LocalDate birthDate;

	protected UserProfileJpaEntity() {
	}

	static UserProfileJpaEntity fromDomain(UserProfile profile) {
		UserProfileJpaEntity entity = new UserProfileJpaEntity();
		entity.id = profile.id();
		entity.username = profile.username();
		entity.name = profile.name();
		entity.headline = profile.headline();
		entity.avatarFrame = profile.avatarFrame();
		entity.nameTheme = profile.nameTheme();
		entity.nameFont = profile.nameFont();
		entity.nameColor = profile.nameColor();
		entity.contributorTagColor = profile.contributorTagColor();
		entity.cardTheme = profile.cardTheme();
		entity.nameplate = profile.nameplate();
		entity.bannerItem = profile.bannerItem();
		entity.profileEffect = profile.profileEffect();
		entity.lookBannerItem = profile.lookBannerItem();
		entity.lookBannerHtml = profile.lookBannerHtml();
		entity.lookCardTheme = profile.lookCardTheme();
		entity.lookNameplate = profile.lookNameplate();
		entity.lookProfileEffect = profile.lookProfileEffect();
		entity.profileAppearance = ProfileAppearanceJson.encode(profile.profileAppearance());
		entity.gardenStyle = profile.gardenStyle();
		entity.statusText = profile.statusText();
		entity.statusIcon = profile.statusIcon();
		entity.email = profile.email();
		entity.company = profile.company();
		entity.location = profile.location();
		if (profile.place() != null) {
			entity.city = profile.place().city();
			entity.state = profile.place().state();
			entity.cityKey = profile.place().cityKey();
		}
		entity.showCity = profile.showCity();
		entity.avatar = profile.avatar();
		entity.banner = profile.banner();
		entity.badge = profile.badge();
		entity.bio = profile.bio();
		entity.bioHtml = profile.bioHtml();
		entity.bannerHtml = profile.bannerHtml();
		entity.skills = new ArrayList<>(profile.skills());
		entity.goals = new ArrayList<>(profile.goals());
		entity.availability = profile.availability();
		entity.portfolio = profile.portfolio();
		entity.externalLinks = new ArrayList<>(profile.externalLinks());
		entity.openToWork = profile.openToWork();
		entity.mentor = profile.mentor();
		entity.recruiter = profile.recruiter();
		entity.isAdmin = profile.admin();
		entity.reputation = profile.reputation();
		entity.createdAt = profile.createdAt();
		entity.updatedAt = profile.updatedAt();
		entity.termsAcceptedAt = profile.termsAcceptedAt();
		entity.emailVerifiedAt = profile.emailVerifiedAt();
		entity.onboardingCompletedAt = profile.onboardingCompletedAt();
		entity.showRanking = profile.showRanking();
		entity.totpEnabledAt = profile.totpEnabledAt();
		entity.emailOtpEnabledAt = profile.emailOtpEnabledAt();
		entity.federatedSecondFactorAt = profile.federatedSecondFactorAt();
		entity.nickname = profile.nickname();
		entity.socialName = profile.socialName();
		entity.pronouns = profile.pronouns();
		entity.aka = profile.aka();
		entity.resumeUrl = profile.resumeUrl();
		entity.resumeName = profile.resumeName();
		entity.badges = String.join("\n", profile.badges());
		entity.birthDate = profile.birthDate();
		return entity;
	}

	public UserProfile toDomain() {
		UserProfile profile = UserProfile.restore(id, username, email, name, headline, company, location, avatar, banner,
			badge,
			bio, bioHtml, bannerHtml, skills, goals, availability, portfolio, externalLinks, openToWork, mentor,
			createdAt, updatedAt, showRanking);
		profile.setCounts(profile.connectionsCount(), profile.followersCount(), reputation);
		profile.acceptTerms(termsAcceptedAt);
		profile.completeOnboarding(onboardingCompletedAt);
		if (emailVerifiedAt != null) {
			profile.markEmailVerified(emailVerifiedAt);
		}
		if (totpEnabledAt != null) {
			profile.enableTotp(totpEnabledAt);
		}
		if (emailOtpEnabledAt != null) {
			profile.enableEmailOtp(emailOtpEnabledAt);
		}
		if (federatedSecondFactorAt != null) {
			profile.enableFederatedSecondFactor(federatedSecondFactorAt);
		}
		profile.hydrateAdmin(isAdmin);
		profile.hydrateRecruiter(recruiter);
		profile.hydrateIdentityDisplay(nickname, socialName, pronouns);
		profile.hydrateAka(aka);
		profile.hydrateBirthDate(birthDate);
		profile.hydrateResume(resumeUrl, resumeName);
		profile.hydrateAvatarFrame(avatarFrame);
		profile.hydrateNameStyle(nameTheme, nameFont, nameColor);
		profile.hydrateContributorTagColor(contributorTagColor);
		profile.hydrateProfileCosmetics(cardTheme, nameplate, bannerItem, profileEffect);
		profile.hydrateLookSlots(lookBannerItem, lookBannerHtml, lookCardTheme, lookNameplate, lookProfileEffect);
		profile.hydrateProfileAppearance(ProfileAppearanceJson.decode(profileAppearance));
		profile.hydrateGardenStyle(gardenStyle);
		profile.hydrateStatus(statusText, statusIcon);
		profile.hydratePlace(city == null || state == null ? null : new CityState(city, state, cityKey), showCity);
		profile.hydrateBadges(badges == null || badges.isBlank() ? List.of() : List.of(badges.split("\n")));
		return profile;
	}
}

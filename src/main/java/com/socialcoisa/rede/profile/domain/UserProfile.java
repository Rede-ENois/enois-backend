package com.socialcoisa.rede.profile.domain;

import java.time.Instant;
import java.util.List;

import com.socialcoisa.rede.shared.geo.CityState;

public class UserProfile {

	/** Teto de emblemas por perfil: uma regra só, usada por perfil, loja e histórico de kits. */
	public static final int MAX_BADGES = 5;

	private final String id;
	private String username;
	private String email;
	private String name;
	private String headline;

	/** Moldura de avatar equipada (loja de cosméticos); null = sem moldura. */
	private String avatarFrame;
	/** Estilo seguro do nome exibido; ids de fonte e cor hex, nunca CSS livre. */
	private String nameTheme;
	private String nameFont;
	private String nameColor;
	/** Cor da tag "Contribuinte" abaixo do nome (hex); so quem tem contribuicao verificada escolhe. */
	private String contributorTagColor;
	/** Itens da loja equipados no cartao do perfil (ids do catalogo); null = nada equipado. */
	private String cardTheme;
	private String nameplate;
	private String bannerItem;
	private String profileEffect;
	/**
	 * O que o look vestido tirou de cada espaço. Ao desequipar, o look devolve isso; a capa própria
	 * (foto ou HTML) vem guardada com o próprio conteúdo, em `lookBannerHtml`. Trocar o espaço pela
	 * loja depois de vestir descarta o guardado — a escolha nova não é apagada por um look que saiu.
	 */
	private String lookBannerItem;
	private String lookBannerHtml;
	private String lookCardTheme;
	private String lookNameplate;
	private String lookProfileEffect;
	/**
	 * Aparência da vitrine (perfil social e profissional, independentes). Nula enquanto a
	 * pessoa não escolheu nada — aí o perfil usa o padrão da plataforma.
	 */
	private ProfileAppearance profileAppearance;
	/** Garden style item (GARDEN catalog id); null = the default garden. */
	private String gardenStyle;
	/** Reputation garden, computed on read with the counts (never persisted); null when not computed. */
	private ReputationGarden garden;
	/** Recado curto do perfil (texto ja limpo) e o icone de emblema que o acompanha. */
	private String statusText;
	private String statusIcon;
	private String company;
	private String location;
	/** Cidade + UF estruturados (comunidades locais); separado do `location` livre, que continua. */
	private CityState place;
	/** Mostrar a cidade no perfil publico? Nasce false: lugar e dado pessoal, so aparece por opcao. */
	private boolean showCity;
	private String avatar;
	private String banner;
	/** Emblema (PNG pequeno) que aparece ao lado do nome; URL da midia, como avatar e banner. */
	private String badge;
	private String bio;
	/** Bio em HTML/CSS (ja sanitizada no servidor); quando presente, o perfil mostra ela no lugar do texto. */
	private String bioHtml;
	/** Capa em HTML/CSS (ja sanitizada); quando presente, o perfil mostra ela no lugar da imagem. */
	private String bannerHtml;
	/** Apelido: entra entre parenteses depois do nome, em tudo que exibe nome. */
	private String nickname;
	/** Nome social: substitui o nome de cadastro para todo mundo, quando existe. */
	private String socialName;
	/** Pronomes: aparecem so no perfil, como lembrete de como tratar a pessoa. */
	private String pronouns;
	/** Vulgo: como a pessoa e conhecida (etiqueta ao lado do nome, so no perfil). */
	private String aka;
	/** Curriculo em PDF: endereco no storage + nome do arquivo (so o dono ve). */
	private String resumeUrl;
	private String resumeName;
	/** Ate 5 emblemas; o primeiro e o que acompanha o nome por todo o app. */
	private List<String> badges = List.of();
	private List<String> skills;
	private List<String> goals;
	private String availability;
	private String portfolio;
	private List<String> externalLinks;
	private boolean openToWork;
	private boolean mentor;
	/** Declaracao do perfil: a pessoa recruta. Nao e papel administrativo — nao abre recurso de outro. */
	private boolean recruiter;
	/** Papel administrativo imutável: só muda por operação de banco, nunca por edição de perfil. */
	private boolean admin;
	private int connectionsCount;
	private int followersCount;
	private int reputation;
	/**
	 * Publicacoes do perfil social. Embalado: busca, ranking e lista de conexoes nao calculam, e
	 * um 0 ahi seria lido como "essa pessoa nunca postou".
	 */
	private Integer postsCount;
	private final Instant createdAt;
	private Instant updatedAt;
	private Instant termsAcceptedAt;
	private Instant emailVerifiedAt;
	/** Fim (concluido ou pulado) do onboarding da primeira entrada; null = ainda nao passou por ele. */
	private Instant onboardingCompletedAt;

	/** Mostrar a secao de ranking no perfil? Preferencia de quem LE (pedido via suporte, 19/10). */
	private boolean showRanking = true;
	private Instant totpEnabledAt;
	private Instant emailOtpEnabledAt;
	private Instant federatedSecondFactorAt;

	/**
	 * ECA Digital (Lei 15.211/2025): data de nascimento declarada. O backend calcula a idade e
	 * decide as protecoes; a data NUNCA sai em leitura publica (nem para o proprio dono a UI
	 * mostra sem pedir). Null = ainda nao regularizou (escritas bloqueadas com BIRTH_DATE_REQUIRED).
	 */
	private java.time.LocalDate birthDate;

	private UserProfile(String id, String username, String email, String name, String headline, String company,
			String location, String avatar, String banner, String badge, String bio, String bioHtml, String bannerHtml,
			List<String> skills, List<String> goals,
			String availability, String portfolio, List<String> externalLinks, boolean openToWork, boolean mentor,
			Instant createdAt, Instant updatedAt) {
		this.id = id;
		this.username = username;
		this.email = email;
		this.name = name;
		this.headline = headline;
		this.company = company;
		this.location = location;
		this.avatar = avatar;
		this.banner = banner;
		this.badge = badge;
		this.bio = bio;
		this.bioHtml = bioHtml;
		this.bannerHtml = bannerHtml;
		this.skills = List.copyOf(skills);
		this.goals = List.copyOf(goals);
		this.availability = availability;
		this.portfolio = portfolio;
		this.externalLinks = List.copyOf(externalLinks);
		this.openToWork = openToWork;
		this.mentor = mentor;
		this.createdAt = createdAt;
		this.updatedAt = updatedAt;
	}

	public static UserProfile create(String id, String username, String email, String name, String headline,
			Instant now) {
		return new UserProfile(id, username, email, name, headline, null, null, null, null, null, null, null, null,
			List.of(), List.of(), null, null, List.of(), false, false, now, now);
	}

	public static UserProfile restore(String id, String username, String email, String name, String headline,
			String company, String location, String avatar, String banner, String badge, String bio, String bioHtml, String bannerHtml,
			List<String> skills, List<String> goals, String availability, String portfolio, List<String> externalLinks,
			boolean openToWork, boolean mentor, Instant createdAt, Instant updatedAt, boolean showRanking) {
		UserProfile profile = new UserProfile(id, username, email, name, headline, company, location, avatar, banner,
			badge, bio, bioHtml, bannerHtml, skills, goals, availability, portfolio, externalLinks, openToWork, mentor,
			createdAt, updatedAt);
		profile.showRanking = showRanking;
		return profile;
	}

	/** Preferencia da CONTA: esconder a secao de ranking do proprio perfil (quem le decide). */
	public void setShowRanking(boolean showRanking, Instant now) {
		if (this.showRanking != showRanking) {
			this.showRanking = showRanking;
			this.updatedAt = now;
		}
	}

	public boolean showRanking() {
		return showRanking;
	}

	/** Hidrata cidade/UF e a preferencia de exibir (colunas da V217). */
	public void hydratePlace(CityState place, boolean showCity) {
		this.place = place;
		this.showCity = showCity;
	}

	/** Cidade/UF ja validados pelo servico; null limpa. */
	public void updatePlace(CityState place, Instant now) {
		this.place = place;
		this.updatedAt = now;
	}

	public void setShowCity(boolean showCity, Instant now) {
		this.showCity = showCity;
		this.updatedAt = now;
	}

	public CityState place() {
		return place;
	}

	public boolean showCity() {
		return showCity;
	}

	/** O lugar que terceiros podem ver: so quando a pessoa optou por mostrar. */
	public CityState publicPlace() {
		return showCity ? place : null;
	}

	public void update(String name, String headline, String company, String location, String avatar, String banner,
			String badge, String bio, List<String> skills, List<String> goals, String availability, String portfolio,
			List<String> externalLinks, Boolean openToWork, Boolean mentor, String username, String aka, Instant now) {
		this.name = keep(name, this.name);
		this.headline = keep(headline, this.headline);
		this.company = keep(company, this.company);
		this.location = keep(location, this.location);
		this.avatar = keep(avatar, this.avatar);
		String nextBanner = keep(banner, this.banner);
		if (!java.util.Objects.equals(nextBanner, this.banner)) {
			this.bannerItem = null;
			// Escolheu a capa por conta própria: o que o look guardou do espaço não volta mais.
			this.lookBannerItem = null;
			this.lookBannerHtml = null;
		}
		this.banner = nextBanner;
		this.badge = keep(badge, this.badge);
		this.bio = keep(bio, this.bio);
		this.aka = keep(aka, this.aka);
		this.skills = skills == null ? this.skills : List.copyOf(skills);
		this.goals = goals == null ? this.goals : List.copyOf(goals);
		this.availability = keep(availability, this.availability);
		this.portfolio = keep(portfolio, this.portfolio);
		this.externalLinks = externalLinks == null ? this.externalLinks : List.copyOf(externalLinks);
		this.openToWork = openToWork == null ? this.openToWork : openToWork;
		this.mentor = mentor == null ? this.mentor : mentor;
		this.username = keep(username, this.username);
		this.updatedAt = now;
	}

	/**
	 * Bio em HTML/CSS. Diferente dos outros campos, aqui `null` e uma intencao legitima: limpar o
	 * HTML e voltar para a bio de texto, entao nao ha o "manter o que ja estava" do `keep`.
	 */
	public void updateBioHtml(String sanitizedHtml, Instant now) {
		this.bioHtml = sanitizedHtml;
		this.updatedAt = now;
	}


	/** Instante em que o usuario aceitou os termos no cadastro (null para contas antigas). */
	public void acceptTerms(Instant at) {
		this.termsAcceptedAt = at;
	}

	public Instant termsAcceptedAt() {
		return termsAcceptedAt;
	}

	/** Marca o onboarding como concluido; a primeira marcacao vale (repetir nao muda o instante). */
	public void completeOnboarding(Instant at) {
		if (this.onboardingCompletedAt == null) {
			this.onboardingCompletedAt = at;
		}
	}

	public Instant onboardingCompletedAt() {
		return onboardingCompletedAt;
	}

	public boolean onboardingCompleted() {
		return onboardingCompletedAt != null;
	}

	/** Conta com e-mail confirmado (ou criada por um provedor que ja confirma o e-mail). */
	public boolean emailVerified() {
		return emailVerifiedAt != null;
	}

	public Instant emailVerifiedAt() {
		return emailVerifiedAt;
	}

	public void markEmailVerified(Instant at) {
		if (this.emailVerifiedAt == null) {
			this.emailVerifiedAt = at;
		}
	}

	/** Segundo fator ativo por aplicativo authenticator. */
	public boolean totpEnabled() {
		return totpEnabledAt != null;
	}

	public Instant totpEnabledAt() {
		return totpEnabledAt;
	}

	public void enableTotp(Instant at) {
		this.totpEnabledAt = at;
	}

	public void disableTotp() {
		this.totpEnabledAt = null;
	}

	/** Segundo fator ativo por codigo enviado no e-mail. */
	public boolean emailOtpEnabled() {
		return emailOtpEnabledAt != null;
	}

	public Instant emailOtpEnabledAt() {
		return emailOtpEnabledAt;
	}

	public void enableEmailOtp(Instant at) {
		this.emailOtpEnabledAt = at;
	}

	public void disableEmailOtp() {
		this.emailOtpEnabledAt = null;
	}

	/** Segundo fator coberto pelo provedor (Google/Apple): vale para a verificacao da conta. */
	public boolean federatedSecondFactor() {
		return federatedSecondFactorAt != null;
	}

	public Instant federatedSecondFactorAt() {
		return federatedSecondFactorAt;
	}

	public void enableFederatedSecondFactor(Instant at) {
		this.federatedSecondFactorAt = at;
	}

	public void disableFederatedSecondFactor() {
		this.federatedSecondFactorAt = null;
	}

	/**
	 * Metodos que NOS desafiamos no login (aplicativo ou codigo por e-mail). O segundo fator do
	 * provedor nao entra aqui: ele nao tem codigo nosso para conferir.
	 */
	public boolean challengeableTwoFactor() {
		return totpEnabled() || emailOtpEnabled();
	}

	/** A conta tem segundo fator garantido (por app, por e-mail ou pelo provedor)? */
	public boolean twoFactorEnabled() {
		return challengeableTwoFactor() || federatedSecondFactor();
	}

	/**
	 * Conta "verificada": confirmou o e-mail ou ligou um segundo fator. E o que multiplica a
	 * credibilidade — sem nenhum dos dois, a reputacao nao conta (regra pedida pelo produto).
	 */
	public boolean identityVerified() {
		return emailVerified() || twoFactorEnabled();
	}

	public void changeEmail(String email, Instant now) {
		this.email = email;
		this.updatedAt = now;
	}

	/** Username prefix an account receives when it is deleted (see {@link #anonymize}). */
	public static final String REMOVED_USERNAME_PREFIX = "removed-";

	/** Deleted account: the row stays for referential integrity, but it is nobody to list. */
	public boolean removed() {
		return username != null && username.startsWith(REMOVED_USERNAME_PREFIX);
	}

	/**
	 * Anonimiza os dados pessoais apos a exclusao da conta, preservando o id para integridade
	 * referencial do conteudo ja publicado.
	 */
	public void anonymize(String anonymizedEmail, String anonymizedUsername, Instant now) {
		this.email = anonymizedEmail;
		this.username = anonymizedUsername;
		this.name = "Usuario removido";
		this.headline = null;
		this.company = null;
		this.location = null;
		this.place = null;
		this.showCity = false;
		this.avatar = null;
		this.banner = null;
		this.bio = null;
		this.skills = List.of();
		this.goals = List.of();
		this.availability = null;
		this.portfolio = null;
		this.externalLinks = List.of();
		this.openToWork = false;
		this.mentor = false;
		this.recruiter = false;
		this.badges = List.of();
		this.nickname = null;
		this.socialName = null;
		this.pronouns = null;
		this.updatedAt = now;
	}

	private String keep(String value, String current) {
		return value == null ? current : value.trim();
	}

	private static String blankToNull(String value) {
		if (value == null) {
			return null;
		}
		String trimmed = value.trim();
		return trimmed.isEmpty() ? null : trimmed;
	}

	/** Nome que aparece para todo mundo: o social, quando existe; senao o de cadastro. */
	public String displayName() {
		return socialName != null && !socialName.isBlank() ? socialName : name;
	}

	/** Nome de exibicao com o apelido entre parenteses, quando existe. */
	public String displayWithNickname() {
		String base = displayName();
		return nickname == null || nickname.isBlank() ? base : base + " (" + nickname + ")";
	}

	/**
	 * Atualiza apelido, nome social e pronomes. Valor nulo ou vazio LIMPA o campo (e uma
	 * intencao: "nao quero mais apelido"), ao contrario do `keep` do perfil.
	 */
	public void updateIdentityDisplay(String nickname, String socialName, String pronouns, Instant now) {
		this.nickname = blankToNull(nickname);
		this.socialName = blankToNull(socialName);
		this.pronouns = blankToNull(pronouns);
		this.updatedAt = now;
	}

	/** Hidrata os campos de identidade exibida carregados do banco (padrao do updateBioHtml). */
	public void hydrateIdentityDisplay(String nickname, String socialName, String pronouns) {
		this.nickname = blankToNull(nickname);
		this.socialName = blankToNull(socialName);
		this.pronouns = blankToNull(pronouns);
	}

	/** Hidrata o vulgo (o campo vem da coluna, nao do fluxo de edicao). */
	public void hydrateAka(String aka) {
		this.aka = aka;
	}

	/** Hidrata a lista de emblemas (URLs separadas por linha no banco). */
	public void hydrateBadges(List<String> badges) {
		this.badges = badges == null ? List.of() : List.copyOf(badges);
	}

	/** Ate 5 emblemas; valor nulo/vazio limpa a lista. Recusa acima de 5. */
	public void updateBadges(List<String> badges, Instant now) {
		if (badges == null || badges.isEmpty()) {
			this.badges = List.of();
			// O campo antigo sai junto: com a lista vazia o primaryBadge cai nele, e o emblema que
			// a pessoa acabou de remover voltaria a acompanhar o nome por todo o app.
			this.badge = null;
			this.updatedAt = now;
			return;
		}
		if (badges.size() > MAX_BADGES) {
			throw new IllegalStateException("MAX_BADGES");
		}
		this.badges = List.copyOf(badges);
		// A coluna unica segue a lista (o primeiro emblema): e o valor que as leituras de autor
		// (feed, comentarios, blog) usam quando procuram "o emblema" da pessoa.
		this.badge = this.badges.get(0);
		this.updatedAt = now;
	}

	/** O emblema que acompanha o nome por todo o app: o primeiro da lista. */
	public String primaryBadge() {
		return badges.isEmpty() ? badge : badges.get(0);
	}

	/**
	 * Todos os emblemas, na ordem escolhida — é o que acompanha o nome em TODO lugar (feed,
	 * comentários, blog, jogos), e não só no perfil.
	 *
	 * Lista vazia cai na coluna antiga (`badge`), que guardava um emblema só: uma conta que ainda
	 * não passou pela lista não perde o emblema que tinha.
	 */
	public List<String> allBadges() {
		if (!badges.isEmpty()) {
			return badges;
		}
		return badge == null || badge.isBlank() ? List.of() : List.of(badge);
	}

	public String id() {
		return id;
	}

	public String username() {
		return username;
	}

	public String email() {
		return email;
	}

	public String name() {
		return name;
	}

	public String nickname() {
		return nickname;
	}

	public String socialName() {
		return socialName;
	}

	public String pronouns() {
		return pronouns;
	}

	public String aka() {
		return aka;
	}

	public String resumeUrl() {
		return resumeUrl;
	}

	public String resumeName() {
		return resumeName;
	}

	/** Curriculo do perfil (endereco + nome do arquivo). Vazio limpa os dois. */
	public void updateResume(String url, String name, Instant now) {
		boolean empty = url == null || url.isBlank();
		this.resumeUrl = empty ? null : url.trim();
		this.resumeName = empty || name == null || name.isBlank() ? null : name.trim();
		this.updatedAt = now;
	}

	/** Hidrata o curriculo (vem das colunas, nao do fluxo de edicao). */
	public void hydrateResume(String url, String name) {
		this.resumeUrl = url;
		this.resumeName = name;
	}

	/** Equipa (ou desequipa, com null) a moldura de avatar da loja de cosméticos. */
	public void updateAvatarFrame(String frameId, Instant now) {
		boolean empty = frameId == null || frameId.isBlank();
		this.avatarFrame = empty ? null : frameId.trim();
		this.updatedAt = now;
	}

	/** Hidrata a moldura (vem da coluna, nao do fluxo de compra). */
	public void hydrateAvatarFrame(String frameId) {
		this.avatarFrame = frameId;
	}

	/** Equipa um tema, uma fonte e uma cor aprovados para o nome do perfil. */
	public void updateNameStyle(String theme, String font, String color, Instant now) {
		this.nameTheme = theme;
		this.nameFont = font;
		this.nameColor = color;
		this.updatedAt = now;
	}

	public void hydrateNameStyle(String theme, String font, String color) {
		this.nameTheme = theme;
		this.nameFont = font;
		this.nameColor = color;
	}

	/** Cor da tag de contribuinte; null volta para a cor padrao do tema. */
	public void updateContributorTagColor(String color, Instant now) {
		this.contributorTagColor = color;
		this.updatedAt = now;
	}

	public void hydrateContributorTagColor(String color) {
		this.contributorTagColor = color;
	}

	/** Equipa (ou limpa, com null) os itens de cartao, placa, capa e efeito do perfil. */
	public void updateProfileCosmetics(String cardTheme, String nameplate, String bannerItem, String profileEffect,
			Instant now) {
		hydrateProfileCosmetics(cardTheme, nameplate, bannerItem, profileEffect);
		this.updatedAt = now;
	}

	public void hydrateProfileCosmetics(String cardTheme, String nameplate, String bannerItem, String profileEffect) {
		this.cardTheme = cardTheme;
		this.nameplate = nameplate;
		this.bannerItem = bannerItem;
		this.profileEffect = profileEffect;
	}

	/** Escolha visual da vitrine (social e profissional). Vazio limpa e volta ao padrão. */
	public void updateProfileAppearance(ProfileAppearance appearance, Instant now) {
		hydrateProfileAppearance(appearance);
		this.updatedAt = now;
	}

	public void hydrateProfileAppearance(ProfileAppearance appearance) {
		this.profileAppearance = appearance == null || appearance.isEmpty() ? null : appearance;
	}

	/** Equips (or clears, with null) the garden style. */
	public void updateGardenStyle(String gardenStyle, Instant now) {
		hydrateGardenStyle(gardenStyle);
		this.updatedAt = now;
	}

	public void hydrateGardenStyle(String gardenStyle) {
		this.gardenStyle = gardenStyle;
	}

	public String gardenStyle() {
		return gardenStyle;
	}

	public void setGarden(ReputationGarden garden) {
		this.garden = garden;
	}

	public ReputationGarden garden() {
		return garden;
	}

	/** Recado do perfil; texto e icone ja validados no service (null limpa). */
	public void updateStatus(String text, String icon, Instant now) {
		hydrateStatus(text, icon);
		this.updatedAt = now;
	}

	public void hydrateStatus(String text, String icon) {
		this.statusText = text;
		this.statusIcon = icon;
	}

	public String cardTheme() {
		return cardTheme;
	}

	public String nameplate() {
		return nameplate;
	}

	public String bannerItem() {
		return bannerItem;
	}

	public String profileEffect() {
		return profileEffect;
	}

	/**
	 * Desequipou uma peça de cartão, placa, capa ou efeito. Se o espaço ficou vazio e o look tinha
	 * guardado o que estava ali, o guardado volta para o espaço; trocar por outra peça pela loja
	 * descarta o guardado, porque a escolha nova é da pessoa e não é do look apagá-la.
	 */
	public void lookSpaceFreed(String space, boolean hasOwnBanner) {
		switch (space) {
			case "banner" -> {
				if (bannerItem != null) {
					lookBannerItem = null;
					lookBannerHtml = null;
				}
				else if (hasOwnBanner) {
					// O look só desenha por cima da capa própria: nada a devolver.
					lookBannerItem = null;
					lookBannerHtml = null;
				}
				else if (lookBannerHtml != null) {
					bannerHtml = lookBannerHtml;
					lookBannerHtml = null;
					lookBannerItem = null;
				}
				else {
					bannerItem = lookBannerItem;
					lookBannerItem = null;
				}
			}
			case "cardTheme" -> {
				if (cardTheme != null) {
					lookCardTheme = null;
				}
				else {
					cardTheme = lookCardTheme;
					lookCardTheme = null;
				}
			}
			case "nameplate" -> {
				if (nameplate != null) {
					lookNameplate = null;
				}
				else {
					nameplate = lookNameplate;
					lookNameplate = null;
				}
			}
			case "profileEffect" -> {
				if (profileEffect != null) {
					lookProfileEffect = null;
				}
				else {
					profileEffect = lookProfileEffect;
					lookProfileEffect = null;
				}
			}
			default -> throw new IllegalArgumentException("Espaço do look desconhecido: " + space);
		}
	}

	public String lookBannerItem() {
		return lookBannerItem;
	}

	public String lookBannerHtml() {
		return lookBannerHtml;
	}

	public String lookCardTheme() {
		return lookCardTheme;
	}

	public String lookNameplate() {
		return lookNameplate;
	}

	public String lookProfileEffect() {
		return lookProfileEffect;
	}

	/**
	 * Guarda o que o look vai tirar de um espaço antes de vesti-lo: só o espaço já ocupado por outra
	 * peça (ou, na capa, pela capa própria) é guardado, então tirar o look de um espaço que estava
	 * limpo o deixa limpo. No desequipar, o look só devolve o espaço que ainda está com a peça dele.
	 */
	public void rememberLookSpace(String space, boolean hasOwnBanner) {
		switch (space) {
			case "banner" -> {
				if (bannerItem != null) {
					lookBannerItem = bannerItem;
					lookBannerHtml = null;
				}
				else if (hasOwnBanner) {
					lookBannerItem = null;
					lookBannerHtml = bannerHtml;
				}
			}
			case "cardTheme" -> lookCardTheme = cardTheme;
			case "nameplate" -> lookNameplate = nameplate;
			case "profileEffect" -> lookProfileEffect = profileEffect;
			default -> throw new IllegalArgumentException("Espaço do look desconhecido: " + space);
		}
	}

	/** Hidrata o que o look guardou dos espaços (vem da coluna, não do fluxo de vestir). */
	public void hydrateLookSlots(String lookBannerItem, String lookBannerHtml, String lookCardTheme,
			String lookNameplate, String lookProfileEffect) {
		this.lookBannerItem = lookBannerItem;
		this.lookBannerHtml = lookBannerHtml;
		this.lookCardTheme = lookCardTheme;
		this.lookNameplate = lookNameplate;
		this.lookProfileEffect = lookProfileEffect;
	}

	/** Nunca nulo: sem escolha, os dois lados vêm vazios e o front usa o padrão. */
	public ProfileAppearance profileAppearance() {
		return profileAppearance == null ? ProfileAppearance.empty() : profileAppearance;
	}

	public String statusText() {
		return statusText;
	}

	public String statusIcon() {
		return statusIcon;
	}

	/** Declara (ou regulariza) a data de nascimento. Validacao de plausibilidade fica no service. */
	public void declareBirthDate(java.time.LocalDate birthDate, Instant now) {
		this.birthDate = birthDate;
		this.updatedAt = now;
	}

	/** Hidrata a data de nascimento (vem da coluna, nao do fluxo de edicao). */
	public void hydrateBirthDate(java.time.LocalDate birthDate) {
		this.birthDate = birthDate;
	}

	public java.time.LocalDate birthDate() {
		return birthDate;
	}

	/** A data de nascimento foi declarada? Contas antigas regularizam pelo fluxo proprio. */
	public boolean birthDateDeclared() {
		return birthDate != null;
	}

	/** Idade calculada no backend na data de referencia (nunca a declarada pelo cliente). */
	public int ageOn(java.time.LocalDate today) {
		if (birthDate == null) {
			return -1;
		}
		return java.time.Period.between(birthDate, today).getYears();
	}

	/** Menor de 18 na data de referencia — dispara as protecoes da faixa etaria. */
	public boolean isMinorOn(java.time.LocalDate today) {
		return birthDate != null && ageOn(today) < 18;
	}

	public String headline() {
		return headline;
	}

	public String avatarFrame() {
		return avatarFrame;
	}

	public String nameFont() {
		return nameFont;
	}

	public String nameTheme() {
		return nameTheme;
	}

	public String nameColor() {
		return nameColor;
	}

	public String contributorTagColor() {
		return contributorTagColor;
	}

	public String company() {
		return company;
	}

	public String location() {
		return location;
	}

	public String avatar() {
		return avatar;
	}

	public String banner() {
		return banner;
	}

	public String badge() {
		return badge;
	}

	public List<String> badges() {
		return badges;
	}

	public String bio() {
		return bio;
	}

	/**
	 * A person who picks their own cover (photo above, HTML here) wants to see it: an equipped shop
	 * banner would keep drawing over it, so it comes off. The item stays owned.
	 */
	public void updateBannerHtml(String sanitizedHtml, Instant now) {
		if (!java.util.Objects.equals(sanitizedHtml, this.bannerHtml)) {
			this.bannerItem = null;
			this.lookBannerItem = null;
			this.lookBannerHtml = null;
		}
		else if (sanitizedHtml != null) {
			// A capa própria voltou a existir: o que o look guardou do espaço não volta mais.
			this.lookBannerItem = null;
			this.lookBannerHtml = null;
		}
		this.bannerHtml = sanitizedHtml;
		this.updatedAt = now;
	}

	public String bioHtml() {
		return bioHtml;
	}

	public String bannerHtml() {
		return bannerHtml;
	}


	public List<String> skills() {
		return skills;
	}

	public List<String> goals() {
		return goals;
	}

	public String availability() {
		return availability;
	}

	public String portfolio() {
		return portfolio;
	}

	public List<String> externalLinks() {
		return externalLinks;
	}

	public boolean openToWork() {
		return openToWork;
	}

	public boolean mentor() {
		return mentor;
	}

	public boolean recruiter() {
		return recruiter;
	}

	/**
	 * Liga/desliga a declaracao de recrutador. Desligar nao apaga vaga, candidatura nem processo:
	 * o painel volta a aparecer se a pessoa reativar (ou se continuar dona de alguma vaga).
	 */
	public void setRecruiter(boolean recruiter, Instant now) {
		if (this.recruiter != recruiter) {
			this.recruiter = recruiter;
			this.updatedAt = now;
		}
	}

	/** Hidrata a coluna; o cliente nunca escreve direto no estado restaurado. */
	public void hydrateRecruiter(boolean recruiter) {
		this.recruiter = recruiter;
	}

	public boolean admin() {
		return admin;
	}

	/** Hidrata o papel administrativo a partir da coluna; nunca é aceito do cliente. */
	public void hydrateAdmin(boolean admin) {
		this.admin = admin;
	}

	public void setCounts(int connectionsCount, int followersCount, int reputation) {
		this.connectionsCount = connectionsCount;
		this.followersCount = followersCount;
		this.reputation = reputation;
	}

	public int connectionsCount() {
		return connectionsCount;
	}

	public int followersCount() {
		return followersCount;
	}

	public int reputation() {
		return reputation;
	}

	public Integer postsCount() {
		return postsCount;
	}

	public void setPostsCount(Integer postsCount) {
		this.postsCount = postsCount;
	}

	public Instant createdAt() {
		return createdAt;
	}

	public Instant updatedAt() {
		return updatedAt;
	}
}

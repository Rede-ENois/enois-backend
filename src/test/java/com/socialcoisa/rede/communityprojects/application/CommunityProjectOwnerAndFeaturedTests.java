package com.socialcoisa.rede.communityprojects.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.random.RandomGenerator;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.communityprojects.application.port.out.CommunityProjectRepository;
import com.socialcoisa.rede.communityprojects.domain.CommunityProject;
import com.socialcoisa.rede.communityprojects.domain.CommunityProjectStatus;
import com.socialcoisa.rede.feed.application.port.out.OutboxEventRepository;
import com.socialcoisa.rede.profile.application.port.out.AccountIdentity;
import com.socialcoisa.rede.profile.application.port.out.UserProfileRepository;
import com.socialcoisa.rede.shared.sanctions.SanctionGateReader;
import com.socialcoisa.rede.shared.web.ApiException;

class CommunityProjectOwnerAndFeaturedTests {

	private static final Instant NOW = Instant.parse("2026-12-27T12:00:00Z");
	private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

	private CommunityProjectRepository projects;
	private UserProfileRepository profiles;
	private SanctionGateReader sanctionGate;
	private OutboxEventRepository outbox;

	@BeforeEach
	void setUp() {
		projects = mock(CommunityProjectRepository.class);
		profiles = mock(UserProfileRepository.class);
		sanctionGate = mock(SanctionGateReader.class);
		outbox = mock(OutboxEventRepository.class);
		when(projects.save(any(CommunityProject.class))).thenAnswer(invocation -> invocation.getArgument(0));
	}

	@Test
	void destaqueSorteiaApenasPublicadosDeCriadoresVisiveisENaoBanidos() {
		CommunityProject banned = published("p_banido", "u_banido");
		CommunityProject deletedCreator = published("p_excluido", "u_excluido");
		CommunityProject removedUsername = published("p_removido", "u_removido");
		CommunityProject firstEligible = published("p_ana", "u_ana");
		CommunityProject secondEligible = published("p_bia", "u_bia");
		when(projects.findPublished()).thenReturn(
			List.of(banned, deletedCreator, removedUsername, firstEligible, secondEligible));
		when(profiles.identitiesOf(anyCollection())).thenReturn(List.of(
			new AccountIdentity("u_banido", "Banido", "banido"),
			new AccountIdentity("u_removido", "Removido", "removed-123"),
			new AccountIdentity("u_ana", "Ana", "ana"),
			new AccountIdentity("u_bia", "Bia", "bia")));
		when(sanctionGate.bannedAmong(Set.of("u_banido", "u_ana", "u_bia")))
			.thenReturn(Set.of("u_banido"));

		AtomicInteger boundSeen = new AtomicInteger(-1);
		CommunityProjectService service = serviceWithRandom(bound -> {
			assertThat(bound).isEqualTo(2);
			boundSeen.set(bound);
			return 1;
		});

		assertThat(service.featured()).contains(secondEligible);
		assertThat(boundSeen).hasValue(2);
	}

	@Test
	void destaqueVazioSemElegiveisENaoSorteiaComPiscinaVazia() {
		when(projects.findPublished()).thenReturn(List.of());
		AtomicInteger draws = new AtomicInteger();
		CommunityProjectService emptyService = serviceWithRandom(bound -> {
			draws.incrementAndGet();
			return 0;
		});
		assertThat(emptyService.featured()).isEmpty();
		assertThat(draws).hasValue(0);

		CommunityProject onlyBanned = published("p_unico", "u_banido");
		when(projects.findPublished()).thenReturn(List.of(onlyBanned));
		when(profiles.identitiesOf(anyCollection()))
			.thenReturn(List.of(new AccountIdentity("u_banido", "Banido", "banido")));
		when(sanctionGate.bannedAmong(anyCollection())).thenReturn(Set.of("u_banido"));
		assertThat(emptyService.featured()).isEmpty();
		assertThat(draws).hasValue(0);

		when(profiles.identitiesOf(anyCollection())).thenReturn(List.of());
		when(sanctionGate.bannedAmong(anyCollection())).thenReturn(Set.of());
		assertThat(emptyService.featured()).isEmpty();
		assertThat(draws).hasValue(0);
	}

	@Test
	void capaAceitaApenasUrlPublicaHttpEValorVazioLimpa() {
		CommunityProjectService service = serviceWithRandom(bound -> 0);

		for (String invalid : List.of(
				"javascript:alert(1)",
				"data:image/png;base64,AAAA",
				"file:///tmp/capa.png",
				"/dev/cdn/relativa.png",
				"http://",
				"https://user:pass@example.com/capa.png",
				"https://example.com/" + "a".repeat(486),
				"https://example.com/capa\nquebrada.png")) {
			assertThatThrownBy(() -> service.submit("u_1", null, "Projeto valido", null, null,
				invalid, null, null, null, null))
				.isInstanceOfSatisfying(ApiException.class, error -> {
					assertThat(error.status()).isEqualTo(400);
					assertThat(error.code()).isEqualTo("INVALID_URL");
					assertThat(error.getMessage()).contains("capa");
				});
		}
		verify(projects, never()).save(any());

		CommunityProject withCover = service.submit("u_1", null, "Projeto valido", null, null,
			"  https://cdn.exemplo.test/capa.png  ", null, null, null, null);
		assertThat(withCover.cover()).isEqualTo("https://cdn.exemplo.test/capa.png");

		CommunityProject blankCover = service.submit("u_1", null, "Projeto valido", null, null,
			"   ", null, null, null, null);
		assertThat(blankCover.cover()).isNull();

		CommunityProject noCover = service.submit("u_1", null, "Projeto valido", null, null,
			null, null, null, null, null);
		assertThat(noCover.cover()).isNull();
	}

	@Test
	void editarPublicadoMantemStatusEExcluirEApagarSomenteDoDono() {
		CommunityProject published = published("p_1", "u_owner");
		when(projects.findByIdForUpdate("p_1")).thenReturn(Optional.of(published));
		CommunityProjectService service = serviceWithRandom(bound -> 0);

		CommunityProject edited = service.edit("p_1", "u_owner", "Titulo novo", "Descricao nova", "Resumo",
			"https://cdn.exemplo.test/nova.png", "https://exemplo.test/projeto", "https://github.com/exemplo/projeto",
			"react", "WEB", null);
		assertThat(edited.title()).isEqualTo("Titulo novo");
		assertThat(edited.cover()).isEqualTo("https://cdn.exemplo.test/nova.png");
		assertThat(edited.status()).isEqualTo(CommunityProjectStatus.PUBLISHED);
		assertThat(edited.publishedAt()).isEqualTo(published.publishedAt());
		assertThat(edited.reviewedAt()).isEqualTo(published.reviewedAt());

		CommunityProject clearedCover = service.edit("p_1", "u_owner", "Titulo novo", null, null,
			null, null, null, null, null, null);
		assertThat(clearedCover.cover()).isNull();
		assertThat(clearedCover.status()).isEqualTo(CommunityProjectStatus.PUBLISHED);

		assertThatThrownBy(() -> service.edit("p_1", "u_intrusa", "Titulo roubado", null, null,
			null, null, null, null, null, null))
			.isInstanceOfSatisfying(ApiException.class, error -> {
				assertThat(error.status()).isEqualTo(403);
				assertThat(error.code()).isEqualTo("NOT_AUTHORIZED");
			});
		assertThatThrownBy(() -> service.remove("p_1", "u_intrusa"))
			.isInstanceOfSatisfying(ApiException.class, error -> {
				assertThat(error.status()).isEqualTo(403);
				assertThat(error.code()).isEqualTo("NOT_AUTHORIZED");
			});
		verify(projects, never()).delete(anyString());

		assertThatThrownBy(() -> service.edit("p_1", "u_owner", "Titulo novo", null, null,
			"javascript:alert(1)", null, null, null, null, null))
			.isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("INVALID_URL"));

		service.remove("p_1", "u_owner");
		verify(projects).delete("p_1");
	}

	private CommunityProjectService serviceWithRandom(java.util.function.IntUnaryOperator picker) {
		RandomGenerator random = new RandomGenerator() {
			@Override
			public long nextLong() {
				return 0L;
			}

			@Override
			public int nextInt(int bound) {
				return picker.applyAsInt(bound);
			}
		};
		return new CommunityProjectService(projects, profiles, sanctionGate, CLOCK, outbox, random);
	}

	private static CommunityProject published(String id, String userId) {
		CommunityProject submitted = CommunityProject.submit(id, userId, "projeto-" + id, "Projeto " + id,
			"Descricao", "Resumo", "https://cdn.exemplo.test/" + id + ".png", null, null, null, null, NOW);
		return submitted.approve("revisor", "ok", NOW.plusSeconds(60));
	}
}

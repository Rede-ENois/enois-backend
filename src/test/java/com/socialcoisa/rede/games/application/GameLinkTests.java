package com.socialcoisa.rede.games.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.socialcoisa.rede.games.application.GameIdentityService.GameToken;
import com.socialcoisa.rede.games.application.GameIdentityService.GameTokenRepository;
import com.socialcoisa.rede.games.application.GameSearchCriteria;
import com.socialcoisa.rede.games.application.GameSearchPage;
import com.socialcoisa.rede.games.application.port.out.GameProgressRepository;
import com.socialcoisa.rede.games.application.port.out.GameRepository;
import com.socialcoisa.rede.games.domain.Game;
import com.socialcoisa.rede.games.domain.GameProgress;
import com.socialcoisa.rede.games.domain.GameStatus;
import com.socialcoisa.rede.shared.web.ApiException;

/**
 * O vínculo do progresso (#514) na camada de aplicação: o consentimento mora na linha de
 * `game_progress`; vincular exige jogo publicado, gravar e emitir identidade exigem o vínculo,
 * desvincular apaga e cala o jogo, e a lista só traz jogos ainda publicados, do mais recente
 * para o mais antigo.
 */
class GameLinkTests {

	private static final Instant AGORA = Instant.parse("2026-12-18T12:00:00Z");
	private static final Clock RELOGIO = Clock.fixed(AGORA, ZoneOffset.UTC);

	private final Jogos jogos = new Jogos();
	private final Vinculos vinculos = new Vinculos();
	private final GameProgressService progresso = new GameProgressService(vinculos, jogos, RELOGIO);
	private final GameIdentityService identidade = new GameIdentityService(new Tokens(), jogos, vinculos, RELOGIO);

	@Test
	void vinculoExigeJogoPublicado() {
		jogos.guardar(publicado("g1"));

		assertThatThrownBy(() -> progresso.link("sumiu", "u1")).isInstanceOf(ApiException.class)
			.hasMessageContaining("não encontrado");
		jogos.guardar(suspenso("g2"));
		assertThatThrownBy(() -> progresso.link("g2", "u1")).isInstanceOf(ApiException.class)
			.satisfies(e -> assertThat(((ApiException) e).status()).isEqualTo(409));
	}

	@Test
	void vinculoNasceComMarcadorQueOPutDeveSubstituir() {
		jogos.guardar(publicado("g1"));
		progresso.link("g1", "u1");
		progresso.link("g1", "u1");

		assertThat(progresso.find("g1", "u1")).get().extracting(GameProgress::state).isEqualTo("{}");
		assertThat(progresso.save("g1", "u1", "{\"nivel\":2}").state()).isEqualTo("{\"nivel\":2}");
	}

	@Test
	void gravarSemVinculoNaoCriaVinculo() {
		jogos.guardar(publicado("g1"));

		assertThatThrownBy(() -> progresso.save("g1", "u1", "{}")).isInstanceOf(ApiException.class)
			.satisfies(e -> assertThat(((ApiException) e).status()).isEqualTo(409));
		assertThat(progresso.find("g1", "u1")).isEmpty();
	}

	@Test
	void identidadeSoSaiDepoisDoVinculoEParaDepoisDeDesvincular() {
		jogos.guardar(publicado("g1"));

		assertThatThrownBy(() -> identidade.mint("u1", "g1")).isInstanceOf(ApiException.class)
			.satisfies(e -> assertThat(((ApiException) e).status()).isEqualTo(409));
		progresso.link("g1", "u1");
		assertThat(identidade.mint("u1", "g1").token()).hasSize(64);
		progresso.unlink("g1", "u1");
		assertThatThrownBy(() -> identidade.mint("u1", "g1")).isInstanceOf(ApiException.class);
		assertThat(progresso.find("g1", "u1")).isEmpty();
	}

	@Test
	void listaTrazSoPublicadosDoMaisRecenteParaOMaisAntigo() {
		jogos.guardar(publicado("g1"));
		jogos.guardar(publicado("g2"));
		jogos.guardar(publicado("g3"));
		progresso.link("g1", "u1");
		vinculos.moverParaFim("g1", "u1", AGORA.plusSeconds(60));
		vinculos.moverParaFim("g1", "u1", AGORA.minusSeconds(60));
		progresso.link("g2", "u1");
		vinculos.moverParaFim("g2", "u1", AGORA.plusSeconds(30));
		vinculos.moverParaFim("g2", "u1", AGORA.minusSeconds(30));
		progresso.link("g3", "u2");
		progresso.link("g1", "u2");

		assertThat(progresso.linked("u1")).extracting(Game::id).containsExactly("g2", "g1");
		assertThat(progresso.linked("u2")).extracting(Game::id).containsExactly("g3", "g1");

		jogos.guardar(suspenso("g2"));
		assertThat(progresso.linked("u1")).extracting(Game::id).containsExactly("g1");
	}

	private static Game publicado(String id) {
		return Game.submit(id, "dev", "slug-" + id, "Jogo " + id, null, null, "https://8.8.8.8/" + id, null, AGORA)
			.approve("admin", "ok", AGORA);
	}

	private static Game suspenso(String id) {
		return publicado(id).suspend("admin", "fora do ar", AGORA);
	}

	private static final class Jogos implements GameRepository {

		private final Map<String, Game> porId = new HashMap<>();

		void guardar(Game game) {
			porId.put(game.id(), game);
		}

		@Override
		public Game save(Game game) {
			guardar(game);
			return game;
		}

		@Override
		public Optional<Game> findById(String id) {
			return Optional.ofNullable(porId.get(id));
		}

		@Override
		public List<Game> findAllByIds(List<String> ids) {
			return ids.stream().map(porId::get).filter(java.util.Objects::nonNull).toList();
		}

		@Override
		public Optional<Game> findByUserAndSlug(String userId, String slug) {
			return porId.values().stream().filter(g -> g.userId().equals(userId) && g.slug().equals(slug)).findFirst();
		}

		@Override
		public List<Game> findByUser(String userId) {
			return porId.values().stream().filter(g -> g.userId().equals(userId)).toList();
		}

		@Override
		public List<Game> findByUserAndStatus(String userId, GameStatus status, int limit) {
			return findByUser(userId).stream().filter(g -> g.status() == status).limit(limit).toList();
		}

		@Override
		public List<Game> findByStatus(GameStatus status, int limit) {
			return porId.values().stream().filter(g -> g.status() == status).limit(limit).toList();
		}

		@Override
		public List<Game> findPublished(int limit) {
			return porId.values().stream().filter(g -> g.status() == GameStatus.PUBLISHED).limit(limit).toList();
		}

		@Override
		public boolean existsByUserAndSlug(String userId, String slug) {
			return porId.values().stream().anyMatch(g -> g.userId().equals(userId) && g.slug().equals(slug));
		}

		@Override
		public GameSearchPage search(GameSearchCriteria criteria, int limit, int offset) {
			throw new UnsupportedOperationException();
		}

		@Override
		public Map<String, Long> publishedCountByUser() {
			return Map.of();
		}

		@Override
		public List<Game> findPublishedByUsers(List<String> userIds, int limit) {
			return List.of();
		}

		@Override
		public void delete(String id) {
			porId.remove(id);
		}
	}

	private static final class Vinculos implements GameProgressRepository {

		private final Map<String, GameProgress> linhas = new HashMap<>();

		private static String chave(String gameId, String userId) {
			return gameId + "|" + userId;
		}

		void moverParaFim(String gameId, String userId, Instant quando) {
			GameProgress atual = linhas.get(chave(gameId, userId));
			linhas.put(chave(gameId, userId), atual.withState(atual.state(), quando));
		}

		@Override
		public GameProgress save(GameProgress progress) {
			linhas.put(chave(progress.gameId(), progress.userId()), progress);
			return progress;
		}

		@Override
		public Optional<GameProgress> find(String gameId, String userId) {
			return Optional.ofNullable(linhas.get(chave(gameId, userId)));
		}

		@Override
		public void delete(String gameId, String userId) {
			linhas.remove(chave(gameId, userId));
		}

		@Override
		public List<String> findGameIds(String userId) {
			return linhas.values().stream()
				.filter(p -> p.userId().equals(userId))
				.sorted(Comparator.comparing(GameProgress::updatedAt).reversed())
				.map(GameProgress::gameId)
				.toList();
		}

		@Override
		public void deleteByGame(String gameId) {
			linhas.values().removeIf(p -> p.gameId().equals(gameId));
		}
	}

	private static final class Tokens implements GameTokenRepository {

		private final List<GameToken> emitidos = new ArrayList<>();

		@Override
		public void save(GameToken token) {
			emitidos.add(token);
		}

		@Override
		public Optional<GameToken> findByHash(String hash) {
			return emitidos.stream().filter(t -> t.tokenHash().equals(hash)).findFirst();
		}

		@Override
		public void deleteByGame(String gameId) {
			emitidos.removeIf(t -> t.gameId().equals(gameId));
		}
	}
}

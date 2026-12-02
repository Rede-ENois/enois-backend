package com.socialcoisa.rede.profile.application.port.out;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.socialcoisa.rede.profile.domain.UserProfile;

public interface UserProfileRepository {

	UserProfile save(UserProfile profile);

	/**
	 * Writes only the name style columns. The `users` row is written by many flows, and saving the
	 * whole profile for a style pick rewrote (and raced) all of them.
	 */
	void updateNameStyle(String userId, String theme, String font, String color, java.time.Instant at);

	Optional<UserProfile> findById(String id);

	List<UserProfile> findAllByIds(Collection<String> ids);

	/**
	 * Existência + nome + @ de várias contas, em uma consulta e sem as coleções do perfil — o
	 * suficiente para as rotinas de triagem/limpeza (nome suspeito, conta excluída).
	 */
	List<AccountIdentity> identitiesOf(Collection<String> ids);

	/**
	 * Nome, foto e personalização do nome de várias contas, em uma consulta e sem as coleções do
	 * perfil — o suficiente para as vitrines de serviços mostrarem quem presta.
	 */
	List<SellerIdentity> sellersOf(Collection<String> ids);

	/**
	 * Nascimento + verificação de identidade de várias contas, em uma consulta e sem as coleções
	 * do perfil — o suficiente para o cálculo da credibilidade em lote (job do ranking).
	 */
	List<ReputationSeed> seedsOf(Collection<String> ids);

	/** Conexões aceitas de cada conta do conjunto, em uma consulta (GROUP BY no dono). */
	Map<String, Integer> connectionCounts(Collection<String> ids);

	/** Seguidores aceitos de cada conta do conjunto, em uma consulta. */
	Map<String, Integer> followerCounts(Collection<String> ids);

	/** Pessoas DISTINTAS (sem o autor) que reagiram ou comentaram posts de cada conta do conjunto. */
	Map<String, Integer> uniqueEngagerCounts(Collection<String> ids);

	/** Comunidades de que cada conta do conjunto participa, em uma consulta. */
	Map<String, Integer> communitiesJoinedCounts(Collection<String> ids);

	/**
	 * Presenças em eventos de cada conta do conjunto: as ainda existentes + o agregado guardado
	 * antes da purga, em uma consulta.
	 */
	Map<String, Integer> eventsAttendedTotalCounts(Collection<String> ids);

	/** Mentorias concluídas como aprendiz de cada conta do conjunto, em uma consulta. */
	Map<String, Integer> mentoringSessionCounts(Collection<String> ids);

	/**
	 * Fatos CONFIRMADOS contra cada conta do conjunto (denúncias APPROVED/AUTO_PENALIZED,
	 * deduplicadas por conteúdo), em uma consulta. Pendente não é fato; descartada não existe.
	 */
	Map<String, Integer> confirmedReportFactCounts(Collection<String> ids);

	Optional<UserProfile> findByUsername(String username);

	Optional<UserProfile> findByEmail(String email);

	boolean existsByUsername(String username);

	boolean existsByEmail(String email);

	int countConnections(String userId);

	int countFollowers(String userId);

	int countPostInteractionsReceived(String userId);

	int countCommunitiesJoined(String userId);

	int countEventsAttended(String userId);

	int countMentoringSessionsAsMentee(String userId);

	int countActiveReportsAgainst(String userId);

	/**
	 * Fatos CONFIRMADOS contra o usuário: denúncias julgadas procedentes (APPROVED) ou
	 * penalizadas automaticamente (AUTO_PENALIZED), deduplicadas por conteúdo denunciado.
	 * Pendente não é fato; descartada não existe.
	 */
	int countConfirmedReportFactsAgainst(String userId);

	/** Pessoas DISTINTAS (sem o próprio autor) que reagiram ou comentaram posts dele. */
	int countUniqueEngagers(String userId);

	/** Presenças em eventos: as ainda existentes + o agregado guardado antes da purga. */
	int countEventsAttendedTotal(String userId);

	/** Grava a reputação na coluna de ranking (a busca de perfis ordena por ela). */
	void updateReputation(String userId, int reputation);

	/** Ids em ordem crescente após afterId (exclusivo); nulo inicia a varredura. */
	List<String> findAllIds(String afterId, int limit);

	/**
	 * Uma página de perfis elegíveis para a réplica de leitura, ordenada por (criado em, id).
	 *
	 * <p>Chave e não posição: a réplica percorre contas enquanto nascem e morrem, e `offset`
	 * pularia ou repetiria itens entre páginas. A chave é o par de retorno: {@code createdAt}
	 * desempata pelo id, que é único.</p>
	 *
	 * <p>"Elegível" é decidido aqui, no módulo dono: conta removida (anônima, {@code removed-}) nunca
	 * entra, e nunca entra uma conta sem {@code @} utilizável. O critério de suspensão fica no
	 * serviço, que é quem conhece o gate.</p>
	 *
	 * @param afterCreatedAt exclusive; nulo começa do início
	 * @param afterId exclusive, desempate; nulo com {@code afterCreatedAt} nulo começa do início
	 * @param limit tamanho máximo da página
	 */
	List<ReplicaProfileKey> replicaPage(java.time.Instant afterCreatedAt, String afterId, int limit);

	/** O ranking público: os perfis que acabaram de chegar, mais recentes primeiro. */
	List<UserProfile> findNewestProfiles(int limit);

	/** Contas com papel administrativo (coluna imutável), para a gestão de admins. */
	List<UserProfile> findAdmins();

	List<UserProfile> searchByQuery(String query);

	/**
	 * A página de contas reais para a retrospectiva anual (Énóis Wrapped): e-mail verificado, não
	 * removida (username {@code removed-*}) e não excluída (e-mail anonimizado). Conta de
	 * administração TAMBÉM entra: ela é uma pessoa da rede como as outras, e a retrospectiva é do
	 * histórico dela — a função administrativa não aparece na retrospectiva, porque a análise só lê
	 * o que a conta viveu. Devolve id, a reputação materializada e a data de criação — só o que a
	 * fila precisa, sem carregar o perfil. Ordem estável por id; nulo começa do início.
	 */
	List<WrappedAccount> wrappedAccounts(String afterId, int limit);

	/** A conta está na lista elegível do Wrapped (mesmo critério de {@link #wrappedAccounts})? */
	boolean wrappedElegivel(String userId);
}

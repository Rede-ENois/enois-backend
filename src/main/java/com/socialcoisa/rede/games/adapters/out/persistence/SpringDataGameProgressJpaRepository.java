package com.socialcoisa.rede.games.adapters.out.persistence;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

interface SpringDataGameProgressJpaRepository extends JpaRepository<GameProgressJpaEntity, String> {

	Optional<GameProgressJpaEntity> findByGameIdAndUserId(String gameId, String userId);

	void deleteByGameIdAndUserId(String gameId, String userId);

	List<GameProgressJpaEntity> findByUserIdOrderByUpdatedAtDesc(String userId);

	@org.springframework.data.jpa.repository.Modifying
	@org.springframework.data.jpa.repository.Query("DELETE FROM GameProgressJpaEntity p WHERE p.gameId = :gameId")
	int deleteByGameId(@org.springframework.data.repository.query.Param("gameId") String gameId);
}

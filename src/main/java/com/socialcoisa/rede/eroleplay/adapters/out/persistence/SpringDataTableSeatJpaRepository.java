package com.socialcoisa.rede.eroleplay.adapters.out.persistence;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataTableSeatJpaRepository extends JpaRepository<TableSeatJpaEntity, String> {

	Optional<TableSeatJpaEntity> findByTableIdAndUserId(String tableId, String userId);

	List<TableSeatJpaEntity> findByTableIdOrderBySeatedAtAsc(String tableId);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("DELETE FROM TableSeatJpaEntity e WHERE e.tableId IN (SELECT t.id FROM GameTableJpaEntity t WHERE t.campaignId = :campaignId)")
	int deleteByCampaignTables(@Param("campaignId") String campaignId);
}

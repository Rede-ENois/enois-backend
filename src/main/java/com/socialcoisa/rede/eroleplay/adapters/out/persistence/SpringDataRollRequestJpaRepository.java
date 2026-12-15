package com.socialcoisa.rede.eroleplay.adapters.out.persistence;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataRollRequestJpaRepository extends JpaRepository<RollRequestJpaEntity, String> {

	List<RollRequestJpaEntity> findByCampaignIdOrderByCreatedAtDesc(String campaignId);

	Optional<RollRequestJpaEntity> findByCampaignIdAndId(String campaignId, String id);

	List<RollRequestJpaEntity> findByCampaignIdAndPlayerIdOrderByCreatedAtDesc(String campaignId, String playerId);

	/** Purga da campanha excluida (#1338); ver CampaignService.delete. */
	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("DELETE FROM RollRequestJpaEntity e WHERE e.campaignId = :campaignId")
	int deleteByCampaignId(@Param("campaignId") String campaignId);
}

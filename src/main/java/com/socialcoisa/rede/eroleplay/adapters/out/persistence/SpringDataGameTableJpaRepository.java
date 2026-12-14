package com.socialcoisa.rede.eroleplay.adapters.out.persistence;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataGameTableJpaRepository extends JpaRepository<GameTableJpaEntity, String> {

	List<GameTableJpaEntity> findByCampaignIdOrderByCreatedAtDesc(String campaignId);

	Optional<GameTableJpaEntity> findByIdAndCampaignId(String id, String campaignId);

	/** Purga da campanha excluida (#1338); ver CampaignService.delete. */
	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("DELETE FROM GameTableJpaEntity e WHERE e.campaignId = :campaignId")
	int deleteByCampaignId(@Param("campaignId") String campaignId);
}

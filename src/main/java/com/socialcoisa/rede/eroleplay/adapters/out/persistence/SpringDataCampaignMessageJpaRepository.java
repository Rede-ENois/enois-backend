package com.socialcoisa.rede.eroleplay.adapters.out.persistence;

import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataCampaignMessageJpaRepository extends JpaRepository<CampaignMessageJpaEntity, String> {

	List<CampaignMessageJpaEntity> findByCampaignIdAndChannelOrderByCreatedAtDesc(String campaignId, String channel,
			Pageable pageable);

	List<CampaignMessageJpaEntity> findByCampaignIdAndPinnedAtNotNullOrderByPinnedAtDesc(String campaignId,
			Pageable pageable);

	/** Purga da campanha excluida (#1338); ver CampaignService.delete. */
	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("DELETE FROM CampaignMessageJpaEntity e WHERE e.campaignId = :campaignId")
	int deleteByCampaignId(@Param("campaignId") String campaignId);
}

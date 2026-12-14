package com.socialcoisa.rede.eroleplay.adapters.out.persistence;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataSheetTemplateJpaRepository extends JpaRepository<SheetTemplateJpaEntity, String> {

	Optional<SheetTemplateJpaEntity> findByCampaignId(String campaignId);

	boolean existsByCampaignId(String campaignId);

	/** Purga da campanha excluida (#1338); ver CampaignService.delete. */
	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("DELETE FROM SheetTemplateJpaEntity e WHERE e.campaignId = :campaignId")
	int deleteByCampaignId(@Param("campaignId") String campaignId);
}

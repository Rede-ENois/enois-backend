package com.socialcoisa.rede.eroleplay.adapters.out.persistence;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataCharacterSheetJpaRepository extends JpaRepository<CharacterSheetJpaEntity, String> {

	Optional<CharacterSheetJpaEntity> findByCampaignIdAndUserId(String campaignId, String userId);

	Optional<CharacterSheetJpaEntity> findByIdAndCampaignId(String id, String campaignId);

	List<CharacterSheetJpaEntity> findByCampaignIdOrderByUpdatedAtDesc(String campaignId);

	long countByCampaignId(String campaignId);

	/** Purga da campanha excluida (#1338); ver CampaignService.delete. */
	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("DELETE FROM CharacterSheetJpaEntity e WHERE e.campaignId = :campaignId")
	int deleteByCampaignId(@Param("campaignId") String campaignId);
}

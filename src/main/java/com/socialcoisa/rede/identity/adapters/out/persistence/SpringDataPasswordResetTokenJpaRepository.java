package com.socialcoisa.rede.identity.adapters.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

interface SpringDataPasswordResetTokenJpaRepository extends JpaRepository<PasswordResetTokenJpaEntity, String> {

	void deleteByUserId(String userId);

	void deleteByUserIdAndTokenNot(String userId, String token);

	long countByUserId(String userId);
}

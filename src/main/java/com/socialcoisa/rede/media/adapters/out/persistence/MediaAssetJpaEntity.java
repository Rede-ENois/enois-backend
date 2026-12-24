package com.socialcoisa.rede.media.adapters.out.persistence;

import java.time.Instant;

import com.socialcoisa.rede.feed.domain.UserId;
import com.socialcoisa.rede.media.domain.MediaAsset;
import com.socialcoisa.rede.media.domain.MediaDeleteStatus;
import com.socialcoisa.rede.media.domain.MediaStatus;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

@Entity
@Table(name = "media_assets", indexes = {
		@Index(name = "idx_media_assets_owner_created", columnList = "owner_id, created_at"),
		@Index(name = "idx_media_assets_delete_status", columnList = "delete_status") })
class MediaAssetJpaEntity {

	@Id
	private String id;

	@Column(name = "owner_id", nullable = false)
	private String ownerId;

	@Column(name = "file_name", nullable = false)
	private String fileName;

	@Column(name = "mime_type", nullable = false)
	private String mimeType;

	@Column(name = "size_bytes", nullable = false)
	private long sizeBytes;

	private String purpose;

	@Column(name = "object_key", nullable = false)
	private String objectKey;

	@Column(name = "cdn_url", nullable = false)
	private String cdnUrl;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private MediaStatus status;

	@Enumerated(EnumType.STRING)
	@Column(name = "delete_status", nullable = false)
	private MediaDeleteStatus deleteStatus;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "expires_at", nullable = false)
	private Instant expiresAt;

	@Column(name = "deleted_at")
	private Instant deletedAt;

	@Enumerated(EnumType.STRING)
	@Column(name = "storage_provider", nullable = false)
	private com.socialcoisa.rede.media.domain.MediaStorageProvider storageProvider;

	@Column(name = "s3_cdn_url", length = 1024)
	private String s3CdnUrl;

	@Column(name = "s3_migrated_at")
	private Instant s3MigratedAt;

	@Column(name = "s3_migration_attempts", nullable = false)
	private int s3MigrationAttempts;

	@Column(name = "s3_last_error", length = 300)
	private String s3LastError;

	/** Claim da migração oportunista; nao vai no fromDomain de proposito — salvar limpa o claim. */
	@Column(name = "s3_claimed_at")
	private java.time.Instant s3ClaimedAt;

	private Integer width;

	private Integer height;

	@Column(name = "dimension_attempts", nullable = false)
	private int dimensionAttempts;

	/** Objeto de conversa privada (marcado no envio da mensagem): nunca vai para o fallback publico. */
	@Column(name = "private_content", nullable = false)
	private boolean privateContent;

	@Column(name = "fallback_path", length = 512)
	private String fallbackPath;

	@Column(name = "fallback_commit", length = 64)
	private String fallbackCommit;

	@Column(name = "fallback_stored_at")
	private Instant fallbackStoredAt;

	@Column(name = "fallback_sha256", length = 64)
	private String fallbackSha256;

	protected MediaAssetJpaEntity() {
	}

	static MediaAssetJpaEntity fromDomain(MediaAsset asset) {
		MediaAssetJpaEntity entity = new MediaAssetJpaEntity();
		entity.id = asset.id();
		entity.ownerId = asset.ownerId().value();
		entity.fileName = asset.fileName();
		entity.mimeType = asset.mimeType();
		entity.sizeBytes = asset.size();
		entity.purpose = asset.purpose();
		entity.objectKey = asset.objectKey();
		entity.cdnUrl = asset.cdnUrl();
		entity.status = asset.status();
		entity.deleteStatus = asset.deleteStatus();
		entity.createdAt = asset.createdAt();
		entity.expiresAt = asset.expiresAt();
		entity.deletedAt = asset.deletedAt();
		entity.storageProvider = asset.storageProvider();
		entity.s3CdnUrl = asset.s3CdnUrl();
		entity.s3MigratedAt = asset.s3MigratedAt();
		entity.s3MigrationAttempts = asset.s3MigrationAttempts();
		entity.s3LastError = asset.s3LastError();
		entity.width = asset.width();
		entity.height = asset.height();
		entity.dimensionAttempts = asset.dimensionAttempts();
		entity.privateContent = asset.privateContent();
		entity.fallbackPath = asset.fallbackPath();
		entity.fallbackCommit = asset.fallbackCommit();
		entity.fallbackStoredAt = asset.fallbackStoredAt();
		entity.fallbackSha256 = asset.fallbackSha256();
		return entity;
	}

	MediaAsset toDomain() {
		return MediaAsset.restore(id, new UserId(ownerId), fileName, mimeType, sizeBytes, purpose, objectKey, cdnUrl,
			status, deleteStatus, createdAt, expiresAt, deletedAt, storageProvider, s3CdnUrl, s3MigratedAt,
			s3MigrationAttempts, s3LastError, width, height, dimensionAttempts, privateContent, fallbackPath,
			fallbackCommit, fallbackStoredAt, fallbackSha256);
	}
}

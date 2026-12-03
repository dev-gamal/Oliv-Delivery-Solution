-- =============================================================================
-- Migration Flyway : V2__refresh_tokens.sql
-- Description      : Stockage persistant et rotation sécurisée des refresh tokens
--                    (SHA-256 hash, détection de réutilisation par family_id)
-- =============================================================================

CREATE TABLE refresh_token (
    id CHAR(36) NOT NULL,
    utilisateur_id CHAR(36) NOT NULL,
    family_id CHAR(36) NOT NULL,
    token_hash CHAR(64) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    revoked_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_refresh_token_hash (token_hash),
    INDEX idx_refresh_token_family (family_id),
    INDEX idx_refresh_token_user (utilisateur_id),
    CONSTRAINT fk_refresh_token_utilisateur FOREIGN KEY (utilisateur_id)
        REFERENCES utilisateurs (id) ON DELETE CASCADE ON UPDATE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

package com.renovar.canteiro.io.identity.infrastructure.persistence;

import com.renovar.canteiro.io.identity.domain.RefreshToken;
import org.springframework.stereotype.Component;

@Component
public class RefreshTokenPersistenceMapper {

    public RefreshTokenJpaEntity toJpaEntity(RefreshToken refreshToken) {
        RefreshTokenJpaEntity entity = new RefreshTokenJpaEntity(
                refreshToken.getUserId(),
                refreshToken.getSessionId(),
                refreshToken.getTokenHash(),
                refreshToken.getExpiresAt(),
                refreshToken.isRememberAccess()
        );
        if (refreshToken.getRevokedAt() != null) {
            entity.revoke(refreshToken.getRevokedAt(), refreshToken.getReplacedByTokenId());
        }
        return entity;
    }

    public void updateJpaEntity(RefreshTokenJpaEntity entity, RefreshToken refreshToken) {
        if (refreshToken.getRevokedAt() != null) {
            entity.revoke(refreshToken.getRevokedAt(), refreshToken.getReplacedByTokenId());
        }
    }

    public RefreshToken toDomain(RefreshTokenJpaEntity entity) {
        return RefreshToken.rehydrate(
                entity.getId(),
                entity.getUserId(),
                entity.getSessionId(),
                entity.getTokenHash(),
                entity.getExpiresAt(),
                entity.isRememberAccess(),
                entity.getRevokedAt(),
                entity.getReplacedByTokenId(),
                entity.getCreatedAt(),
                entity.getUpdatedAt()
        );
    }
}

package com.renovar.canteiro.io.identity.infrastructure.persistence;

import com.renovar.canteiro.io.identity.domain.AccountActivationToken;
import com.renovar.canteiro.io.identity.domain.AccountActivationTokenRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class JpaAccountActivationTokenRepository implements AccountActivationTokenRepository {

    private final AccountActivationTokenJpaRepository accountActivationTokenJpaRepository;
    private final AccountActivationTokenPersistenceMapper accountActivationTokenPersistenceMapper;

    @Override
    public AccountActivationToken save(AccountActivationToken accountActivationToken) {
        if (accountActivationToken.getId() == null) {
            return accountActivationTokenPersistenceMapper.toDomain(
                    accountActivationTokenJpaRepository.save(accountActivationTokenPersistenceMapper.toJpaEntity(accountActivationToken))
            );
        }

        AccountActivationTokenJpaEntity entity = accountActivationTokenJpaRepository.findById(accountActivationToken.getId())
                .orElseThrow(() -> new IllegalStateException("O link de ativação não existe."));
        accountActivationTokenPersistenceMapper.updateJpaEntity(entity, accountActivationToken);
        return accountActivationTokenPersistenceMapper.toDomain(accountActivationTokenJpaRepository.save(entity));
    }

    @Override
    public Optional<AccountActivationToken> findByTokenHash(String tokenHash) {
        return accountActivationTokenJpaRepository.findByTokenHash(tokenHash)
                .map(accountActivationTokenPersistenceMapper::toDomain);
    }

    @Override
    public Optional<AccountActivationToken> findByUserId(UUID userId) {
        return accountActivationTokenJpaRepository.findByUserId(userId)
                .map(accountActivationTokenPersistenceMapper::toDomain);
    }
}

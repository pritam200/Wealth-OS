package com.marketai.learning;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface InstrumentAliasRepository extends JpaRepository<InstrumentAlias, Long> {
    Optional<InstrumentAlias> findByUserIdAndKindAndRawNameNormAndFolioKey(Long userId, InstrumentAlias.Kind kind, String rawNameNorm, String folioKey);
    List<InstrumentAlias> findByUserIdOrderByUpdatedAtDesc(Long userId);
    Optional<InstrumentAlias> findByIdAndUserId(Long id, Long userId);
}

package com.marketai.mf.profile;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface MfSchemeProfileRepository extends JpaRepository<MfSchemeProfile, Long> {
    Optional<MfSchemeProfile> findBySchemeCode(String schemeCode);
}

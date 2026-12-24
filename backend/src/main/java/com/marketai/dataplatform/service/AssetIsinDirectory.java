package com.marketai.dataplatform.service;

import com.marketai.dataplatform.domain.AssetClass;
import com.marketai.dataplatform.repo.FinancialAssetRepository;
import com.marketai.ports.IsinDirectory;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class AssetIsinDirectory implements IsinDirectory {

    private final FinancialAssetRepository assets;

    @Override
    public Optional<String> stockIsin(String canonicalSymbol) {
        if (canonicalSymbol == null || canonicalSymbol.isBlank()) return Optional.empty();
        return assets.findFirstByAssetClassAndSymbolInAndIsinIsNotNull(AssetClass.STOCK, List.of(canonicalSymbol, canonicalSymbol + ".NS"))
                .map(a -> a.getIsin().trim().toUpperCase(Locale.ROOT));
    }
}

package com.marketai.mf.overlap;

import com.marketai.auth.entity.User;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

/** Scheme portfolio disclosures (user-imported) and holdings overlap between funds. */
@RestController
@RequestMapping("/api/mf/portfolio")
@RequiredArgsConstructor
public class SchemePortfolioController {

    private final SchemePortfolioService service;

    public record ImportRequest(String schemeCode, LocalDate asOf, String csv, String source) {}

    @PostMapping("/import")
    public ResponseEntity<SchemePortfolioService.ImportResult> importDisclosure(@RequestBody ImportRequest req) {
        SchemePortfolioService.ImportResult r = service.importDisclosure(req.schemeCode(), req.asOf(), req.csv(), req.source());
        return r.error() == null ? ResponseEntity.ok(r) : ResponseEntity.badRequest().body(r);
    }

    @GetMapping("/{schemeCode}")
    public ResponseEntity<SchemePortfolioService.Disclosure> disclosure(@PathVariable String schemeCode) {
        return service.latest(schemeCode).map(ResponseEntity::ok).orElse(ResponseEntity.noContent().build());
    }

    /** Pairwise overlap of the given schemes, or of the user's held funds when none are given. */
    @GetMapping("/overlap")
    public ResponseEntity<SchemePortfolioService.Matrix> overlap(@AuthenticationPrincipal User user,
                                                                 @RequestParam(required = false) String codes) {
        List<String> list = codes != null && !codes.isBlank() ? Arrays.asList(codes.split(","))
                : user == null ? List.of() : service.heldSchemeCodes(user.getId());
        return ResponseEntity.ok(service.matrix(list, LocalDate.now()));
    }
}

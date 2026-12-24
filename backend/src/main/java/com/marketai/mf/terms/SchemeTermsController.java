package com.marketai.mf.terms;

import com.marketai.auth.entity.User;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Exit load and tax type per scheme, entered by the user from the scheme's documents. */
@RestController
@RequestMapping("/api/mf/terms")
@RequiredArgsConstructor
public class SchemeTermsController {

    private final SchemeTermsService service;

    @GetMapping
    public ResponseEntity<List<SchemeTermsService.View>> held(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(service.held(user.getId()));
    }

    @GetMapping("/{schemeCode}")
    public ResponseEntity<SchemeTermsService.View> one(@AuthenticationPrincipal User user, @PathVariable String schemeCode) {
        return ResponseEntity.ok(service.view(user.getId(), schemeCode));
    }

    @PutMapping("/{schemeCode}")
    public ResponseEntity<SchemeTermsService.View> save(@AuthenticationPrincipal User user, @PathVariable String schemeCode,
                                                        @RequestBody SchemeTermsService.Update body) {
        return ResponseEntity.ok(service.save(user.getId(), schemeCode, body));
    }
}

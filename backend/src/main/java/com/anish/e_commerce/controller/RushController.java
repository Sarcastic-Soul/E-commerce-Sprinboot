package com.anish.e_commerce.controller;

import com.anish.e_commerce.dto.RushResult;
import com.anish.e_commerce.service.RushService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The public Rush demo. Open to everyone; RateLimitFilter limits runs per visitor. */
@RestController
@RequestMapping("/api/rush")
@RequiredArgsConstructor
public class RushController {

    private final RushService rushService;

    @PostMapping
    public ResponseEntity<RushResult> run() {
        return ResponseEntity.ok(rushService.run());
    }

    /** The last finished run, or 204 if there has not been one. */
    @GetMapping("/latest")
    public ResponseEntity<RushResult> latest() {
        return rushService.latest().map(ResponseEntity::ok).orElse(ResponseEntity.noContent().build());
    }
}

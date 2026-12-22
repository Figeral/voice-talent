package com.voicetalent.backend.web;

import com.voicetalent.backend.service.Phase2ScoringService;
import com.voicetalent.backend.web.dto.Phase2AdvanceResponse;
import com.voicetalent.backend.web.dto.Phase2StandingItem;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.security.Principal;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/phase2")
@Tag(name = "Phase 2 Admin & Standings", description = "Combined 60% public / 40% jury standings and Top-25 qualification")
@SecurityRequirement(name = "basicAuth")
public class Phase2AdminController {

  private final Phase2ScoringService scoringService;

  public Phase2AdminController(Phase2ScoringService scoringService) {
    this.scoringService = scoringService;
  }

  @GetMapping("/standings")
  public ResponseEntity<List<Phase2StandingItem>> getStandings() {
    return ResponseEntity.ok(scoringService.getStandings());
  }

  @PostMapping("/advance")
  public ResponseEntity<Phase2AdvanceResponse> advanceTopCandidates(Principal principal) {
    String actor = principal != null ? principal.getName() : "admin";
    return ResponseEntity.ok(scoringService.advanceTopCandidates(actor));
  }
}

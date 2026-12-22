package com.voicetalent.backend.web;

import com.voicetalent.backend.service.CandidateShowcaseService;
import com.voicetalent.backend.web.dto.PublicCandidateDetail;
import com.voicetalent.backend.web.dto.PublicCandidateSummary;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/candidates")
@Tag(name = "Candidates Showcase", description = "Public showcase of the 40 selected candidates and their confirmed vote counts")
public class CandidateController {

  private final CandidateShowcaseService showcaseService;

  public CandidateController(CandidateShowcaseService showcaseService) {
    this.showcaseService = showcaseService;
  }

  @GetMapping
  public ResponseEntity<List<PublicCandidateSummary>> listCandidates(
      @RequestParam(required = false) String genre,
      @RequestParam(required = false) String q,
      @RequestParam(required = false, defaultValue = "dossier") String sort
  ) {
    return ResponseEntity.ok(showcaseService.listSelectedCandidates(genre, q, sort));
  }

  @GetMapping("/{id}")
  public ResponseEntity<PublicCandidateDetail> getCandidate(@PathVariable UUID id) {
    return ResponseEntity.ok(showcaseService.getSelectedCandidate(id));
  }
}

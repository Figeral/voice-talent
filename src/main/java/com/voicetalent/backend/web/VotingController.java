package com.voicetalent.backend.web;

import com.voicetalent.backend.service.VotingService;
import com.voicetalent.backend.web.dto.VoteInitiateRequest;
import com.voicetalent.backend.web.dto.VoteInitiateResponse;
import com.voicetalent.backend.web.dto.VoteStatusResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Voting & Payments", description = "Public paid voting (100 XAF/vote, min 10 votes) via Tranzak Mobile Money")
public class VotingController {

  private final VotingService votingService;

  public VotingController(VotingService votingService) {
    this.votingService = votingService;
  }

  @PostMapping("/api/votes")
  public ResponseEntity<VoteInitiateResponse> initiateVote(
      @Valid @RequestBody VoteInitiateRequest request
  ) {
    return ResponseEntity.status(HttpStatus.CREATED).body(votingService.initiateVote(request));
  }

  @GetMapping("/api/votes/{paymentId}")
  public ResponseEntity<VoteStatusResponse> getVoteStatus(@PathVariable UUID paymentId) {
    return ResponseEntity.ok(votingService.getVoteStatus(paymentId));
  }

  @PostMapping("/api/payments/webhook/tranzak")
  public ResponseEntity<Map<String, String>> tranzakWebhook(
      @RequestHeader(value = "Authorization", required = false) String authHeader,
      @RequestBody Map<String, Object> payload
  ) {
    votingService.handleTranzakWebhook(authHeader, payload);
    return ResponseEntity.ok(Map.of("status", "ok"));
  }
}

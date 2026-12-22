package com.voicetalent.backend.service;

import com.voicetalent.backend.config.AppProperties;
import com.voicetalent.backend.domain.CandidateApplication;
import com.voicetalent.backend.domain.RegistrationStatus;
import com.voicetalent.backend.domain.VotePayment;
import com.voicetalent.backend.domain.VotePaymentStatus;
import com.voicetalent.backend.exception.ApiException;
import com.voicetalent.backend.repository.CandidateApplicationRepository;
import com.voicetalent.backend.repository.VotePaymentRepository;
import com.voicetalent.backend.web.dto.VoteInitiateRequest;
import com.voicetalent.backend.web.dto.VoteInitiateResponse;
import com.voicetalent.backend.web.dto.VoteStatusResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class VotingService {

  private static final Logger log = LoggerFactory.getLogger(VotingService.class);

  private final AppProperties props;
  private final Clock clock;
  private final CandidateApplicationRepository appRepo;
  private final VotePaymentRepository voteRepo;
  private final TranzakGateway tranzakGateway;

  public VotingService(
      AppProperties props,
      Clock clock,
      CandidateApplicationRepository appRepo,
      VotePaymentRepository voteRepo,
      TranzakGateway tranzakGateway
  ) {
    this.props = props;
    this.clock = clock;
    this.appRepo = appRepo;
    this.voteRepo = voteRepo;
    this.tranzakGateway = tranzakGateway;
  }

  @Transactional
  public VoteInitiateResponse initiateVote(VoteInitiateRequest req) {
    if (!props.voting().enabled()) {
      throw new ApiException(HttpStatus.FORBIDDEN, "Les votes sont actuellement fermés.");
    }
    Instant now = clock.instant();
    if (props.voting().enforceWindow()) {
      if (now.isBefore(props.voting().opensAt().toInstant())) {
        throw new ApiException(HttpStatus.FORBIDDEN, "Les votes ne sont pas encore ouverts.");
      }
      if (now.isAfter(props.voting().closesAt().toInstant())) {
        throw new ApiException(HttpStatus.FORBIDDEN, "Les votes sont clos.");
      }
    }

    int minVotes = props.voting().minVotes();
    if (req.voteCount() < minVotes) {
      throw new ApiException(HttpStatus.BAD_REQUEST,
          "Le nombre minimum de votes est de " + minVotes + ".",
          Map.of("voteCount", "Minimum " + minVotes + " votes requis"));
    }

    String normalizedE164 = PhoneNormalizer.normalize(req.payerPhone())
        .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST,
            "Numéro mobile camerounais attendu (ex. 6 71 23 45 67)",
            Map.of("payerPhone", "Numéro mobile camerounais attendu")));
    String tranzakPhone = normalizedE164.startsWith("+") ? normalizedE164.substring(1) : normalizedE164;

    CandidateApplication candidate = appRepo.findByIdAndStatus(req.candidateId(), RegistrationStatus.selected)
        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Candidat introuvable ou non retenu."));

    int unitPrice = props.voting().unitPriceXaf();
    int amountXaf = Math.multiplyExact(req.voteCount(), unitPrice);
    String mchRef = "VT-VOTE-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    String description = "Vote Voice Talent - " + CandidateShowcaseService.displayName(candidate)
        + " (" + req.voteCount() + " votes)";

    String requestId = tranzakGateway.createMobileWalletCharge(tranzakPhone, mchRef, amountXaf, description);

    UUID paymentId = UUID.randomUUID();
    VotePayment payment = new VotePayment(
        paymentId,
        candidate.getId(),
        req.voteCount(),
        unitPrice,
        amountXaf,
        tranzakPhone,
        mchRef,
        requestId,
        VotePaymentStatus.PENDING,
        now
    );
    voteRepo.save(payment);

    return new VoteInitiateResponse(
        payment.getId(),
        payment.getMchTransactionRef(),
        payment.getStatus(),
        payment.getVoteCount(),
        payment.getAmountXaf()
    );
  }

  @Transactional(readOnly = true)
  public VoteStatusResponse getVoteStatus(UUID paymentId) {
    VotePayment p = voteRepo.findById(paymentId)
        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Paiement introuvable."));

    return new VoteStatusResponse(
        p.getId(),
        p.getApplicationId(),
        p.getMchTransactionRef(),
        p.getStatus(),
        p.getVoteCount(),
        p.getAmountXaf(),
        p.getCreatedAt(),
        p.getConfirmedAt()
    );
  }

  @Transactional
  public void handleTranzakWebhook(String authHeader, Map<String, Object> payload) {
    verifyWebhookAuthKey(authHeader, payload);

    Map<?, ?> resource = payload.get("resource") instanceof Map<?, ?> r ? r : payload;
    String requestId = resource.get("requestId") != null ? String.valueOf(resource.get("requestId")) : null;
    String mchRef = resource.get("mchTransactionRef") != null ? String.valueOf(resource.get("mchTransactionRef")) : null;
    String rawStatus = resource.get("status") != null ? String.valueOf(resource.get("status")) : null;

    Optional<VotePayment> found = Optional.empty();
    if (requestId != null && !requestId.isBlank()) {
      found = voteRepo.findByTranzakRequestId(requestId);
    }
    if (found.isEmpty() && mchRef != null && !mchRef.isBlank()) {
      found = voteRepo.findByMchTransactionRef(mchRef);
    }
    if (found.isEmpty()) {
      log.warn("Tranzak webhook for unknown payment: requestId={}, mchRef={}", requestId, mchRef);
      return;
    }

    String failureReason = resource.get("errorMessage") != null
        ? String.valueOf(resource.get("errorMessage"))
        : null;
    applyTranzakStatus(found.get().getId(), rawStatus, failureReason);
  }

  @Transactional
  public void applyTranzakStatus(UUID paymentId, String rawStatus, String failureReason) {
    VotePayment payment = voteRepo.findByIdForUpdate(paymentId).orElse(null);
    if (payment == null || payment.getStatus() != VotePaymentStatus.PENDING) {
      return; // Idempotent guard
    }

    VotePaymentStatus mapped = mapTranzakStatus(rawStatus);
    if (mapped == VotePaymentStatus.PENDING) {
      return;
    }

    payment.setStatus(mapped);
    if (mapped == VotePaymentStatus.SUCCESS) {
      payment.setConfirmedAt(clock.instant());
    } else if (failureReason != null && !failureReason.isBlank()) {
      payment.setFailureReason(failureReason);
    }
    voteRepo.save(payment);
  }

  @Scheduled(fixedDelay = 30_000)
  public void syncPendingPayments() {
    if (!props.voting().enabled()
        || props.tranzak().appId() == null
        || props.tranzak().appId().isBlank()) {
      return;
    }
    Instant cutoff = clock.instant().minus(24, ChronoUnit.HOURS);
    List<VotePayment> pending = voteRepo
        .findByStatusAndTranzakRequestIdIsNotNullAndCreatedAtAfter(VotePaymentStatus.PENDING, cutoff);

    for (VotePayment p : pending) {
      try {
        String status = tranzakGateway.checkTransactionStatus(p.getTranzakRequestId());
        applyTranzakStatus(p.getId(), status, null);
      } catch (Exception ex) {
        log.warn("Error syncing pending payment {}: {}", p.getId(), ex.getMessage());
      }
    }
  }

  private void verifyWebhookAuthKey(String authHeader, Map<String, Object> payload) {
    String expected = props.tranzak().webhookAuthKey();
    if (expected == null || expected.isBlank() || "your_generated_auth_key_here".equals(expected)) {
      return;
    }

    String incoming = null;
    if (payload.get("authKey") != null) {
      incoming = String.valueOf(payload.get("authKey"));
    } else if (payload.get("links") instanceof Map<?, ?> links && links.get("authKey") != null) {
      incoming = String.valueOf(links.get("authKey"));
    } else if (authHeader != null && !authHeader.isBlank()) {
      incoming = authHeader.startsWith("Bearer ") ? authHeader.substring(7).trim() : authHeader.trim();
    }

    if (incoming == null || !MessageDigest.isEqual(
        expected.getBytes(StandardCharsets.UTF_8),
        incoming.getBytes(StandardCharsets.UTF_8))) {
      throw new ApiException(HttpStatus.FORBIDDEN, "Clé webhook invalide.");
    }
  }

  private static VotePaymentStatus mapTranzakStatus(String raw) {
    if (raw == null) {
      return VotePaymentStatus.PENDING;
    }
    return switch (raw.trim().toUpperCase()) {
      case "SUCCESSFUL", "SUCCESS", "COMPLETED" -> VotePaymentStatus.SUCCESS;
      case "FAILED", "FAILURE", "REJECTED", "CANCELLED" -> VotePaymentStatus.FAILED;
      default -> VotePaymentStatus.PENDING;
    };
  }
}

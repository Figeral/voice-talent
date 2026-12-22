package com.voicetalent.backend.service;

import com.voicetalent.backend.config.AppProperties;
import com.voicetalent.backend.domain.ApplicationReview;
import com.voicetalent.backend.domain.ApplicationStatusHistory;
import com.voicetalent.backend.domain.CandidateApplication;
import com.voicetalent.backend.domain.RegistrationStatus;
import com.voicetalent.backend.repository.ApplicationReviewRepository;
import com.voicetalent.backend.repository.ApplicationStatusHistoryRepository;
import com.voicetalent.backend.repository.CandidateApplicationRepository;
import com.voicetalent.backend.repository.VotePaymentRepository;
import com.voicetalent.backend.web.dto.Phase2AdvanceResponse;
import com.voicetalent.backend.web.dto.Phase2StandingItem;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Phase2ScoringService {

  private final AppProperties props;
  private final Clock clock;
  private final CandidateApplicationRepository appRepo;
  private final VotePaymentRepository voteRepo;
  private final ApplicationReviewRepository reviewRepo;
  private final ApplicationStatusHistoryRepository historyRepo;

  public Phase2ScoringService(
      AppProperties props,
      Clock clock,
      CandidateApplicationRepository appRepo,
      VotePaymentRepository voteRepo,
      ApplicationReviewRepository reviewRepo,
      ApplicationStatusHistoryRepository historyRepo
  ) {
    this.props = props;
    this.clock = clock;
    this.appRepo = appRepo;
    this.voteRepo = voteRepo;
    this.reviewRepo = reviewRepo;
    this.historyRepo = historyRepo;
  }

  @Transactional(readOnly = true)
  public List<Phase2StandingItem> getStandings() {
    List<CandidateApplication> selected = appRepo.findByStatusOrderByDossierNoAsc(RegistrationStatus.selected);
    if (selected.isEmpty()) {
      return List.of();
    }

    Map<UUID, Long> votesByApp = new HashMap<>();
    for (Object[] row : voteRepo.sumConfirmedVotesByApplication()) {
      votesByApp.put((UUID) row[0], ((Number) row[1]).longValue());
    }

    long maxVotes = selected.stream()
        .mapToLong(a -> votesByApp.getOrDefault(a.getId(), 0L))
        .max()
        .orElse(0L);

    Map<UUID, List<ApplicationReview>> reviewsByApp = new HashMap<>();
    for (ApplicationReview r : reviewRepo.findAll()) {
      reviewsByApp.computeIfAbsent(r.getApplicationId(), k -> new ArrayList<>()).add(r);
    }

    record ScoredCandidate(
        CandidateApplication app,
        long votes,
        double publicScore,
        double juryScore,
        double finalScore
    ) {}

    List<ScoredCandidate> scored = new ArrayList<>();
    for (CandidateApplication a : selected) {
      long votes = votesByApp.getOrDefault(a.getId(), 0L);
      double publicScore = maxVotes > 0 ? (votes / (double) maxVotes) * 100.0 : 0.0;
      List<ApplicationReview> reviews = reviewsByApp.getOrDefault(a.getId(), List.of());
      double juryScore = reviews.isEmpty()
          ? 0.0
          : reviews.stream().mapToInt(ApplicationReview::getScore).average().orElse(0.0);
      double finalScore = (0.60 * publicScore) + (0.40 * juryScore);
      scored.add(new ScoredCandidate(a, votes, round2(publicScore), round2(juryScore), round2(finalScore)));
    }

    scored.sort(Comparator
        .comparingDouble(ScoredCandidate::finalScore).reversed()
        .thenComparing(Comparator.comparingDouble(ScoredCandidate::juryScore).reversed())
        .thenComparing(Comparator.comparingLong(ScoredCandidate::votes).reversed())
        .thenComparing(sc -> sc.app().getDossierNo()));

    int qualifyingCount = props.voting().qualifyingCount();
    List<Phase2StandingItem> standings = new ArrayList<>(scored.size());
    for (int i = 0; i < scored.size(); i++) {
      int rank = i + 1;
      ScoredCandidate sc = scored.get(i);
      standings.add(new Phase2StandingItem(
          rank,
          sc.app().getId(),
          sc.app().getDossierNo(),
          CandidateShowcaseService.displayName(sc.app()),
          sc.votes(),
          sc.publicScore(),
          sc.juryScore(),
          sc.finalScore(),
          rank <= qualifyingCount,
          sc.app().isQualifiedRound2()
      ));
    }
    return standings;
  }

  @Transactional
  public Phase2AdvanceResponse advanceTopCandidates(String actor) {
    List<Phase2StandingItem> standings = getStandings();
    int qualifyingCount = props.voting().qualifyingCount();
    Instant now = clock.instant();

    Set<UUID> topIds = new HashSet<>();
    for (Phase2StandingItem item : standings) {
      if (item.rank() <= qualifyingCount) {
        topIds.add(item.candidateId());
      }
    }

    List<CandidateApplication> selected = appRepo.findByStatusOrderByDossierNoAsc(RegistrationStatus.selected);
    for (CandidateApplication app : selected) {
      boolean shouldQualify = topIds.contains(app.getId());
      if (app.isQualifiedRound2() != shouldQualify) {
        app.setQualifiedRound2(shouldQualify);
        app.setRound2QualifiedAt(shouldQualify ? now : null);
        appRepo.save(app);

        historyRepo.save(new ApplicationStatusHistory(
            UUID.randomUUID(),
            app.getId(),
            app.getStatus(),
            app.getStatus(),
            actor,
            shouldQualify
                ? "Qualifié(e) pour le tour suivant (Top " + qualifyingCount + ")"
                : "Retiré(e) de la qualification tour 2",
            now
        ));
      }
    }

    List<Phase2StandingItem> qualified = getStandings().stream()
        .filter(Phase2StandingItem::qualifiedRound2)
        .toList();

    return new Phase2AdvanceResponse(qualified.size(), now, qualified);
  }

  private static double round2(double value) {
    return Math.round(value * 100.0) / 100.0;
  }
}

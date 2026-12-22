package com.voicetalent.backend.service;

import com.voicetalent.backend.domain.CandidateApplication;
import com.voicetalent.backend.domain.MediaUpload;
import com.voicetalent.backend.domain.RegistrationStatus;
import com.voicetalent.backend.exception.ApiException;
import com.voicetalent.backend.repository.CandidateApplicationRepository;
import com.voicetalent.backend.repository.MediaUploadRepository;
import com.voicetalent.backend.repository.VotePaymentRepository;
import com.voicetalent.backend.web.dto.PublicCandidateDetail;
import com.voicetalent.backend.web.dto.PublicCandidateSummary;
import com.voicetalent.backend.web.dto.RegistrationRequest;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CandidateShowcaseService {

  private final CandidateApplicationRepository appRepo;
  private final MediaUploadRepository uploadRepo;
  private final VotePaymentRepository voteRepo;
  private final StorageService storageService;

  public CandidateShowcaseService(
      CandidateApplicationRepository appRepo,
      MediaUploadRepository uploadRepo,
      VotePaymentRepository voteRepo,
      StorageService storageService
  ) {
    this.appRepo = appRepo;
    this.uploadRepo = uploadRepo;
    this.voteRepo = voteRepo;
    this.storageService = storageService;
  }

  @Transactional(readOnly = true)
  public List<PublicCandidateSummary> listSelectedCandidates(String genre, String query, String sort) {
    String g = genre == null ? "" : genre.trim().toLowerCase();
    String q = query == null ? "" : query.trim().toLowerCase();

    Map<UUID, Long> votesByApp = loadConfirmedVoteCounts();

    var stream = appRepo.findByStatusOrderByDossierNoAsc(RegistrationStatus.selected).stream()
        .filter(a -> g.isEmpty() || a.getMusicGenre().toLowerCase().contains(g))
        .filter(a -> q.isEmpty()
            || displayName(a).toLowerCase().contains(q)
            || a.getDossierNo().toLowerCase().contains(q)
            || a.getSongTitle().toLowerCase().contains(q)
            || a.getMusicGenre().toLowerCase().contains(q))
        .map(a -> new PublicCandidateSummary(
            a.getId(),
            a.getDossierNo(),
            displayName(a),
            a.getMusicGenre(),
            a.getSongTitle(),
            resolveSignedReadUrl(a.getPhotoUploadId()),
            votesByApp.getOrDefault(a.getId(), 0L),
            a.isQualifiedRound2()
        ));

    if ("votes".equalsIgnoreCase(sort)) {
      return stream
          .sorted(Comparator.comparingLong(PublicCandidateSummary::confirmedVotes).reversed()
              .thenComparing(PublicCandidateSummary::dossierNo))
          .toList();
    }
    return stream.toList();
  }

  @Transactional(readOnly = true)
  public PublicCandidateDetail getSelectedCandidate(UUID id) {
    CandidateApplication app = appRepo.findByIdAndStatus(id, RegistrationStatus.selected)
        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Candidat introuvable."));

    long votes = voteRepo.sumConfirmedVotesForApplication(id);
    return new PublicCandidateDetail(
        app.getId(),
        app.getDossierNo(),
        displayName(app),
        app.getMusicGenre(),
        app.getSongTitle(),
        app.getMusicBackground(),
        new RegistrationRequest.SocialLinks(
            app.getFacebookUrl(),
            app.getInstagramUrl(),
            app.getTiktokUrl(),
            app.getYoutubeUrl()
        ),
        resolveSignedReadUrl(app.getPhotoUploadId()),
        resolveSignedReadUrl(app.getPresentationUploadId()),
        votes,
        app.isQualifiedRound2()
    );
  }

  private Map<UUID, Long> loadConfirmedVoteCounts() {
    Map<UUID, Long> counts = new HashMap<>();
    for (Object[] row : voteRepo.sumConfirmedVotesByApplication()) {
      counts.put((UUID) row[0], ((Number) row[1]).longValue());
    }
    return counts;
  }

  private String resolveSignedReadUrl(UUID uploadId) {
    return uploadRepo.findById(uploadId)
        .map(MediaUpload::getStoragePath)
        .map(path -> storageService.createSignedReadUrl(uploadId, path))
        .orElse(null);
  }

  public static String displayName(CandidateApplication a) {
    return (a.getStageName() != null && !a.getStageName().isBlank())
        ? a.getStageName()
        : a.getFirstName();
  }
}

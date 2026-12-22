package com.voicetalent.backend.web.dto;

import java.util.UUID;

public record Phase2StandingItem(
    int rank,
    UUID candidateId,
    String dossierNo,
    String displayName,
    long confirmedVotes,
    double publicScore,
    double juryScore,
    double finalScore,
    boolean qualifiedPreview,
    boolean qualifiedRound2
) {}

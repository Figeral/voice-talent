package com.voicetalent.backend.web.dto;

import java.util.UUID;

public record PublicCandidateSummary(
    UUID id,
    String dossierNo,
    String displayName,
    String musicGenre,
    String songTitle,
    String photoUrl,
    long confirmedVotes,
    boolean qualifiedRound2
) {}

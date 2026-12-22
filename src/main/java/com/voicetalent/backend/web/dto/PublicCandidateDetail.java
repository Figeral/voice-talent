package com.voicetalent.backend.web.dto;

import java.util.UUID;

public record PublicCandidateDetail(
    UUID id,
    String dossierNo,
    String displayName,
    String musicGenre,
    String songTitle,
    String musicBackground,
    RegistrationRequest.SocialLinks socialLinks,
    String photoUrl,
    String presentationUrl,
    long confirmedVotes,
    boolean qualifiedRound2
) {}

package com.voicetalent.backend.web.dto;

import java.time.Instant;
import java.util.List;

public record Phase2AdvanceResponse(
    int qualifiedCount,
    Instant advancedAt,
    List<Phase2StandingItem> qualifiedCandidates
) {}

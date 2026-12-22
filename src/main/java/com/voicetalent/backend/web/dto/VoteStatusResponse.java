package com.voicetalent.backend.web.dto;

import com.voicetalent.backend.domain.VotePaymentStatus;
import java.time.Instant;
import java.util.UUID;

public record VoteStatusResponse(
    UUID paymentId,
    UUID candidateId,
    String mchTransactionRef,
    VotePaymentStatus status,
    int voteCount,
    int amountXaf,
    Instant createdAt,
    Instant confirmedAt
) {}

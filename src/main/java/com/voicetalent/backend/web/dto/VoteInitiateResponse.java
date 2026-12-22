package com.voicetalent.backend.web.dto;

import com.voicetalent.backend.domain.VotePaymentStatus;
import java.util.UUID;

public record VoteInitiateResponse(
    UUID paymentId,
    String mchTransactionRef,
    VotePaymentStatus status,
    int voteCount,
    int amountXaf
) {}

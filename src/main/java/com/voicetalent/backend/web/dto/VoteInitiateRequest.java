package com.voicetalent.backend.web.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record VoteInitiateRequest(
    @NotNull(message = "Candidat requis")
    UUID candidateId,

    @Min(value = 10, message = "Minimum 10 votes requis")
    int voteCount,

    @NotBlank(message = "Numéro Mobile Money requis")
    String payerPhone
) {}

package com.voicetalent.backend;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.voicetalent.backend.domain.ApplicationReview;
import com.voicetalent.backend.domain.CandidateApplication;
import com.voicetalent.backend.domain.Gender;
import com.voicetalent.backend.domain.RegistrationStatus;
import com.voicetalent.backend.repository.ApplicationReviewRepository;
import com.voicetalent.backend.repository.CandidateApplicationRepository;
import com.voicetalent.backend.repository.VotePaymentRepository;
import com.voicetalent.backend.service.TranzakGateway;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "app.voting.enabled=true",
    "app.voting.enforce-window=true",
    "app.voting.opens-at=2026-12-12T00:00:00+01:00",
    "app.voting.closes-at=2026-12-27T23:59:59+01:00",
    "app.tranzak.webhook-auth-key=test-webhook-secret"
})
class Phase2VotingAndStandingsIntegrationTest {

  @TestConfiguration
  static class Phase2TestConfig {
    @Bean
    @Primary
    Clock phase2Clock() {
      return Clock.fixed(Instant.parse("2026-12-15T12:00:00Z"), ZoneOffset.UTC);
    }

    @Bean
    @Primary
    TranzakGateway stubTranzakGateway() {
      return new TranzakGateway() {
        @Override
        public String createMobileWalletCharge(
            String mobileWalletNumber, String mchTransactionRef, int amountXaf, String description) {
          if (!mobileWalletNumber.startsWith("2376")) {
            throw new IllegalArgumentException("Expected 2376... phone");
          }
          return "REQ-" + mchTransactionRef;
        }

        @Override
        public String checkTransactionStatus(String requestId) {
          return "PENDING";
        }
      };
    }
  }

  @Autowired MockMvc mockMvc;
  @Autowired ObjectMapper objectMapper;
  @Autowired CandidateApplicationRepository appRepo;
  @Autowired ApplicationReviewRepository reviewRepo;
  @Autowired VotePaymentRepository voteRepo;

  private List<CandidateApplication> selectedCandidates;
  private CandidateApplication nonSelectedCandidate;

  @BeforeEach
  void setUp() {
    voteRepo.deleteAll();
    reviewRepo.deleteAll();
    appRepo.deleteAll();

    selectedCandidates = new ArrayList<>();
    for (int i = 1; i <= 30; i++) {
      CandidateApplication c = new CandidateApplication(
          UUID.randomUUID(),
          String.format("VT-2026-%04d", i),
          "Nom" + i,
          "Prenom" + i,
          "Star" + i,
          LocalDate.of(2000, 1, 1),
          i % 2 == 0 ? Gender.female : Gender.male,
          String.format("+23767000%04d", i),
          "star" + i + "@example.com",
          "Douala",
          "Akwa",
          "Contact" + i,
          String.format("+23769000%04d", i),
          UUID.randomUUID(),
          "Afrobeat",
          "Song " + i,
          "Background " + i,
          null, null, null, null,
          UUID.randomUUID(),
          true,
          RegistrationStatus.selected,
          Instant.parse("2026-11-26T10:00:00Z")
      );
      selectedCandidates.add(appRepo.save(c));

      reviewRepo.save(new ApplicationReview(
          UUID.randomUUID(),
          c.getId(),
          "jury1",
          50 + i, // scores 51..80
          "Note " + i,
          Instant.parse("2026-12-01T10:00:00Z")
      ));
    }

    nonSelectedCandidate = appRepo.save(new CandidateApplication(
        UUID.randomUUID(),
        "VT-2026-0099",
        "Hidden",
        "User",
        "HiddenStar",
        LocalDate.of(2000, 1, 1),
        Gender.male,
        "+237679999999",
        "hidden@example.com",
        "Douala",
        "Bonamoussadi",
        "Contact",
        "+237699999999",
        UUID.randomUUID(),
        "Jazz",
        "Hidden Song",
        "Hidden bg",
        null, null, null, null,
        UUID.randomUUID(),
        true,
        RegistrationStatus.received,
        Instant.parse("2026-11-26T10:00:00Z")
    ));
  }

  @Test
  void publicShowcaseListsOnlySelectedWithoutPrivateFields() throws Exception {
    mockMvc.perform(get("/api/candidates"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$", hasSize(30)))
        .andExpect(content().string(not(containsString("star1@example.com"))))
        .andExpect(content().string(not(containsString("+237670000001"))))
        .andExpect(content().string(not(containsString("HiddenStar"))));

    mockMvc.perform(get("/api/candidates/" + nonSelectedCandidate.getId()))
        .andExpect(status().isNotFound());
  }

  @Test
  void votingFlowWebhookIdempotencyAndTop25Qualification() throws Exception {
    UUID targetId = selectedCandidates.get(0).getId();

    // 1. Rejects fewer than 10 votes
    mockMvc.perform(post("/api/votes")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"candidateId":"%s","voteCount":5,"payerPhone":"6 71 23 45 67"}
                """.formatted(targetId)))
        .andExpect(status().isBadRequest());

    // 2. Rejects non-selected candidate
    mockMvc.perform(post("/api/votes")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"candidateId":"%s","voteCount":10,"payerPhone":"6 71 23 45 67"}
                """.formatted(nonSelectedCandidate.getId())))
        .andExpect(status().isNotFound());

    // 3. Initiates valid 15-vote charge (1500 XAF)
    MvcResult initRes = mockMvc.perform(post("/api/votes")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"candidateId":"%s","voteCount":15,"payerPhone":"6 71 23 45 67"}
                """.formatted(targetId)))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.status", is("PENDING")))
        .andExpect(jsonPath("$.amountXaf", is(1500)))
        .andExpect(jsonPath("$.voteCount", is(15)))
        .andReturn();

    JsonNode initJson = objectMapper.readTree(initRes.getResponse().getContentAsString());
    String paymentId = initJson.get("paymentId").asString();
    String mchRef = initJson.get("mchTransactionRef").asString();

    // 4. Rejects webhook with invalid authKey
    mockMvc.perform(post("/api/payments/webhook/tranzak")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"authKey":"wrong","resource":{"mchTransactionRef":"%s","status":"SUCCESSFUL"}}
                """.formatted(mchRef)))
        .andExpect(status().isForbidden());

    // 5. Valid webhook confirms votes; duplicate webhook is idempotent
    String validWebhook = """
        {"authKey":"test-webhook-secret","resource":{"requestId":"REQ-%s","mchTransactionRef":"%s","status":"SUCCESSFUL"}}
        """.formatted(mchRef, mchRef);

    mockMvc.perform(post("/api/payments/webhook/tranzak")
            .contentType(MediaType.APPLICATION_JSON)
            .content(validWebhook))
        .andExpect(status().isOk());

    mockMvc.perform(post("/api/payments/webhook/tranzak")
            .contentType(MediaType.APPLICATION_JSON)
            .content(validWebhook))
        .andExpect(status().isOk());

    mockMvc.perform(get("/api/votes/" + paymentId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status", is("SUCCESS")));

    mockMvc.perform(get("/api/candidates/" + targetId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.confirmedVotes", is(15)));

    // 6. Admin standings & advance top 25
    mockMvc.perform(get("/api/admin/phase2/standings"))
        .andExpect(status().isUnauthorized());

    mockMvc.perform(get("/api/admin/phase2/standings")
            .with(httpBasic("admin", "changeme123")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$", hasSize(30)))
        .andExpect(jsonPath("$[0].candidateId", is(targetId.toString())))
        .andExpect(jsonPath("$[0].qualifiedPreview", is(true)))
        .andExpect(jsonPath("$[24].qualifiedPreview", is(true)))
        .andExpect(jsonPath("$[25].qualifiedPreview", is(false)));

    mockMvc.perform(post("/api/admin/phase2/advance")
            .with(httpBasic("admin", "changeme123")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.qualifiedCount", is(25)))
        .andExpect(jsonPath("$.qualifiedCandidates", hasSize(25)));
  }
}

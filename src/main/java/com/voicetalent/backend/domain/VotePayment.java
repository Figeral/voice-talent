package com.voicetalent.backend.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "vote_payments")
public class VotePayment {

  @Id
  private UUID id;

  @Column(nullable = false)
  private UUID applicationId;

  @Column(nullable = false)
  private int voteCount;

  @Column(nullable = false)
  private int unitPriceXaf;

  @Column(nullable = false)
  private int amountXaf;

  @Column(nullable = false, length = 20)
  private String payerPhone;

  @Column(nullable = false, unique = true, length = 64)
  private String mchTransactionRef;

  @Column(unique = true, length = 128)
  private String tranzakRequestId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private VotePaymentStatus status;

  @Column(length = 500)
  private String failureReason;

  @Column(nullable = false)
  private Instant createdAt;

  private Instant confirmedAt;

  @Version
  private long version;

  protected VotePayment() {}

  public VotePayment(
      UUID id,
      UUID applicationId,
      int voteCount,
      int unitPriceXaf,
      int amountXaf,
      String payerPhone,
      String mchTransactionRef,
      String tranzakRequestId,
      VotePaymentStatus status,
      Instant createdAt
  ) {
    this.id = id;
    this.applicationId = applicationId;
    this.voteCount = voteCount;
    this.unitPriceXaf = unitPriceXaf;
    this.amountXaf = amountXaf;
    this.payerPhone = payerPhone;
    this.mchTransactionRef = mchTransactionRef;
    this.tranzakRequestId = tranzakRequestId;
    this.status = status;
    this.createdAt = createdAt;
  }

  public UUID getId() { return id; }
  public UUID getApplicationId() { return applicationId; }
  public int getVoteCount() { return voteCount; }
  public int getUnitPriceXaf() { return unitPriceXaf; }
  public int getAmountXaf() { return amountXaf; }
  public String getPayerPhone() { return payerPhone; }
  public String getMchTransactionRef() { return mchTransactionRef; }
  public String getTranzakRequestId() { return tranzakRequestId; }
  public void setTranzakRequestId(String tranzakRequestId) { this.tranzakRequestId = tranzakRequestId; }
  public VotePaymentStatus getStatus() { return status; }
  public void setStatus(VotePaymentStatus status) { this.status = status; }
  public String getFailureReason() { return failureReason; }
  public void setFailureReason(String failureReason) { this.failureReason = failureReason; }
  public Instant getCreatedAt() { return createdAt; }
  public Instant getConfirmedAt() { return confirmedAt; }
  public void setConfirmedAt(Instant confirmedAt) { this.confirmedAt = confirmedAt; }
}

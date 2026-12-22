package com.voicetalent.backend.repository;

import com.voicetalent.backend.domain.VotePayment;
import com.voicetalent.backend.domain.VotePaymentStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface VotePaymentRepository extends JpaRepository<VotePayment, UUID> {
  Optional<VotePayment> findByMchTransactionRef(String mchTransactionRef);
  Optional<VotePayment> findByTranzakRequestId(String tranzakRequestId);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select v from VotePayment v where v.id = :id")
  Optional<VotePayment> findByIdForUpdate(@Param("id") UUID id);

  List<VotePayment> findByStatusAndTranzakRequestIdIsNotNullAndCreatedAtAfter(
      VotePaymentStatus status, Instant createdAfter);

  @Query("select v.applicationId, coalesce(sum(v.voteCount), 0) from VotePayment v "
      + "where v.status = com.voicetalent.backend.domain.VotePaymentStatus.SUCCESS "
      + "group by v.applicationId")
  List<Object[]> sumConfirmedVotesByApplication();

  @Query("select coalesce(sum(v.voteCount), 0) from VotePayment v "
      + "where v.applicationId = :appId "
      + "and v.status = com.voicetalent.backend.domain.VotePaymentStatus.SUCCESS")
  long sumConfirmedVotesForApplication(@Param("appId") UUID appId);
}

package com.voicetalent.backend.service;

public interface TranzakGateway {
  String createMobileWalletCharge(
      String mobileWalletNumber,
      String mchTransactionRef,
      int amountXaf,
      String description
  );

  String checkTransactionStatus(String requestId);
}

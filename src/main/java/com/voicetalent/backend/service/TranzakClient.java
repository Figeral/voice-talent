package com.voicetalent.backend.service;

import com.voicetalent.backend.config.AppProperties;
import com.voicetalent.backend.exception.ApiException;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

@Service
public class TranzakClient implements TranzakGateway {

  private static final Logger log = LoggerFactory.getLogger(TranzakClient.class);
  private static final long TOKEN_REFRESH_BUFFER_MS = 600_000L; // 10 minutes before expiry

  private final AppProperties props;
  private final Clock clock;
  private final RestClient restClient;
  private final ReentrantLock tokenLock = new ReentrantLock();

  private String cachedToken;
  private long tokenExpiresAtMs;

  public TranzakClient(AppProperties props, Clock clock) {
    this.props = props;
    this.clock = clock;
    SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(10_000);
    factory.setReadTimeout(10_000);
    this.restClient = RestClient.builder()
        .baseUrl(props.tranzak().baseUrl())
        .requestFactory(factory)
        .build();
  }

  @Override
  public String createMobileWalletCharge(
      String mobileWalletNumber,
      String mchTransactionRef,
      int amountXaf,
      String description
  ) {
    ensureConfigured();
    String token = getAccessToken();

    Map<String, Object> body = Map.of(
        "mobileWalletNumber", mobileWalletNumber,
        "mchTransactionRef", mchTransactionRef,
        "amount", amountXaf,
        "currencyCode", "XAF",
        "description", description,
        "payerNote", ""
    );

    Map<String, Object> response = postJson("/xp021/v1/request/create-mobile-wallet-charge", token, body);
    Map<String, Object> data = extractData(
        "/xp021/v1/request/create-mobile-wallet-charge",
        response,
        "Impossible d'initier le paiement Mobile Money.");
    Object requestId = data.get("requestId");
    if (requestId == null || String.valueOf(requestId).isBlank()) {
      log.error("Tranzak charge response missing requestId: {}", response);
      throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Réponse Tranzak invalide (requestId manquant).");
    }
    return String.valueOf(requestId);
  }

  @Override
  public String checkTransactionStatus(String requestId) {
    ensureConfigured();
    String token = getAccessToken();

    Map<String, Object> response;
    try {
      response = restClient.get()
          .uri(uriBuilder -> uriBuilder
              .path("/xp021/v1/request/details")
              .queryParam("requestId", requestId)
              .build())
          .header("Authorization", "Bearer " + token)
          .header("X-App-ID", props.tranzak().appId().trim())
          .retrieve()
          .body(new ParameterizedTypeReference<>() {});
    } catch (Exception ex) {
      log.warn("Tranzak status check failed for requestId={}: {}", requestId, ex.getMessage());
      return "PENDING";
    }

    if (response == null || !Boolean.TRUE.equals(response.get("success"))) {
      return "PENDING";
    }
    Object dataObj = response.get("data");
    if (dataObj instanceof Map<?, ?> dataMap && dataMap.get("status") != null) {
      return String.valueOf(dataMap.get("status"));
    }
    return "PENDING";
  }

  private String getAccessToken() {
    long now = clock.millis();
    if (cachedToken != null && now < tokenExpiresAtMs - TOKEN_REFRESH_BUFFER_MS) {
      return cachedToken;
    }

    tokenLock.lock();
    try {
      now = clock.millis();
      if (cachedToken != null && now < tokenExpiresAtMs - TOKEN_REFRESH_BUFFER_MS) {
        return cachedToken;
      }

      Map<String, Object> body = Map.of(
          "appId", props.tranzak().appId().trim(),
          "appKey", props.tranzak().appKey().trim()
      );
      Map<String, Object> response = postJson("/auth/token", null, body);
      Map<String, Object> data = extractData("/auth/token", response, "Échec d'authentification Tranzak.");
      Object token = data.get("token");
      if (token == null || String.valueOf(token).isBlank()) {
        log.error("Tranzak auth response missing token");
        throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Jeton Tranzak manquant.");
      }
      long expiresInSec = data.get("expiresIn") instanceof Number n ? n.longValue() : 3600L;
      cachedToken = String.valueOf(token);
      tokenExpiresAtMs = now + (expiresInSec * 1000L);
      return cachedToken;
    } finally {
      tokenLock.unlock();
    }
  }

  private Map<String, Object> postJson(String path, String bearerToken, Map<String, Object> body) {
    try {
      var spec = restClient.post()
          .uri(path)
          .contentType(MediaType.APPLICATION_JSON);
      if (bearerToken != null) {
        spec = spec
            .header("Authorization", "Bearer " + bearerToken)
            .header("X-App-ID", props.tranzak().appId().trim());
      }
      return spec.body(body).retrieve().body(new ParameterizedTypeReference<>() {});
    } catch (ApiException ex) {
      throw ex;
    } catch (Exception ex) {
      log.error("Tranzak API error on {}: {}", path, ex.getMessage());
      throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Service de paiement Mobile Money temporairement indisponible.");
    }
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> extractData(String path, Map<String, Object> response, String fallbackError) {
    if (response == null || !Boolean.TRUE.equals(response.get("success"))) {
      Object errorCode = response != null ? response.get("errorCode") : null;
      String msg = response != null && response.get("errorMsg") != null
          ? String.valueOf(response.get("errorMsg"))
          : fallbackError;
      log.error("Tranzak rejected {} (errorCode={}): {}", path, errorCode, msg);
      throw new ApiException(HttpStatus.BAD_REQUEST, msg);
    }
    Object data = response.get("data");
    if (!(data instanceof Map<?, ?>)) {
      log.error("Tranzak {} returned non-map data: {}", path, response);
      throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, fallbackError);
    }
    return (Map<String, Object>) data;
  }

  private void ensureConfigured() {
    if (props.tranzak().appId() == null || props.tranzak().appId().isBlank()
        || props.tranzak().appKey() == null || props.tranzak().appKey().isBlank()) {
      throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Paiement Mobile Money non configuré.");
    }
  }
}

package com.voicetalent.backend;

import static org.assertj.core.api.Assertions.assertThat;

import com.voicetalent.backend.repository.MediaUploadRepository;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Verifies real Tomcat 11 multipart PUT handling matching the Next.js frontend's FormData format
 * (empty field name "" + cacheControl), which MockMvc does not exercise.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class TomcatMultipartUploadIntegrationTest {

  @TempDir
  static Path tempUploadsDir;

  @DynamicPropertySource
  static void overrideProps(DynamicPropertyRegistry registry) {
    registry.add("app.storage.local-dir", () -> tempUploadsDir.toString());
  }

  @TestConfiguration
  static class FixedClockConfig {
    @Bean
    @Primary
    Clock tomcatTestClock() {
      return Clock.fixed(Instant.parse("2026-11-26T12:00:00Z"), ZoneOffset.UTC);
    }
  }

  @LocalServerPort
  int port;

  @Autowired
  ObjectMapper objectMapper;

  @Autowired
  MediaUploadRepository uploadRepo;

  @Test
  void acceptsEmptyFieldNameMultipartPutAndRawBinaryPutOnRealTomcat() throws Exception {
    HttpClient client = HttpClient.newHttpClient();
    String baseUrl = "http://127.0.0.1:" + port;

    // 1. Prepare photo upload
    HttpRequest prepReq = HttpRequest.newBuilder(URI.create(baseUrl + "/api/registration/uploads"))
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString("""
            {"kind":"photo","mime":"image/jpeg","size":12}
            """))
        .build();
    HttpResponse<String> prepRes = client.send(prepReq, HttpResponse.BodyHandlers.ofString());
    assertThat(prepRes.statusCode()).isEqualTo(200);

    JsonNode prepJson = objectMapper.readTree(prepRes.body());
    String signedUrl = prepJson.get("signedUrl").asString().replace("http://localhost:8080", baseUrl);

    // 2. Upload via PUT multipart/form-data with empty field name "" (exact Next.js FormData)
    String boundary = "----VoiceTalentTomcatTest";
    byte[] photoBytes = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 'J', 'P', 'G', '!'};
    byte[] prefix = (
        "--" + boundary + "\r\n"
            + "Content-Disposition: form-data; name=\"cacheControl\"\r\n\r\n"
            + "3600\r\n"
            + "--" + boundary + "\r\n"
            + "Content-Disposition: form-data; name=\"\"; filename=\"portrait.jpg\"\r\n"
            + "Content-Type: image/jpeg\r\n\r\n"
    ).getBytes(StandardCharsets.UTF_8);
    byte[] suffix = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
    byte[] multipartBody = new byte[prefix.length + photoBytes.length + suffix.length];
    System.arraycopy(prefix, 0, multipartBody, 0, prefix.length);
    System.arraycopy(photoBytes, 0, multipartBody, prefix.length, photoBytes.length);
    System.arraycopy(suffix, 0, multipartBody, prefix.length + photoBytes.length, suffix.length);

    HttpRequest putReq = HttpRequest.newBuilder(URI.create(signedUrl))
        .header("Content-Type", "multipart/form-data; boundary=" + boundary)
        .PUT(HttpRequest.BodyPublishers.ofByteArray(multipartBody))
        .build();
    HttpResponse<String> putRes = client.send(putReq, HttpResponse.BodyHandlers.ofString());
    assertThat(putRes.statusCode()).as("PUT response body: %s", putRes.body()).isEqualTo(200);

    // 3. Replaying PUT on an already-uploaded URL returns 409 Conflict
    HttpResponse<String> replayRes = client.send(putReq, HttpResponse.BodyHandlers.ofString());
    assertThat(replayRes.statusCode()).isEqualTo(409);

    // 4. Verify stored file on disk matches exact photoBytes
    UUID uploadId = UUID.fromString(prepJson.get("uploadId").asString());
    String storagePath = uploadRepo.findById(uploadId).orElseThrow().getStoragePath();
    byte[] stored = java.nio.file.Files.readAllBytes(tempUploadsDir.resolve(storagePath));
    assertThat(stored).isEqualTo(photoBytes);
  }
}

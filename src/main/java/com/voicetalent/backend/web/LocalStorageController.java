package com.voicetalent.backend.web;

import com.voicetalent.backend.domain.MediaUpload;
import com.voicetalent.backend.exception.ApiException;
import com.voicetalent.backend.repository.MediaUploadRepository;
import com.voicetalent.backend.service.LocalStorageService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.util.WebUtils;

@RestController
@RequestMapping("/api/storage")
@ConditionalOnBean(LocalStorageService.class)
public class LocalStorageController {

  private static final int MAX_UPLOAD_BYTES = 45 * 1024 * 1024;

  private final LocalStorageService storageService;
  private final MediaUploadRepository uploadRepo;

  public LocalStorageController(LocalStorageService storageService, MediaUploadRepository uploadRepo) {
    this.storageService = storageService;
    this.uploadRepo = uploadRepo;
  }

  @PutMapping("/upload/{uploadId}")
  public ResponseEntity<Void> uploadFile(
      @PathVariable UUID uploadId,
      @RequestParam String token,
      HttpServletRequest request
  ) throws IOException {
    storageService.verifyUploadToken(uploadId, token);

    MediaUpload upload = uploadRepo.findById(uploadId)
        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Téléversement introuvable."));

    if (upload.isUploaded()) {
      throw new ApiException(HttpStatus.CONFLICT, "Fichier déjà envoyé.");
    }

    String contentType = request.getContentType();
    if (contentType != null && contentType.toLowerCase().startsWith("multipart/form-data")) {
      // Read the raw stream first: on Tomcat 11, calling getParts()/getFileMap() drops parts
      // whose FormData field name is empty ("", matching Supabase Storage / Next.js frontend)
      // while consuming the stream. Fall back to MultipartHttpServletRequest for MockMvc tests.
      byte[] rawBytes = request.getInputStream().readNBytes(MAX_UPLOAD_BYTES + 1);
      if (rawBytes.length > MAX_UPLOAD_BYTES) {
        throw new ApiException(HttpStatus.CONTENT_TOO_LARGE, "Fichier trop volumineux (max 45 Mo).");
      }
      if (rawBytes.length > 0) {
        byte[] fileBytes = extractFilePart(rawBytes, contentType);
        try (InputStream in = new ByteArrayInputStream(fileBytes)) {
          storageService.store(upload.getStoragePath(), in);
        }
      } else {
        MultipartHttpServletRequest multipartRequest =
            WebUtils.getNativeRequest(request, MultipartHttpServletRequest.class);
        if (multipartRequest != null && !multipartRequest.getFileMap().isEmpty()) {
          MultipartFile file = multipartRequest.getFileMap().values().iterator().next();
          try (InputStream in = file.getInputStream()) {
            storageService.store(upload.getStoragePath(), in);
          }
        } else {
          throw new ApiException(HttpStatus.BAD_REQUEST, "Aucun fichier fourni.");
        }
      }
    } else {
      try (InputStream in = request.getInputStream()) {
        storageService.store(upload.getStoragePath(), in);
      }
    }

    upload.setUploaded(true);
    uploadRepo.save(upload);
    return ResponseEntity.ok().build();
  }

  @GetMapping("/files/{uploadId}")
  public ResponseEntity<Resource> downloadFile(
      @PathVariable UUID uploadId,
      @RequestParam String token
  ) {
    storageService.verifyReadToken(uploadId, token);

    MediaUpload upload = uploadRepo.findById(uploadId)
        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Fichier introuvable."));

    Resource resource = storageService.load(upload.getStoragePath());
    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType(upload.getMimeType()))
        .body(resource);
  }

  private static byte[] extractFilePart(byte[] body, String contentType) {
    String boundary = null;
    for (String param : contentType.split(";")) {
      String trimmed = param.trim();
      if (trimmed.toLowerCase().startsWith("boundary=")) {
        boundary = trimmed.substring("boundary=".length()).trim();
        if (boundary.startsWith("\"") && boundary.endsWith("\"") && boundary.length() >= 2) {
          boundary = boundary.substring(1, boundary.length() - 1);
        }
        break;
      }
    }
    if (boundary == null || boundary.isEmpty()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "En-tête multipart invalide.");
    }

    byte[] delimiter = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
    byte[] headerSep = "\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1);

    int pos = indexOf(body, delimiter, 0);
    while (pos >= 0) {
      int partStart = pos + delimiter.length;
      if (partStart + 1 < body.length && body[partStart] == '-' && body[partStart + 1] == '-') {
        break; // closing boundary
      }
      if (partStart + 1 < body.length && body[partStart] == '\r' && body[partStart + 1] == '\n') {
        partStart += 2;
      }
      int nextBoundary = indexOf(body, delimiter, partStart);
      if (nextBoundary < 0) {
        break;
      }
      int hdrEnd = indexOf(body, headerSep, partStart);
      if (hdrEnd >= 0 && hdrEnd < nextBoundary) {
        String headers = new String(body, partStart, hdrEnd - partStart, StandardCharsets.ISO_8859_1);
        if (headers.toLowerCase().contains("filename=")) {
          int contentStart = hdrEnd + headerSep.length;
          int contentEnd = nextBoundary;
          if (contentEnd >= 2 && body[contentEnd - 2] == '\r' && body[contentEnd - 1] == '\n') {
            contentEnd -= 2;
          }
          byte[] result = new byte[Math.max(0, contentEnd - contentStart)];
          System.arraycopy(body, contentStart, result, 0, result.length);
          return result;
        }
      }
      pos = nextBoundary;
    }
    throw new ApiException(HttpStatus.BAD_REQUEST, "Aucun fichier fourni.");
  }

  private static int indexOf(byte[] haystack, byte[] needle, int fromIndex) {
    outer:
    for (int i = fromIndex; i <= haystack.length - needle.length; i++) {
      for (int j = 0; j < needle.length; j++) {
        if (haystack[i + j] != needle[j]) {
          continue outer;
        }
      }
      return i;
    }
    return -1;
  }
}

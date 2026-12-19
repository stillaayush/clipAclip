package com.clipaclip.api;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/uploads")
public class UploadController {
    private final UploadService uploadService;
    private final ApiRateLimiter rateLimiter;
    @Value("${clipaclip.jobs.submit-limit:5}")
    private int submissionLimit = 5;
    @Value("${clipaclip.uploads.init-limit:5}")
    private int uploadInitLimit = 5;

    public UploadController(UploadService uploadService, ApiRateLimiter rateLimiter) {
        this.uploadService = uploadService;
        this.rateLimiter = rateLimiter;
    }

    @PostMapping(path = "/init", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> init(
            @RequestPart("metadata") UploadService.UploadInitRequest request,
            @RequestPart(name = "captionFont", required = false) MultipartFile captionFont,
            HttpServletRequest httpRequest) throws IOException {
        String owner = JobService.ownerLabelFor(httpRequest.getHeader("X-Access-Token"));
        if (!rateLimiter.allow("upload-init:" + owner, uploadInitLimit, Duration.ofMinutes(1))) {
            return tooManyRequests(
                    "Too many upload sessions were started. Wait a minute before trying again.");
        }
        return ResponseEntity.ok(uploadService.init(request, captionFont, owner));
    }

    @PutMapping(
            path = "/{uploadId}/chunks/{index}",
            consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ResponseEntity<?> putChunk(
            @PathVariable String uploadId,
            @PathVariable int index,
            HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > UploadService.CHUNK_SIZE) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                    .body(Map.of("error", "Upload chunks must be 8 MB or smaller."));
        }
        byte[] chunk;
        try (InputStream input = request.getInputStream()) {
            chunk = input.readNBytes(UploadService.CHUNK_SIZE + 1);
        }
        if (chunk.length > UploadService.CHUNK_SIZE) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                    .body(Map.of("error", "Upload chunks must be 8 MB or smaller."));
        }
        uploadService.saveChunk(
                uploadId,
                index,
                JobService.ownerLabelFor(request.getHeader("X-Access-Token")),
                chunk);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{uploadId}/status")
    public UploadService.UploadStatus status(
            @PathVariable String uploadId, HttpServletRequest request) throws IOException {
        return uploadService.status(
                uploadId,
                JobService.ownerLabelFor(request.getHeader("X-Access-Token")));
    }

    @PostMapping("/{uploadId}/complete")
    public ResponseEntity<?> complete(
            @PathVariable String uploadId, HttpServletRequest request) throws IOException {
        String token = request.getHeader("X-Access-Token");
        if (!rateLimiter.allow(
                "job-token:" + token, submissionLimit, Duration.ofMinutes(1))) {
            return tooManyRequests(
                    "Too many job submissions. Try again in a minute.");
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(uploadService.complete(uploadId, JobService.ownerLabelFor(token)));
    }

    @ExceptionHandler(JobService.TooManyRequestsException.class)
    public ResponseEntity<Map<String, String>> tooManyRequests(
            JobService.TooManyRequestsException exception) {
        return tooManyRequests(exception.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException exception) {
        return ResponseEntity.badRequest().body(Map.of(
                "error", exception.getMessage() == null ? "Invalid request." : exception.getMessage()));
    }

    @ExceptionHandler(java.util.NoSuchElementException.class)
    public ResponseEntity<Map<String, String>> notFound(java.util.NoSuchElementException exception) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("error", exception.getMessage()));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, String>> uploadTooLarge() {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(Map.of("error", "Video upload exceeds the 2 GB limit."));
    }

    private static ResponseEntity<Map<String, String>> tooManyRequests(String message) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("error", message));
    }
}

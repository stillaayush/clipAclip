package com.clipaclip.api;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.NoSuchElementException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.beans.factory.annotation.Value;

@RestController
public class JobController {
    private final JobService jobService;
    private final ApiRateLimiter rateLimiter;
    @Value("${clipaclip.jobs.submit-limit:5}")
    private int submissionLimit = 5;

    public JobController(JobService jobService, ApiRateLimiter rateLimiter) {
        this.jobService = jobService;
        this.rateLimiter = rateLimiter;
    }

    @PostMapping(path = "/api/jobs", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> submit(
            @RequestParam("file") MultipartFile file,
            @RequestParam(name = "shape", defaultValue = "vertical") String shape,
            @RequestParam(name = "length", defaultValue = "30") int length,
            @RequestParam(name = "top", defaultValue = "10") int top,
            @RequestParam(name = "facecam", required = false) String facecam,
            @RequestParam(name = "autoFacecam", defaultValue = "false") boolean autoFacecam,
            @RequestParam(name = "captions", defaultValue = "false") boolean captions,
            @RequestParam(name = "captionSize", defaultValue = "52") int captionSize,
            @RequestParam(name = "captionColor", defaultValue = "#FFFFFF") String captionColor,
            @RequestParam(name = "captionHighlightColor", defaultValue = "#9AF25C")
                    String captionHighlightColor,
            @RequestParam(name = "captionFont", required = false) MultipartFile captionFont,
            @RequestParam(name = "audioPreset", defaultValue = "Off") String audioPreset,
            @RequestParam(name = "normalizeAudio", defaultValue = "false") boolean normalizeAudio,
            @RequestParam(name = "manualTimes", required = false) String manualTimes,
            HttpServletRequest request) throws IOException {
        String token = request.getHeader("X-Access-Token");
        if (!rateLimiter.allow(
                        "job-ip:" + request.getRemoteAddr(), submissionLimit, Duration.ofMinutes(1))
                || !rateLimiter.allow(
                        "job-token:" + token, submissionLimit, Duration.ofMinutes(1))) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("error", "Too many job requests. Try again in a minute."));
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(jobService.createJob(
                        file, captionFont, shape, length, top, facecam, autoFacecam, captions,
                        captionSize, captionColor, captionHighlightColor, audioPreset,
                                normalizeAudio, manualTimes, JobService.ownerLabelFor(token)));
    }

    @GetMapping("/api/jobs/{jobId}")
    public JobService.JobResponse getJob(@PathVariable("jobId") String jobId) {
        return jobService.getJob(jobId);
    }

    @PostMapping("/api/jobs/{jobId}/retry")
    public JobService.JobResponse retryJob(@PathVariable("jobId") String jobId) throws IOException {
        return jobService.retryJob(jobId);
    }

    @PostMapping("/api/jobs/{jobId}/clips/{clipIndex}/review")
    public Map<String, Object> reviewClip(
            @PathVariable("jobId") String jobId,
            @PathVariable("clipIndex") int clipIndex,
            @RequestBody JobService.ClipReviewRequest request) throws IOException {
        return jobService.updateClipReview(jobId, clipIndex, request);
    }

    @GetMapping("/api/jobs/{jobId}/export-zip")
    public ResponseEntity<StreamingResponseBody> exportZip(@PathVariable("jobId") String jobId) {
        var clips = jobService.getExportClipPaths(jobId);
        StreamingResponseBody stream = output -> jobService.writeClipsZip(clips, output);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/zip"))
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment()
                                .filename("clipAclip-" + jobId + "-kept-clips.zip")
                                .build()
                                .toString())
                .body(stream);
    }

    @PostMapping("/api/jobs/{jobId}/clips/{clipIndex}/rerender")
    public ResponseEntity<?> rerenderClip(
            @PathVariable("jobId") String jobId,
            @PathVariable("clipIndex") int clipIndex,
            @RequestBody JobService.RerenderRequest request,
            HttpServletRequest httpRequest) throws IOException {
        String token = httpRequest.getHeader("X-Access-Token");
        if (!rateLimiter.allow("rerender-ip:" + httpRequest.getRemoteAddr(), submissionLimit, Duration.ofMinutes(1))
                || !rateLimiter.allow("rerender-token:" + token, submissionLimit, Duration.ofMinutes(1))) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("error", "Too many re-render requests. Try again in a minute."));
        }
        return ResponseEntity.ok(jobService.rerenderClip(jobId, clipIndex, request));
    }

    @GetMapping("/api/jobs/{jobId}/clips/{filename:.+}")
    public ResponseEntity<Resource> downloadClip(
            @PathVariable("jobId") String jobId,
            @PathVariable("filename") String filename) {
        Path clipPath = jobService.getClipPath(jobId, filename);
        Resource resource = new FileSystemResource(clipPath);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("video/mp4"))
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.inline()
                                .filename(clipPath.getFileName().toString())
                                .build()
                                .toString())
                .body(resource);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException exception) {
        return ResponseEntity.badRequest().body(Map.of(
                "error", exception.getMessage() == null ? "Invalid request." : exception.getMessage()));
    }

    @ExceptionHandler(JobService.TooManyRequestsException.class)
    public ResponseEntity<Map<String, String>> tooManyRequests(
            JobService.TooManyRequestsException exception) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .body(Map.of("error", exception.getMessage()));
    }

    @ExceptionHandler(IOException.class)
    public ResponseEntity<Map<String, String>> processingError(IOException exception) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of(
                "error", "The studio couldn't complete that request. Check available disk space and try again."));
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, String>> notFound(NoSuchElementException exception) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of(
                        "error", exception.getMessage() == null ? "Resource not found." : exception.getMessage()));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, String>> uploadTooLarge() {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(Map.of("error", "Video upload exceeds the 2 GB limit."));
    }

    @ExceptionHandler(NumberFormatException.class)
    public ResponseEntity<Map<String, String>> invalidNumber() {
        return ResponseEntity.badRequest().body(Map.of("error", "A numeric option is invalid."));
    }
}

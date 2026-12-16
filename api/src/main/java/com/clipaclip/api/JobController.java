package com.clipaclip.api;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.NoSuchElementException;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;

@RestController
public class JobController {
    private final JobService jobService;

    public JobController(JobService jobService) {
        this.jobService = jobService;
    }

    @PostMapping(path = "/api/jobs", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<JobService.JobResponse> submit(
            @RequestParam("file") MultipartFile file,
            @RequestParam(name = "shape", defaultValue = "vertical") String shape,
            @RequestParam(name = "length", defaultValue = "30") int length,
            @RequestParam(name = "top", defaultValue = "10") int top,
            @RequestParam(name = "facecam", required = false) String facecam) throws IOException {
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(jobService.createJob(file, shape, length, top, facecam));
    }

    @GetMapping("/api/jobs/{jobId}")
    public JobService.JobResponse getJob(@PathVariable("jobId") String jobId) {
        return jobService.getJob(jobId);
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
}

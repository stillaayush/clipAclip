package com.clipaclip.api;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.concurrent.Executor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public class JobService {
    private static final List<String> SHAPES = List.of("vertical", "square", "horizontal");
    private static final List<Integer> LENGTHS = List.of(15, 30, 60);

    private final ObjectMapper objectMapper;
    private final Executor jobExecutor;
    private final Path projectRoot;
    private final Map<String, JobState> jobs = new java.util.concurrent.ConcurrentHashMap<>();

    public JobService(
            ObjectMapper objectMapper,
            @Qualifier("jobExecutor") Executor jobExecutor) {
        this.objectMapper = objectMapper;
        this.jobExecutor = jobExecutor;
        this.projectRoot = locateProjectRoot();
    }

    public JobResponse createJob(
            MultipartFile file, String shape, int length, int top, String facecam) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Select a non-empty MP4 or MKV video.");
        }
        if (!SHAPES.contains(shape)) {
            throw new IllegalArgumentException("Shape must be vertical, square, or horizontal.");
        }
        if (!LENGTHS.contains(length)) {
            throw new IllegalArgumentException("Length must be 15, 30, or 60 seconds.");
        }
        if (top < 1 || top > 10) {
            throw new IllegalArgumentException("Maximum clips must be between 1 and 10.");
        }
        if (facecam != null && !facecam.isBlank()) {
            facecam = validateFacecam(facecam);
            if (!"vertical".equals(shape)) {
                throw new IllegalArgumentException("Facecam-on-top is only available for vertical clips.");
            }
        } else {
            facecam = null;
        }

        String originalName = file.getOriginalFilename();
        if (originalName == null || originalName.isBlank()) {
            throw new IllegalArgumentException("The uploaded video must have a filename.");
        }
        String portableName = originalName.replace('\\', '/');
        String fileName = portableName.substring(portableName.lastIndexOf('/') + 1);
        if (fileName.isBlank() || fileName.equals(".") || fileName.equals("..")) {
            throw new IllegalArgumentException("The uploaded video must have a valid filename.");
        }
        String lowercaseName = fileName.toLowerCase(java.util.Locale.ROOT);
        if (!lowercaseName.endsWith(".mp4") && !lowercaseName.endsWith(".mkv")) {
            throw new IllegalArgumentException("Only MP4 and MKV videos are supported.");
        }

        String jobId = UUID.randomUUID().toString();
        Path jobDirectory = projectRoot.resolve("uploads").resolve(jobId);
        Files.createDirectories(jobDirectory);
        Path videoPath = jobDirectory.resolve(fileName).normalize();
        if (!videoPath.startsWith(jobDirectory)) {
            throw new IllegalArgumentException("Invalid upload filename.");
        }
        file.transferTo(videoPath);

        JobState job = new JobState(jobId);
        jobs.put(jobId, job);
        String facecamCoordinates = facecam;
        try {
            jobExecutor.execute(() -> processJob(job, videoPath, shape, length, top, facecamCoordinates));
        } catch (RuntimeException exception) {
            jobs.remove(jobId);
            throw new IOException("Could not queue the video-processing job.", exception);
        }
        return job.toResponse();
    }

    public JobResponse getJob(String jobId) {
        return findJob(jobId).toResponse();
    }

    public Path getClipPath(String jobId, String filename) {
        JobState job = findJob(jobId);
        if (job.status != JobStatus.DONE) {
            throw new NoSuchElementException("The job has no completed clips.");
        }
        if (filename == null || !filename.equals(Path.of(filename).getFileName().toString())) {
            throw new NoSuchElementException("Clip not found.");
        }
        Path outputDirectory = projectRoot.resolve("uploads").resolve(jobId).resolve("output");
        Path clipPath = outputDirectory.resolve(filename).normalize();
        if (!clipPath.startsWith(outputDirectory)
                || !filename.toLowerCase(java.util.Locale.ROOT).endsWith(".mp4")
                || !Files.isRegularFile(clipPath)) {
            throw new NoSuchElementException("Clip not found.");
        }
        return clipPath;
    }

    private JobState findJob(String jobId) {
        JobState job = jobs.get(jobId);
        if (job == null) {
            throw new NoSuchElementException("Job not found.");
        }
        return job;
    }

    private void processJob(
            JobState job, Path videoPath, String shape, int length, int top, String facecam) {
        job.status = JobStatus.PROCESSING;
        try {
            Path outputDirectory = videoPath.getParent().resolve("output");
            Files.createDirectories(outputDirectory);
            Path python = projectRoot.resolve(
                    System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("win")
                            ? Path.of(".venv", "Scripts", "python.exe")
                            : Path.of(".venv", "bin", "python"));
            Path pipeline = projectRoot.resolve(Path.of("worker", "pipeline.py"));
            if (!Files.isRegularFile(python)) {
                throw new IOException("Python environment not found at " + python);
            }
            if (!Files.isRegularFile(pipeline)) {
                throw new IOException("Worker pipeline not found at " + pipeline);
            }

            List<String> command = new ArrayList<>(List.of(
                    python.toString(),
                    pipeline.toString(),
                    videoPath.toString(),
                    "--shape", shape,
                    "--length", Integer.toString(length),
                    "--top", Integer.toString(top),
                    "--output-dir", outputDirectory.toString()));
            if (facecam != null) {
                command.add("--facecam");
                command.add(facecam);
            }
            Process process = new ProcessBuilder(command)
                    .directory(projectRoot.toFile())
                    .redirectErrorStream(true)
                    .start();
            String processOutput = new String(
                    process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int exitCode = process.waitFor();
            if (exitCode != 0) {
                throw new IOException(
                        "Worker exited with code " + exitCode + ": " + summarize(processOutput));
            }

            Path metadataPath = outputDirectory.resolve("metadata.json");
            if (!Files.isRegularFile(metadataPath)) {
                throw new IOException("Worker completed without creating metadata.json.");
            }
            List<Map<String, Object>> parsedClips = objectMapper.readValue(
                    metadataPath.toFile(), new TypeReference<>() {});
            List<Map<String, Object>> clips = new ArrayList<>(parsedClips.size());
            for (Map<String, Object> parsedClip : parsedClips) {
                Map<String, Object> clip = new LinkedHashMap<>(parsedClip);
                Object file = clip.get("file");
                if (file instanceof String filePath) {
                    String portablePath = filePath.replace('\\', '/');
                    clip.put("file", portablePath.substring(portablePath.lastIndexOf('/') + 1));
                }
                clips.add(clip);
            }
            job.clips = List.copyOf(clips);
            job.status = JobStatus.DONE;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            job.fail("Worker execution was interrupted.");
        } catch (Exception exception) {
            String message = exception.getMessage();
            job.fail(message == null || message.isBlank()
                    ? exception.getClass().getSimpleName()
                    : message);
        }
    }

    private static String validateFacecam(String facecam) {
        String[] parts = facecam.split(",", -1);
        if (parts.length != 4) {
            throw new IllegalArgumentException("Facecam must contain normalized x,y,w,h coordinates.");
        }
        try {
            double x = Double.parseDouble(parts[0].trim());
            double y = Double.parseDouble(parts[1].trim());
            double width = Double.parseDouble(parts[2].trim());
            double height = Double.parseDouble(parts[3].trim());
            if (!Double.isFinite(x) || !Double.isFinite(y)
                    || !Double.isFinite(width) || !Double.isFinite(height)
                    || x < 0 || y < 0 || width <= 0 || height <= 0
                    || x + width > 1 || y + height > 1) {
                throw new IllegalArgumentException(
                        "Facecam coordinates must be within 0 to 1 and define a non-empty rectangle.");
            }
            return x + "," + y + "," + width + "," + height;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(
                    "Facecam must contain normalized x,y,w,h coordinates.", exception);
        }
    }

    private static Path locateProjectRoot() {
        LinkedHashSet<Path> searchRoots = new LinkedHashSet<>();
        searchRoots.add(Path.of("").toAbsolutePath().normalize());
        try {
            CodeSource codeSource = JobService.class.getProtectionDomain().getCodeSource();
            if (codeSource != null) {
                searchRoots.add(Path.of(codeSource.getLocation().toURI())
                        .toAbsolutePath()
                        .normalize());
            }
        } catch (URISyntaxException exception) {
            throw new IllegalStateException("Could not locate the API class directory.", exception);
        }
        for (Path start : searchRoots) {
            for (Path candidate = start; candidate != null; candidate = candidate.getParent()) {
                if (Files.isRegularFile(candidate.resolve(Path.of("worker", "pipeline.py")))) {
                    return candidate;
                }
            }
        }
        throw new IllegalStateException(
                "Could not locate repository root containing worker/pipeline.py.");
    }

    private static String summarize(String output) {
        String trimmed = output == null ? "" : output.strip();
        if (trimmed.isEmpty()) {
            return "No worker output was produced.";
        }
        int maxCharacters = 4000;
        return trimmed.length() <= maxCharacters
                ? trimmed
                : trimmed.substring(trimmed.length() - maxCharacters);
    }

    private enum JobStatus {
        QUEUED,
        PROCESSING,
        DONE,
        FAILED
    }

    private static final class JobState {
        private final String jobId;
        private volatile JobStatus status = JobStatus.QUEUED;
        private volatile String error;
        private volatile List<Map<String, Object>> clips = List.of();

        private JobState(String jobId) {
            this.jobId = jobId;
        }

        private void fail(String message) {
            error = message;
            status = JobStatus.FAILED;
        }

        private JobResponse toResponse() {
            return new JobResponse(jobId, status.name(), error, clips);
        }
    }

    public record JobResponse(
            String jobId,
            String status,
            String error,
            List<Map<String, Object>> clips) {}
}

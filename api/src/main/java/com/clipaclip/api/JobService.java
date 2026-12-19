package com.clipaclip.api;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.CodeSource;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public class JobService {
    private static final Logger LOGGER = LoggerFactory.getLogger(JobService.class);
    private static final List<String> SHAPES = List.of("vertical", "square", "horizontal");
    private static final List<Integer> LENGTHS = List.of(15, 30, 60);
    private static final Set<String> AUDIO_PRESETS =
            Set.of("Off", "Voice Boost", "Balanced Broadcast", "Bass Punch");
    private static final long MAX_VIDEO_BYTES = 2L * 1024 * 1024 * 1024;
    private static final long MAX_FONT_BYTES = 10L * 1024 * 1024;
    private static final Duration WORKER_TIMEOUT = Duration.ofHours(3);

    private final ObjectMapper objectMapper;
    private final Executor jobExecutor;
    private final Path projectRoot;
    private final Duration retention;
    private final JobRepository jobRepository;
    private final int maxJobsPerOwner;
    private final long maxVideoBytes;
    private final Map<String, JobState> jobs = new java.util.concurrent.ConcurrentHashMap<>();

    @Autowired
    public JobService(
            ObjectMapper objectMapper,
            @Qualifier("jobExecutor") Executor jobExecutor,
            @Value("${clipaclip.cleanup.retention-hours:72}") long retentionHours,
            JobRepository jobRepository,
            @Value("${clipaclip.jobs.max-per-token:5}") int maxJobsPerOwner,
            @Value("${clipaclip.uploads.max-size-bytes:2147483648}") long maxVideoBytes) {
        this(
                objectMapper, jobExecutor, retentionHours, jobRepository,
                maxJobsPerOwner, maxVideoBytes, locateProjectRoot());
    }

    JobService(
            ObjectMapper objectMapper,
            Executor jobExecutor,
            long retentionHours,
            JobRepository jobRepository,
            int maxJobsPerOwner,
            long maxVideoBytes,
            Path projectRoot) {
        if (retentionHours < 1) {
            throw new IllegalArgumentException("Job cleanup retention must be at least one hour.");
        }
        if (maxJobsPerOwner < 1) {
            throw new IllegalArgumentException("The per-session job limit must be at least one.");
        }
        if (maxVideoBytes < 1 || maxVideoBytes > MAX_VIDEO_BYTES) {
            throw new IllegalArgumentException("The configured upload limit must be between 1 byte and 2 GB.");
        }
        this.objectMapper = objectMapper;
        this.jobExecutor = jobExecutor;
        this.retention = Duration.ofHours(retentionHours);
        this.jobRepository = jobRepository;
        this.maxJobsPerOwner = maxJobsPerOwner;
        this.maxVideoBytes = maxVideoBytes;
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
        restoreJobs();
    }

    public JobService(ObjectMapper objectMapper, Executor jobExecutor) {
        this(
                objectMapper,
                jobExecutor,
                72,
                new DiskJobRepository(objectMapper, locateProjectRoot().resolve("uploads")),
                5,
                MAX_VIDEO_BYTES,
                locateProjectRoot());
    }

    public synchronized JobResponse createJob(
            MultipartFile file,
            MultipartFile captionFont,
            String shape,
            int length,
            int top,
            String facecam,
            boolean autoFacecam,
            boolean captions,
            int captionSize,
            String captionColor,
            String captionHighlightColor,
            String audioPreset,
            boolean normalizeAudio,
            String manualTimes) throws IOException {
        return createJob(
                file, captionFont, shape, length, top, facecam, autoFacecam, captions,
                captionSize, captionColor, captionHighlightColor, audioPreset,
                normalizeAudio, manualTimes, "local");
    }

    public synchronized JobResponse createJob(
            MultipartFile file,
            MultipartFile captionFont,
            String shape,
            int length,
            int top,
            String facecam,
            boolean autoFacecam,
            boolean captions,
            int captionSize,
            String captionColor,
            String captionHighlightColor,
            String audioPreset,
            boolean normalizeAudio,
            String manualTimes,
            String ownerLabel) throws IOException {
        validateOptions(file, shape, length, top, facecam, autoFacecam, captions,
                captionSize, captionColor, captionHighlightColor, audioPreset);
        String fileName = safeFilename(file.getOriginalFilename(), "video");
        String lowercaseName = fileName.toLowerCase(Locale.ROOT);
        if (!lowercaseName.endsWith(".mp4") && !lowercaseName.endsWith(".mkv")) {
            throw new IllegalArgumentException("Only MP4 and MKV videos are supported.");
        }
        Path fontPath = validateFont(captionFont);
        List<String> timestampLines = validateManualTimes(manualTimes, top);
        ensureJobQuota(ownerLabel == null || ownerLabel.isBlank() ? "local" : ownerLabel);

        String jobId = UUID.randomUUID().toString();
        Path jobDirectory = projectRoot.resolve("uploads").resolve(jobId);
        Files.createDirectories(jobDirectory);
        Path videoPath = jobDirectory.resolve(fileName).normalize();
        if (!videoPath.startsWith(jobDirectory)) {
            throw new IllegalArgumentException("Invalid upload filename.");
        }
        file.transferTo(videoPath);

        if (fontPath != null) {
            Path storedFont = jobDirectory.resolve(fontPath.getFileName());
            captionFont.transferTo(storedFont);
            fontPath = storedFont;
        }
        Path manualTimesPath = null;
        if (!timestampLines.isEmpty()) {
            manualTimesPath = jobDirectory.resolve("manual-times.txt");
            Files.write(manualTimesPath, timestampLines, StandardCharsets.UTF_8);
        }

        JobSettings settings = new JobSettings(
                shape, length, top, facecam, autoFacecam, captions, captionSize,
                captionColor, captionHighlightColor, fontPath, audioPreset,
                normalizeAudio, manualTimesPath);
        try {
            return registerJob(jobId, videoPath, settings, ownerLabel);
        } catch (RuntimeException | IOException exception) {
            cleanupUnregisteredJob(jobDirectory, exception);
            throw exception;
        }
    }

    public synchronized JobResponse createJobFromPath(
            Path stagedVideo,
            String originalFilename,
            Path stagedFont,
            UploadService.UploadOptions options,
            String ownerLabel) throws IOException {
        if (stagedVideo == null || !Files.isRegularFile(stagedVideo)) {
            throw new IllegalArgumentException("The uploaded video is not available.");
        }
        if (Files.size(stagedVideo) < 1 || Files.size(stagedVideo) > maxVideoBytes) {
            throw new IllegalArgumentException("Video upload exceeds the 2 GB limit or is empty.");
        }
        validateSettings(
                options.shape(), options.length(), options.top(), options.facecam(),
                options.autoFacecam(), options.captions(), options.captionSize(),
                options.captionColor(), options.captionHighlightColor(), options.audioPreset());
        String fileName = safeFilename(originalFilename, "video");
        String lowercaseName = fileName.toLowerCase(Locale.ROOT);
        if (!lowercaseName.endsWith(".mp4") && !lowercaseName.endsWith(".mkv")) {
            throw new IllegalArgumentException("Only MP4 and MKV videos are supported.");
        }
        Path fontPath = stagedFont;
        if (fontPath != null) {
            String fontName = safeFilename(fontPath.getFileName().toString(), "font");
            if (!fontName.toLowerCase(Locale.ROOT).endsWith(".ttf")
                    && !fontName.toLowerCase(Locale.ROOT).endsWith(".otf")) {
                throw new IllegalArgumentException("Custom fonts must use a .ttf or .otf extension.");
            }
            if (Files.size(fontPath) > MAX_FONT_BYTES) {
                throw new IllegalArgumentException("Custom font upload must be 10 MB or smaller.");
            }
        }
        List<String> timestampLines = validateManualTimes(options.manualTimes(), options.top());
        ensureJobQuota(ownerLabel == null || ownerLabel.isBlank() ? "local" : ownerLabel);
        String jobId = UUID.randomUUID().toString();
        Path jobDirectory = projectRoot.resolve("uploads").resolve(jobId);
        Files.createDirectories(jobDirectory);
        Path videoPath = jobDirectory.resolve(fileName);
        Files.move(stagedVideo, videoPath, StandardCopyOption.REPLACE_EXISTING);
        if (fontPath != null) {
            Path storedFont = jobDirectory.resolve(fontPath.getFileName());
            Files.move(fontPath, storedFont, StandardCopyOption.REPLACE_EXISTING);
            fontPath = storedFont;
        }
        Path manualTimesPath = null;
        if (!timestampLines.isEmpty()) {
            manualTimesPath = jobDirectory.resolve("manual-times.txt");
            Files.write(manualTimesPath, timestampLines, StandardCharsets.UTF_8);
        }
        JobSettings settings = new JobSettings(
                options.shape(), options.length(), options.top(), options.facecam(),
                options.autoFacecam(), options.captions(), options.captionSize(),
                options.captionColor(), options.captionHighlightColor(), fontPath,
                options.audioPreset(), options.normalizeAudio(), manualTimesPath);
        try {
            return registerJob(jobId, videoPath, settings, ownerLabel);
        } catch (RuntimeException | IOException exception) {
            try {
                if (Files.exists(videoPath)) {
                    Files.move(videoPath, stagedVideo, StandardCopyOption.REPLACE_EXISTING);
                }
                if (stagedFont != null && fontPath != null && Files.exists(fontPath)) {
                    Files.move(fontPath, stagedFont, StandardCopyOption.REPLACE_EXISTING);
                }
                cleanupUnregisteredJob(jobDirectory, exception);
            } catch (IOException cleanupException) {
                exception.addSuppressed(cleanupException);
            }
            throw exception;
        }
    }

    public JobResponse getJob(String jobId) {
        JobState job = findJob(jobId);
        return job.toResponse();
    }

    public void ensureCanCreateJob(String ownerLabel) {
        ensureJobQuota(ownerLabel == null || ownerLabel.isBlank() ? "local" : ownerLabel);
    }

    public Map<String, Object> updateClipReview(
            String jobId, int clipIndex, ClipReviewRequest request) throws IOException {
        JobState job = findJob(jobId);
        if (job.status != JobStatus.DONE) {
            throw new IllegalArgumentException("Wait for the job to finish before reviewing clips.");
        }
        if (clipIndex < 0 || clipIndex >= job.clips.size()) {
            throw new NoSuchElementException("Clip not found.");
        }
        if (request == null) {
            throw new IllegalArgumentException("Choose Keep or Reject for this clip.");
        }
        String note = request.note() == null ? "" : request.note().strip();
        if (note.length() > 80) {
            throw new IllegalArgumentException("Review notes must be 80 characters or fewer.");
        }
        ClipReview review = new ClipReview(request.kept(), request.kept() ? "" : note);
        synchronized (job.reviews) {
            job.reviews.put(clipIndex, review);
            objectMapper.writeValue(job.reviewPath.toFile(), job.reviews);
            persist(job);
        }
        return clipWithReview(job.clips.get(clipIndex), review);
    }

    public JobResponse retryJob(String jobId) throws IOException {
        JobState job = findJob(jobId);
        if (job.status != JobStatus.FAILED) {
            throw new IllegalArgumentException("Only a failed job can be retried.");
        }
        if (!Files.isRegularFile(job.videoPath)) {
            throw new NoSuchElementException(
                    "The original video is no longer available. Upload it again to start a new job.");
        }
        Path outputDirectory = job.videoPath.getParent().resolve("output");
        removeDirectoryContents(outputDirectory);
        Files.deleteIfExists(job.progressPath);
        Files.deleteIfExists(job.reviewPath);
        job.reviews.clear();
        job.clips = List.of();
        job.error = null;
        job.status = JobStatus.QUEUED;
        job.stage = JobStage.QUEUED;
        queueJob(job);
        return job.toResponse();
    }

    public Map<String, Object> rerenderClip(String jobId, int clipIndex, RerenderRequest request)
            throws IOException {
        JobState job = findJob(jobId);
        if (job.status != JobStatus.DONE) {
            throw new IllegalArgumentException("Wait for the job to finish before editing a clip.");
        }
        if (clipIndex < 0 || clipIndex >= job.clips.size()) {
            throw new NoSuchElementException("Clip not found.");
        }
        if (request == null || !Double.isFinite(request.startSeconds())
                || !Double.isFinite(request.endSeconds())
                || request.startSeconds() < 0
                || request.endSeconds() <= request.startSeconds()
                || request.endSeconds() - request.startSeconds() > 600) {
            throw new IllegalArgumentException("Clip start and end times are invalid.");
        }
        String transcript = request.transcript() == null ? "" : request.transcript().strip();
        if (transcript.length() > 5000) {
            throw new IllegalArgumentException("Caption text must be 5,000 characters or fewer.");
        }
        Path outputDirectory = job.videoPath.getParent().resolve("output");
        List<String> command = workerCommand(job, outputDirectory);
        addRenderFlags(command, job.settings);
        command.addAll(List.of(
                "--rerender-index", Integer.toString(clipIndex),
                "--rerender-start", Double.toString(request.startSeconds()),
                "--rerender-end", Double.toString(request.endSeconds()),
                "--rerender-transcript", transcript));
        try {
            runWorkerQueued(command, job.videoPath.getParent());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("Clip re-rendering was interrupted.", exception);
        }
        job.clips = readClips(outputDirectory.resolve("metadata.json"));
        persist(job);
        return clipWithReview(job.clips.get(clipIndex), job.reviews.get(clipIndex));
    }

    public List<Path> getExportClipPaths(String jobId) {
        JobState job = findJob(jobId);
        if (job.status != JobStatus.DONE) {
            throw new IllegalArgumentException("Wait for the job to finish before exporting clips.");
        }
        boolean hasReviewChoices = !job.reviews.isEmpty();
        List<Path> paths = new ArrayList<>();
        for (int index = 0; index < job.clips.size(); index++) {
            ClipReview review = job.reviews.get(index);
            if (hasReviewChoices && (review == null || !review.kept())) {
                continue;
            }
            Object file = job.clips.get(index).get("file");
            if (file instanceof String filename) {
                Path path = getClipPath(jobId, filename);
                paths.add(path);
            }
        }
        if (paths.isEmpty()) {
            throw new IllegalArgumentException(
                    "No clips are marked Keep yet. Mark clips Keep, then try the ZIP export again.");
        }
        return List.copyOf(paths);
    }

    public void writeClipsZip(List<Path> clips, OutputStream output) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            int index = 1;
            for (Path clip : clips) {
                String entryName = String.format(
                        Locale.ROOT, "clip-%02d-%s", index++, clip.getFileName());
                zip.putNextEntry(new ZipEntry(entryName));
                Files.copy(clip, zip);
                zip.closeEntry();
            }
        }
    }

    public @NonNull Path getClipPath(String jobId, String filename) {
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
                || !filename.toLowerCase(Locale.ROOT).endsWith(".mp4")
                || !Files.isRegularFile(clipPath)) {
            throw new NoSuchElementException("Clip not found.");
        }
        return clipPath;
    }

    public Map<String, Object> health() {
        Path python = pythonPath();
        boolean workerAvailable = Files.isRegularFile(python)
                && Files.isRegularFile(projectRoot.resolve(Path.of("worker", "pipeline.py")));
        boolean ffmpegAvailable = false;
        try {
            Process process = new ProcessBuilder("ffmpeg", "-version")
                    .redirectErrorStream(true)
                    .start();
            ffmpegAvailable = process.waitFor(2, TimeUnit.SECONDS) && process.exitValue() == 0;
            if (!ffmpegAvailable) {
                process.destroyForcibly();
            }
        } catch (IOException exception) {
            ffmpegAvailable = false;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
        return Map.of(
                "status", ffmpegAvailable && workerAvailable ? "ok" : "degraded",
                "ffmpegAvailable", ffmpegAvailable,
                "pythonPathAvailable", workerAvailable,
                "pythonPath", python.toString());
    }

    public int cleanExpiredJobs(Duration retention) throws IOException {
        Path uploads = projectRoot.resolve("uploads");
        if (!Files.isDirectory(uploads)) {
            return 0;
        }
        Instant now = Instant.now();
        int removed = 0;
        try (var directories = Files.list(uploads)) {
            for (Path directory : directories.filter(Files::isDirectory).toList()) {
                if (directory.getFileName().toString().equals(".partial")) {
                    continue;
                }
                JobState job = jobs.get(directory.getFileName().toString());
                if (job != null && (job.status == JobStatus.QUEUED
                        || job.status == JobStatus.PROCESSING)) {
                    continue;
                }
                Path snapshotPath = directory.resolve("job.json");
                Instant expiresAt;
                if (job != null) {
                    expiresAt = job.expiresAt;
                } else if (Files.isRegularFile(snapshotPath)) {
                    expiresAt = objectMapper.readValue(snapshotPath.toFile(), JobRecord.class).expiresAt();
                } else {
                    expiresAt = Files.readAttributes(directory, BasicFileAttributes.class)
                            .creationTime().toInstant().plus(retention);
                }
                if (expiresAt.isAfter(now)) {
                    continue;
                }
                try (var paths = Files.walk(directory)) {
                    for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(path);
                    }
                }
                jobs.remove(directory.getFileName().toString());
                jobRepository.delete(directory.getFileName().toString());
                removed++;
            }
        }
        return removed;
    }

    private void processJob(JobState job) {
        job.status = JobStatus.PROCESSING;
        job.stage = JobStage.ANALYSING;
        try {
            job.audioWarning = inspectAudioTracks(job.videoPath);
            persist(job);
            Path outputDirectory = job.videoPath.getParent().resolve("output");
            Files.createDirectories(outputDirectory);
            List<String> command = workerCommand(job, outputDirectory);
            JobSettings settings = job.settings;
            addRenderFlags(command, settings);
            command.addAll(List.of("--progress-file", job.progressPath.toString()));
            runWorker(command, job.videoPath.getParent(), job);
            job.clips = readClips(outputDirectory.resolve("metadata.json"));
            job.status = JobStatus.DONE;
            job.stage = JobStage.REVIEW;
            persist(job);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            job.fail("Processing was interrupted. Retry the job when you're ready.");
            persistAfterFailure(job);
        } catch (Exception exception) {
            job.fail(plainFailure(exception.getMessage()));
            persistAfterFailure(job);
        }
    }

    private List<String> workerCommand(JobState job, Path outputDirectory) throws IOException {
        JobSettings settings = job.settings;
        Path pipeline = projectRoot.resolve(Path.of("worker", "pipeline.py"));
        if (!Files.isRegularFile(pipeline)) {
            throw new IOException("Worker pipeline not found at " + pipeline);
        }
        List<String> command = new ArrayList<>(List.of(
                pythonPath().toString(),
                pipeline.toString(),
                job.videoPath.toString(),
                "--shape", settings.shape(),
                "--length", Integer.toString(settings.length()),
                "--top", Integer.toString(settings.top()),
                "--caption-size", Integer.toString(settings.captionSize()),
                "--caption-color", settings.captionColor(),
                "--caption-highlight-color", settings.captionHighlightColor(),
                "--audio-preset", settings.audioPreset(),
                "--output-dir", outputDirectory.toString()));
        if (settings.normalizeAudio()) {
            command.add("--normalize-audio");
        }
        return command;
    }

    private static void addRenderFlags(List<String> command, JobSettings settings) {
        if (settings.facecam() != null) {
            command.addAll(List.of("--facecam", settings.facecam()));
        } else if (settings.autoFacecam()) {
            command.add("--auto-facecam");
        }
        if (settings.captions()) {
            command.add("--captions");
        }
        if (settings.captionFont() != null) {
            command.addAll(List.of("--caption-font", settings.captionFont().toString()));
        }
        if (settings.manualTimes() != null) {
            command.addAll(List.of("--manual-times-file", settings.manualTimes().toString()));
        }
    }

    private void runWorker(List<String> command, Path jobDirectory, JobState job)
            throws IOException, InterruptedException {
        if (!Files.isRegularFile(pythonPath())) {
            throw new IOException("Python environment is not available.");
        }

        Path logPath = jobDirectory.resolve("worker.log");
        Process process = new ProcessBuilder(command)
                .directory(projectRoot.toFile())
                .redirectErrorStream(true)
                .redirectOutput(logPath.toFile())
                .start();
        long deadline = System.nanoTime() + WORKER_TIMEOUT.toNanos();
        try {
            while (!process.waitFor(500, TimeUnit.MILLISECONDS)) {
                if (job != null && Files.isRegularFile(job.progressPath)) {
                    String workerStage =
                            Files.readString(job.progressPath, StandardCharsets.UTF_8).strip();
                    try {
                        JobStage updatedStage = JobStage.valueOf(workerStage);
                        if (job.stage != updatedStage) {
                            job.stage = updatedStage;
                            persist(job);
                        }
                    } catch (IllegalArgumentException ignored) {
                        // Ignore incomplete progress-file writes and retain the last valid stage.
                    }
                }
                if (System.nanoTime() >= deadline) {
                    terminateProcessTree(process);
                    process.waitFor();
                    throw new IOException("Processing timed out.");
                }
            }
        } catch (InterruptedException exception) {
            terminateProcessTree(process);
            Thread.currentThread().interrupt();
            throw exception;
        }
        int exitCode = process.exitValue();
        if (exitCode != 0) {
            throw new IOException(plainFailure(readLogTail(logPath)));
        }
    }

    private void runWorkerQueued(List<String> command, Path jobDirectory)
            throws IOException, InterruptedException {
        CompletableFuture<Void> completion = new CompletableFuture<>();
        try {
            jobExecutor.execute(() -> {
                try {
                    runWorker(command, jobDirectory, null);
                    completion.complete(null);
                } catch (IOException | InterruptedException | RuntimeException exception) {
                    completion.completeExceptionally(exception);
                }
            });
        } catch (RuntimeException exception) {
            throw new TooManyRequestsException(
                    "The processing queue is full. Wait for a running job to finish, then try again.",
                    exception);
        }
        try {
            completion.get();
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof IOException ioException) {
                throw ioException;
            }
            if (cause instanceof InterruptedException interruptedException) {
                throw interruptedException;
            }
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IOException("Clip re-rendering could not be completed.", cause);
        }
    }

    private static void terminateProcessTree(Process process) {
        process.toHandle().descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    private static String readLogTail(Path logPath) throws IOException {
        if (!Files.isRegularFile(logPath)) {
            return "";
        }
        long size = Files.size(logPath);
        try (InputStream input = Files.newInputStream(logPath)) {
            input.skip(Math.max(0, size - 16_384));
            return new String(input.readNBytes(16_384), StandardCharsets.UTF_8);
        }
    }

    private static String plainFailure(String details) {
        String message = details == null ? "" : details.toLowerCase(Locale.ROOT);
        if (message.contains("too large") || message.contains("file size")
                || message.contains("maximum upload")) {
            return "This video is over the 2 GB upload limit. Choose a smaller file and try again.";
        }
        if (message.startsWith("this video is over the 2 gb upload limit")
                || message.startsWith("processing took too long")
                || message.startsWith("there isn't enough free disk space")
                || message.startsWith("ffmpeg couldn't render this video")
                || message.startsWith("we couldn't read this video")
                || message.startsWith("the local processing setup is incomplete")
                || message.startsWith("we couldn't process this video")) {
            return details;
        }
        if (message.contains("timed out") || message.contains("timeout")) {
            return "Processing took too long and timed out. Try a shorter recording, then retry.";
        }
        if (message.contains("no space left") || message.contains("disk full")
                || message.contains("not enough space")) {
            return "There isn't enough free disk space to finish this job. Free some space, then retry.";
        }
        if (message.contains("ffmpeg") || message.contains("calledprocesserror")) {
            return "FFmpeg couldn't render this video. Check that FFmpeg is installed and the video uses a supported codec, then retry.";
        }
        if (message.contains("no such file") || message.contains("not found")
                || message.contains("does not exist")
                || message.contains("invalid data") || message.contains("moov atom")
                || message.contains("corrupt") || message.contains("truncated")
                || message.contains("could not read")) {
            return "We couldn't read this video. Check that the MP4 or MKV plays locally, then retry.";
        }
        if (message.contains("python environment") || message.contains("worker pipeline")) {
            return "The local processing setup is incomplete. Set up the Python environment and worker dependencies, then retry.";
        }
        return "We couldn't process this video. Check that the MP4 or MKV plays locally and that you have free disk space, then retry.";
    }

    private List<Map<String, Object>> readClips(Path metadataPath) throws IOException {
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
        return List.copyOf(clips);
    }

    private static Map<String, Object> clipWithReview(
            Map<String, Object> clip, ClipReview review) {
        Map<String, Object> reviewedClip = new LinkedHashMap<>(clip);
        reviewedClip.put("kept", review == null ? null : review.kept());
        reviewedClip.put("reviewNote", review == null ? "" : review.note());
        return reviewedClip;
    }

    private static void removeDirectoryContents(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return;
        }
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                if (!path.equals(directory)) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private JobState findJob(String jobId) {
        JobState job = jobs.get(jobId);
        if (job == null) {
            throw new NoSuchElementException("Job not found.");
        }
        return job;
    }

    private Path pythonPath() {
        return projectRoot.resolve(
                System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win")
                        ? Path.of(".venv", "Scripts", "python.exe")
                        : Path.of(".venv", "bin", "python"));
    }

    private void validateOptions(
            MultipartFile file, String shape, int length, int top, String facecam,
            boolean autoFacecam, boolean captions, int captionSize, String captionColor,
            String captionHighlightColor, String audioPreset) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Select a non-empty MP4 or MKV video.");
        }
        if (file.getSize() > maxVideoBytes) {
            throw new IllegalArgumentException("Video upload exceeds the 2 GB limit.");
        }
        validateSettings(
                shape, length, top, facecam, autoFacecam, captions, captionSize,
                captionColor, captionHighlightColor, audioPreset);
    }

    private static void validateSettings(
            String shape, int length, int top, String facecam,
            boolean autoFacecam, boolean captions, int captionSize, String captionColor,
            String captionHighlightColor, String audioPreset) {
        if (!SHAPES.contains(shape)) {
            throw new IllegalArgumentException("Shape must be vertical, square, or horizontal.");
        }
        if (!LENGTHS.contains(length)) {
            throw new IllegalArgumentException("Length must be 15, 30, or 60 seconds.");
        }
        if (top < 1 || top > 10) {
            throw new IllegalArgumentException("Maximum clips must be between 1 and 10.");
        }
        if (captions && (captionSize < 16 || captionSize > 120)) {
            throw new IllegalArgumentException("Caption font size must be between 16 and 120.");
        }
        validateColor(captionColor, "Caption color");
        validateColor(captionHighlightColor, "Caption highlight color");
        if (!AUDIO_PRESETS.contains(audioPreset)) {
            throw new IllegalArgumentException("Select a supported audio preset.");
        }
        if (facecam != null && !facecam.isBlank()) {
            validateFacecam(facecam);
            if (!"vertical".equals(shape)) {
                throw new IllegalArgumentException("Facecam-on-top is only available for vertical clips.");
            }
        } else if (autoFacecam && !"vertical".equals(shape)) {
            throw new IllegalArgumentException("Facecam-on-top is only available for vertical clips.");
        }
    }

    private static Path validateFont(MultipartFile font) {
        if (font == null || font.isEmpty()) {
            return null;
        }
        if (font.getSize() > MAX_FONT_BYTES) {
            throw new IllegalArgumentException("Custom font upload must be 10 MB or smaller.");
        }
        String name = safeFilename(font.getOriginalFilename(), "font");
        String lowercaseName = name.toLowerCase(Locale.ROOT);
        if (!lowercaseName.endsWith(".ttf") && !lowercaseName.endsWith(".otf")) {
            throw new IllegalArgumentException("Custom fonts must use a .ttf or .otf extension.");
        }
        return Path.of(name);
    }

    private static String safeFilename(String originalName, String kind) {
        if (originalName == null || originalName.isBlank()) {
            throw new IllegalArgumentException("The uploaded " + kind + " must have a filename.");
        }
        String portableName = originalName.replace('\\', '/');
        String fileName = portableName.substring(portableName.lastIndexOf('/') + 1);
        if (fileName.isBlank() || fileName.equals(".") || fileName.equals("..")) {
            throw new IllegalArgumentException("The uploaded " + kind + " must have a valid filename.");
        }
        return fileName;
    }

    private static List<String> validateManualTimes(String manualTimes, int top) {
        if (manualTimes == null || manualTimes.isBlank()) {
            return List.of();
        }
        if (manualTimes.length() > 5_000) {
            throw new IllegalArgumentException("Manual timestamps must be 5,000 characters or fewer.");
        }
        List<String> lines = manualTimes.lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
        if (lines.size() > top) {
            throw new IllegalArgumentException("Manual timestamp rows cannot exceed Max clips.");
        }
        for (String line : lines) {
            String[] fields = line.split("\\s+");
            if (fields.length != 2 || !fields[1].matches("\\d{1,4}")) {
                throw new IllegalArgumentException("Manual timestamps must use one 'start duration' row per line.");
            }
            parseTimestamp(fields[0]);
            int duration = Integer.parseInt(fields[1]);
            if (duration < 1 || duration > 600) {
                throw new IllegalArgumentException("Manual clip durations must be between 1 and 600 seconds.");
            }
        }
        return lines;
    }

    private static double parseTimestamp(String timestamp) {
        String[] parts = timestamp.split(":", -1);
        if (parts.length < 2 || parts.length > 3) {
            throw new IllegalArgumentException("Manual start times must use mm:ss or hh:mm:ss.");
        }
        try {
            double seconds = Double.parseDouble(parts[parts.length - 1]);
            int minutes = Integer.parseInt(parts[parts.length - 2]);
            int hours = parts.length == 3 ? Integer.parseInt(parts[0]) : 0;
            if (!Double.isFinite(seconds) || seconds < 0 || seconds >= 60
                    || minutes < 0 || minutes >= 60 && parts.length == 3 || hours < 0) {
                throw new IllegalArgumentException("Manual timestamp fields are out of range.");
            }
            return hours * 3600.0 + minutes * 60.0 + seconds;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Manual start times must use mm:ss or hh:mm:ss.", exception);
        }
    }

    private static void validateColor(String color, String label) {
        if (color == null || !color.matches("#[0-9a-fA-F]{6}")) {
            throw new IllegalArgumentException(label + " must use #RRGGBB format.");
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

    static Path locateProjectRoot() {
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

    static String ownerLabelFor(String token) {
        if (token == null || token.isBlank()) {
            return "local";
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8));
            return "session-" + java.util.HexFormat.of().formatHex(digest, 0, 8);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }

    private synchronized JobResponse registerJob(
            String jobId, Path videoPath, JobSettings settings, String ownerLabel) throws IOException {
        String normalizedOwner = ownerLabel == null || ownerLabel.isBlank() ? "local" : ownerLabel;
        JobState job = null;
        try {
            ensureJobQuota(normalizedOwner);
            job = new JobState(jobId, videoPath, settings, retention, normalizedOwner);
            jobs.put(jobId, job);
            queueJob(job);
        } catch (RuntimeException | IOException exception) {
            jobs.remove(jobId);
            throw exception;
        }
        return job.toResponse();
    }

    private void ensureJobQuota(String ownerLabel) {
        Instant cutoff = Instant.now().minus(retention);
        long recentJobs = jobs.values().stream()
                .filter(job -> ownerLabel.equals(job.ownerLabel))
                .filter(job -> job.createdAt.isAfter(cutoff)
                        || job.status == JobStatus.QUEUED
                        || job.status == JobStatus.PROCESSING)
                .count();
        if (recentJobs >= maxJobsPerOwner) {
            throw new TooManyRequestsException(
                    "This session has reached its active/recent job limit. Wait for older jobs to expire, then try again.");
        }
    }

    private void queueJob(JobState job) throws IOException {
        job.status = JobStatus.QUEUED;
        job.stage = JobStage.QUEUED;
        persist(job);
        try {
            jobExecutor.execute(() -> processJob(job));
        } catch (RuntimeException exception) {
            job.fail("The processing queue is full. Wait for a running job to finish, then try again.");
            persistAfterFailure(job);
            throw new TooManyRequestsException(
                    "The processing queue is full. Wait for a running job to finish, then try again.",
                    exception);
        }
    }

    private void restoreJobs() {
        List<JobState> restart = new ArrayList<>();
        Instant now = Instant.now();
        try {
            jobRepository.loadAll().stream()
                    .sorted(Comparator.comparing(JobRecord::createdAt))
                    .forEach(record -> {
                        if (!record.expiresAt().isAfter(now)) {
                            return;
                        }
                        JobState restored = JobState.fromRecord(record);
                        jobs.put(restored.jobId, restored);
                        if (restored.status == JobStatus.QUEUED
                                || restored.status == JobStatus.PROCESSING) {
                            if (!Files.isRegularFile(restored.videoPath)) {
                                restored.fail(
                                        "The original video is missing. Upload it again to retry this job.");
                                persistAfterFailure(restored);
                            } else {
                                restored.status = JobStatus.QUEUED;
                                restored.stage = JobStage.QUEUED;
                                restart.add(restored);
                            }
                        }
                    });
            for (JobState job : restart) {
                queueJob(job);
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Could not restore saved clipAclip jobs.", exception);
        }
    }

    private void persist(JobState job) throws IOException {
        jobRepository.save(job.record());
    }

    private void persistAfterFailure(JobState job) {
        try {
            persist(job);
        } catch (IOException exception) {
            LOGGER.error("Could not persist failed job {}.", job.jobId, exception);
        }
    }

    private static void cleanupUnregisteredJob(Path jobDirectory, Exception originalException) {
        try {
            removeDirectoryContents(jobDirectory);
            Files.deleteIfExists(jobDirectory);
        } catch (IOException cleanupException) {
            originalException.addSuppressed(cleanupException);
        }
    }

    private String inspectAudioTracks(Path videoPath) {
        Path outputPath = videoPath.getParent().resolve("audio-streams.txt");
        try {
            Process process = new ProcessBuilder(
                    "ffprobe", "-v", "error", "-select_streams", "a",
                    "-show_entries", "stream=index", "-of", "csv=p=0",
                    videoPath.toString())
                    .redirectErrorStream(true)
                    .redirectOutput(outputPath.toFile())
                    .start();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                terminateProcessTree(process);
                return null;
            }
            if (process.exitValue() != 0 || !Files.isRegularFile(outputPath)) {
                return null;
            }
            long audioTracks = Files.readAllLines(outputPath, StandardCharsets.UTF_8).stream()
                    .filter(line -> !line.isBlank())
                    .count();
            if (audioTracks > 1) {
                return "Multiple audio tracks detected — make sure your mic and game audio are on Track 1 for speech detection";
            }
            return null;
        } catch (IOException exception) {
            LOGGER.debug("ffprobe could not inspect audio tracks for {}.", videoPath, exception);
            return null;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            try {
                Files.deleteIfExists(outputPath);
            } catch (IOException exception) {
                LOGGER.debug("Could not remove temporary audio inspection output.", exception);
            }
        }
    }

    private enum JobStatus {
        QUEUED,
        PROCESSING,
        DONE,
        FAILED
    }

    private enum JobStage {
        UPLOADED,
        QUEUED,
        ANALYSING,
        RANKING,
        RENDERING,
        REVIEW,
        FAILED
    }

    private record JobSettings(
            String shape,
            int length,
            int top,
            String facecam,
            boolean autoFacecam,
            boolean captions,
            int captionSize,
            String captionColor,
            String captionHighlightColor,
            Path captionFont,
            String audioPreset,
            boolean normalizeAudio,
            Path manualTimes) {}

    private static final class JobState {
        private final String jobId;
        private final Path videoPath;
        private final JobSettings settings;
        private final Instant createdAt;
        private volatile Instant updatedAt;
        private final Instant expiresAt;
        private final Path progressPath;
        private final Path reviewPath;
        private final String ownerLabel;
        private final Map<Integer, ClipReview> reviews = new java.util.concurrent.ConcurrentHashMap<>();
        private volatile JobStatus status = JobStatus.QUEUED;
        private volatile JobStage stage = JobStage.QUEUED;
        private volatile String error;
        private volatile String audioWarning;
        private volatile List<Map<String, Object>> clips = List.of();

        private JobState(
                String jobId,
                Path videoPath,
                JobSettings settings,
                Duration retention,
                String ownerLabel) {
            Instant createdAt = Instant.now();
            this.jobId = jobId;
            this.videoPath = videoPath;
            this.settings = settings;
            this.createdAt = createdAt;
            this.updatedAt = createdAt;
            this.expiresAt = createdAt.plus(retention);
            this.progressPath = videoPath.getParent().resolve("progress.txt");
            this.reviewPath = videoPath.getParent().resolve("review.json");
            this.ownerLabel = ownerLabel == null ? "local" : ownerLabel;
        }

        private JobState(
                String jobId,
                Path videoPath,
                JobSettings settings,
                Instant createdAt,
                Instant updatedAt,
                Instant expiresAt,
                String ownerLabel) {
            this.jobId = jobId;
            this.videoPath = videoPath;
            this.settings = settings;
            this.createdAt = createdAt;
            this.updatedAt = updatedAt == null ? createdAt : updatedAt;
            this.expiresAt = expiresAt == null ? createdAt.plus(Duration.ofHours(72)) : expiresAt;
            this.progressPath = videoPath.getParent().resolve("progress.txt");
            this.reviewPath = videoPath.getParent().resolve("review.json");
            this.ownerLabel = ownerLabel == null ? "local" : ownerLabel;
        }

        private static JobState fromRecord(JobRecord record) {
            JobRecord.Settings saved = record.settings();
            JobSettings settings = new JobSettings(
                    saved.shape(),
                    saved.length(),
                    saved.top(),
                    saved.facecam(),
                    saved.autoFacecam(),
                    saved.captions(),
                    saved.captionSize(),
                    saved.captionColor(),
                    saved.captionHighlightColor(),
                    saved.captionFont() == null ? null : Path.of(saved.captionFont()),
                    saved.audioPreset(),
                    saved.normalizeAudio(),
                    saved.manualTimes() == null ? null : Path.of(saved.manualTimes()));
            JobState restored = new JobState(
                    record.jobId(),
                    Path.of(record.videoPath()),
                    settings,
                    record.createdAt(),
                    record.updatedAt(),
                    record.expiresAt(),
                    record.ownerLabel());
            restored.status = JobStatus.valueOf(record.status());
            restored.stage = JobStage.valueOf(record.stage());
            restored.error = record.error();
            restored.audioWarning = record.audioWarning();
            restored.clips = record.clips() == null ? List.of() : record.clips();
            if (record.reviews() != null) {
                record.reviews().forEach((index, review) -> restored.reviews.put(
                        index, new ClipReview(review.kept(), review.note())));
            }
            return restored;
        }

        private JobRecord record() {
            updatedAt = Instant.now();
            Map<Integer, JobRecord.Review> savedReviews = new LinkedHashMap<>();
            reviews.forEach((index, review) -> savedReviews.put(
                    index, new JobRecord.Review(review.kept(), review.note())));
            JobRecord.Settings savedSettings = new JobRecord.Settings(
                    settings.shape(),
                    settings.length(),
                    settings.top(),
                    settings.facecam(),
                    settings.autoFacecam(),
                    settings.captions(),
                    settings.captionSize(),
                    settings.captionColor(),
                    settings.captionHighlightColor(),
                    settings.captionFont() == null ? null : settings.captionFont().toString(),
                    settings.audioPreset(),
                    settings.normalizeAudio(),
                    settings.manualTimes() == null ? null : settings.manualTimes().toString());
            return new JobRecord(
                    jobId,
                    videoPath.toString(),
                    videoPath.getParent().resolve("output").toString(),
                    savedSettings,
                    createdAt,
                    updatedAt,
                    expiresAt,
                    status.name(),
                    stage.name(),
                    error,
                    clips,
                    savedReviews,
                    ownerLabel,
                    audioWarning);
        }

        private void fail(String message) {
            error = message;
            status = JobStatus.FAILED;
            stage = JobStage.FAILED;
        }

        private JobResponse toResponse() {
            List<Map<String, Object>> reviewedClips = new ArrayList<>(clips.size());
            for (int index = 0; index < clips.size(); index++) {
                reviewedClips.add(clipWithReview(clips.get(index), reviews.get(index)));
            }
            return new JobResponse(
                    jobId,
                    status.name(),
                    stage.name(),
                    error,
                    List.copyOf(reviewedClips),
                    expiresAt,
                    ownerLabel,
                    audioWarning);
        }
    }

    public record RerenderRequest(double startSeconds, double endSeconds, String transcript) {}

    public record ClipReviewRequest(boolean kept, String note) {}

    private record ClipReview(boolean kept, String note) {}

    public record JobResponse(
            String jobId,
            String status,
            String stage,
            String error,
            List<Map<String, Object>> clips,
            Instant expiresAt,
            String ownerLabel,
            String audioWarning) {}

    public static class TooManyRequestsException extends RuntimeException {
        public TooManyRequestsException(String message) {
            super(message);
        }

        public TooManyRequestsException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}

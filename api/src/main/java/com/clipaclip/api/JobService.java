package com.clipaclip.api;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.time.Duration;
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
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public class JobService {
    private static final List<String> SHAPES = List.of("vertical", "square", "horizontal");
    private static final List<Integer> LENGTHS = List.of(15, 30, 60);
    private static final Set<String> AUDIO_PRESETS =
            Set.of("Off", "Voice Boost", "Balanced Broadcast", "Bass Punch");
    private static final long MAX_VIDEO_BYTES = 2L * 1024 * 1024 * 1024;
    private static final long MAX_FONT_BYTES = 10L * 1024 * 1024;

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
        validateOptions(file, shape, length, top, facecam, autoFacecam, captions,
                captionSize, captionColor, captionHighlightColor, audioPreset);
        String fileName = safeFilename(file.getOriginalFilename(), "video");
        String lowercaseName = fileName.toLowerCase(Locale.ROOT);
        if (!lowercaseName.endsWith(".mp4") && !lowercaseName.endsWith(".mkv")) {
            throw new IllegalArgumentException("Only MP4 and MKV videos are supported.");
        }
        Path fontPath = validateFont(captionFont);
        List<String> timestampLines = validateManualTimes(manualTimes, top);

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
        JobState job = new JobState(jobId, videoPath, settings);
        jobs.put(jobId, job);
        try {
            jobExecutor.execute(() -> processJob(job));
        } catch (RuntimeException exception) {
            jobs.remove(jobId);
            throw new IOException("Could not queue the video-processing job.", exception);
        }
        return job.toResponse();
    }

    public JobResponse getJob(String jobId) {
        return findJob(jobId).toResponse();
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
            runWorker(command);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("Clip re-rendering was interrupted.", exception);
        }
        job.clips = readClips(outputDirectory.resolve("metadata.json"));
        return job.clips.get(clipIndex);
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
        long cutoff = System.currentTimeMillis() - retention.toMillis();
        int removed = 0;
        try (var directories = Files.list(uploads)) {
            for (Path directory : directories.filter(Files::isDirectory).toList()) {
                JobState job = jobs.get(directory.getFileName().toString());
                if (job != null && (job.status == JobStatus.QUEUED
                        || job.status == JobStatus.PROCESSING)) {
                    continue;
                }
                if (Files.getLastModifiedTime(directory).toMillis() >= cutoff) {
                    continue;
                }
                try (var paths = Files.walk(directory)) {
                    for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(path);
                    }
                }
                jobs.remove(directory.getFileName().toString());
                removed++;
            }
        }
        return removed;
    }

    private void processJob(JobState job) {
        job.status = JobStatus.PROCESSING;
        try {
            Path outputDirectory = job.videoPath.getParent().resolve("output");
            Files.createDirectories(outputDirectory);
            List<String> command = workerCommand(job, outputDirectory);
            JobSettings settings = job.settings;
            addRenderFlags(command, settings);
            runWorker(command);
            job.clips = readClips(outputDirectory.resolve("metadata.json"));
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

    private void runWorker(List<String> command) throws IOException, InterruptedException {
        if (!Files.isRegularFile(pythonPath())) {
            throw new IOException("Python environment not found at " + pythonPath());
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

    private static void validateOptions(
            MultipartFile file, String shape, int length, int top, String facecam,
            boolean autoFacecam, boolean captions, int captionSize, String captionColor,
            String captionHighlightColor, String audioPreset) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Select a non-empty MP4 or MKV video.");
        }
        if (file.getSize() > MAX_VIDEO_BYTES) {
            throw new IllegalArgumentException("Video upload exceeds the 2 GB limit.");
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
        private volatile JobStatus status = JobStatus.QUEUED;
        private volatile String error;
        private volatile List<Map<String, Object>> clips = List.of();

        private JobState(String jobId, Path videoPath, JobSettings settings) {
            this.jobId = jobId;
            this.videoPath = videoPath;
            this.settings = settings;
        }

        private void fail(String message) {
            error = message;
            status = JobStatus.FAILED;
        }

        private JobResponse toResponse() {
            return new JobResponse(jobId, status.name(), error, clips);
        }
    }

    public record RerenderRequest(double startSeconds, double endSeconds, String transcript) {}

    public record JobResponse(
            String jobId,
            String status,
            String error,
            List<Map<String, Object>> clips) {}
}

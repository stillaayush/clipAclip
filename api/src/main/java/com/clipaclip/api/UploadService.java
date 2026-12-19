package com.clipaclip.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public class UploadService {
    public static final int CHUNK_SIZE = 8 * 1024 * 1024;
    private static final long MAX_UPLOAD_BYTES = 2L * 1024 * 1024 * 1024;

    private final ObjectMapper objectMapper;
    private final JobService jobService;
    private final Path partialUploads;
    private final int maxActivePerOwner;
    private final long maxUploadBytes;
    private final Duration retention;

    @Autowired
    public UploadService(
            ObjectMapper objectMapper,
            JobService jobService,
            @Value("${clipaclip.uploads.max-active-per-token:3}") int maxActivePerOwner,
            @Value("${clipaclip.uploads.max-size-bytes:2147483648}") long maxUploadBytes,
            @Value("${clipaclip.cleanup.retention-hours:72}") long retentionHours) {
        this(
                objectMapper, jobService, JobService.locateProjectRoot().resolve("uploads"),
                maxActivePerOwner, maxUploadBytes, Duration.ofHours(retentionHours));
    }

    UploadService(
            ObjectMapper objectMapper,
            JobService jobService,
            Path uploadsDirectory,
            int maxActivePerOwner,
            long maxUploadBytes) {
        this(objectMapper, jobService, uploadsDirectory, maxActivePerOwner, maxUploadBytes, Duration.ofHours(72));
    }

    UploadService(
            ObjectMapper objectMapper,
            JobService jobService,
            Path uploadsDirectory,
            int maxActivePerOwner,
            long maxUploadBytes,
            Duration retention) {
        if (maxActivePerOwner < 1) {
            throw new IllegalArgumentException("The active upload limit must be at least one.");
        }
        if (maxUploadBytes < 1 || maxUploadBytes > MAX_UPLOAD_BYTES) {
            throw new IllegalArgumentException("The configured upload limit must be between 1 byte and 2 GB.");
        }
        this.objectMapper = objectMapper.findAndRegisterModules();
        this.jobService = jobService;
        this.partialUploads = uploadsDirectory.resolve(".partial");
        this.maxActivePerOwner = maxActivePerOwner;
        this.maxUploadBytes = maxUploadBytes;
        this.retention = retention;
    }

    public synchronized UploadStatus init(UploadInitRequest request, MultipartFile captionFont, String ownerLabel)
            throws IOException {
        if (request == null || request.options() == null) {
            throw new IllegalArgumentException("Upload settings are missing.");
        }
        if (request.size() < 1 || request.size() > maxUploadBytes) {
            throw new IllegalArgumentException("Video upload exceeds the 2 GB limit or is empty.");
        }
        String fileName = safeFilename(request.fileName());
        String lowercaseName = fileName.toLowerCase(Locale.ROOT);
        if (!lowercaseName.endsWith(".mp4") && !lowercaseName.endsWith(".mkv")) {
            throw new IllegalArgumentException("Only MP4 and MKV videos are supported.");
        }
        validateFont(captionFont);
        String owner = ownerLabel == null || ownerLabel.isBlank() ? "local" : ownerLabel;
        jobService.ensureCanCreateJob(owner);
        enforceUploadLimit(owner);
        int chunks = (int) ((request.size() + CHUNK_SIZE - 1) / CHUNK_SIZE);
        String uploadId = UUID.randomUUID().toString();
        Path directory = uploadDirectory(uploadId);
        Files.createDirectories(directory);
        String fontName = null;
        if (captionFont != null && !captionFont.isEmpty()) {
            fontName = safeFilename(captionFont.getOriginalFilename());
            captionFont.transferTo(directory.resolve("caption-font-" + fontName));
        }
        UploadManifest manifest = new UploadManifest(
                uploadId,
                fileName,
                request.size(),
                CHUNK_SIZE,
                chunks,
                owner,
                Instant.now(),
                request.options(),
                fontName,
                null);
        saveManifest(directory, manifest);
        return status(manifest);
    }

    public UploadStatus status(String uploadId, String ownerLabel) throws IOException {
        UploadManifest manifest = readManifest(uploadId, ownerLabel);
        return status(manifest);
    }

    public synchronized void saveChunk(String uploadId, int index, String ownerLabel, byte[] bytes)
            throws IOException {
        UploadManifest manifest = readManifest(uploadId, ownerLabel);
        if (manifest.completedJob() != null) {
            throw new IllegalArgumentException("This upload has already been completed.");
        }
        if (index < 0 || index >= manifest.chunkCount()) {
            throw new IllegalArgumentException("The upload chunk index is out of range.");
        }
        long offset = (long) index * manifest.chunkSize();
        int expectedBytes = (int) Math.min(manifest.chunkSize(), manifest.size() - offset);
        if (bytes == null || bytes.length != expectedBytes) {
            throw new IllegalArgumentException("The uploaded chunk has an unexpected size.");
        }
        Path directory = uploadDirectory(uploadId);
        Path target = directory.resolve("chunk-" + index);
        Path temporary = directory.resolve("chunk-" + index + ".tmp");
        Files.write(temporary, bytes);
        moveAtomically(temporary, target);
    }

    public synchronized JobService.JobResponse complete(String uploadId, String ownerLabel) throws IOException {
        UploadManifest manifest = readManifest(uploadId, ownerLabel);
        if (manifest.completedJob() != null) {
            return manifest.completedJob();
        }
        jobService.ensureCanCreateJob(manifest.ownerLabel());
        Path directory = uploadDirectory(uploadId);
        Path assembled = directory.resolve("assembled-video.tmp");
        long totalBytes = 0;
        try (OutputStream output = Files.newOutputStream(assembled)) {
            for (int index = 0; index < manifest.chunkCount(); index++) {
                Path chunk = directory.resolve("chunk-" + index);
                int expectedBytes = (int) Math.min(
                        manifest.chunkSize(),
                        manifest.size() - (long) index * manifest.chunkSize());
                if (!Files.isRegularFile(chunk) || Files.size(chunk) != expectedBytes) {
                    throw new IllegalArgumentException(
                            "Upload is incomplete. Resume the missing chunks before completing it.");
                }
                totalBytes += Files.copy(chunk, output);
            }
        }
        if (totalBytes != manifest.size() || totalBytes > maxUploadBytes) {
            throw new IllegalArgumentException("The assembled video does not match the declared upload size.");
        }
        Path assembledVideo = directory.resolve("assembled-video");
        moveAtomically(assembled, assembledVideo);
        Path font = manifest.fontName() == null
                ? null
                : directory.resolve("caption-font-" + manifest.fontName());
        JobService.JobResponse response = jobService.createJobFromPath(
                assembledVideo,
                manifest.fileName(),
                font,
                manifest.options(),
                manifest.ownerLabel());
        saveManifest(directory, new UploadManifest(
                manifest.uploadId(),
                manifest.fileName(),
                manifest.size(),
                manifest.chunkSize(),
                manifest.chunkCount(),
                manifest.ownerLabel(),
                manifest.createdAt(),
                manifest.options(),
                manifest.fontName(),
                response));
        for (int index = 0; index < manifest.chunkCount(); index++) {
            Files.deleteIfExists(directory.resolve("chunk-" + index));
        }
        Files.deleteIfExists(directory.resolve("assembled-video"));
        if (manifest.fontName() != null) {
            Files.deleteIfExists(directory.resolve("caption-font-" + manifest.fontName()));
        }
        return response;
    }

    public int cleanAbandoned(Duration retention) throws IOException {
        if (!Files.isDirectory(partialUploads)) {
            return 0;
        }
        Instant cutoff = Instant.now().minus(retention);
        int removed = 0;
        try (var directories = Files.list(partialUploads)) {
            for (Path directory : directories.filter(Files::isDirectory).toList()) {
                Path manifestPath = directory.resolve("upload.json");
                Instant createdAt = Files.isRegularFile(manifestPath)
                        ? objectMapper.readValue(manifestPath.toFile(), UploadManifest.class).createdAt()
                        : Files.getLastModifiedTime(directory).toInstant();
                if (createdAt.isAfter(cutoff)) {
                    continue;
                }
                removeUploadDirectory(directory);
                removed++;
            }
        }
        return removed;
    }

    private UploadStatus status(UploadManifest manifest) throws IOException {
        Path directory = uploadDirectory(manifest.uploadId());
        List<Integer> received = new ArrayList<>();
        for (int index = 0; index < manifest.chunkCount(); index++) {
            Path chunk = directory.resolve("chunk-" + index);
            long expectedBytes = Math.min(
                    manifest.chunkSize(),
                    manifest.size() - (long) index * manifest.chunkSize());
            if (Files.isRegularFile(chunk) && Files.size(chunk) == expectedBytes) {
                received.add(index);
            }
        }
        return new UploadStatus(
                manifest.uploadId(),
                manifest.size(),
                manifest.chunkSize(),
                manifest.chunkCount(),
                List.copyOf(received),
                manifest.completedJob());
    }

    private UploadManifest readManifest(String uploadId, String ownerLabel) throws IOException {
        Path path = uploadDirectory(uploadId).resolve("upload.json");
        if (!Files.isRegularFile(path)) {
            throw new java.util.NoSuchElementException("Upload session not found.");
        }
        UploadManifest manifest = objectMapper.readValue(path.toFile(), UploadManifest.class);
        if (!manifest.ownerLabel().equals(ownerLabel)) {
            throw new java.util.NoSuchElementException("Upload session not found.");
        }
        return manifest;
    }

    private void enforceUploadLimit(String ownerLabel) throws IOException {
        if (!Files.isDirectory(partialUploads)) {
            return;
        }
        long active = 0;
        try (var directories = Files.list(partialUploads)) {
            for (Path directory : directories.filter(Files::isDirectory).toList()) {
                Path path = directory.resolve("upload.json");
                if (!Files.isRegularFile(path)) {
                    continue;
                }
                UploadManifest manifest = objectMapper.readValue(path.toFile(), UploadManifest.class);
                if (manifest.completedJob() == null
                        && ownerLabel.equals(manifest.ownerLabel())
                        && manifest.createdAt().plus(retention).isAfter(Instant.now())) {
                    active++;
                }
            }
        }
        if (active >= maxActivePerOwner) {
            throw new JobService.TooManyRequestsException(
                    "This session already has several uploads in progress. Resume or finish one before starting another.");
        }
    }

    private void saveManifest(Path directory, UploadManifest manifest) throws IOException {
        Path target = directory.resolve("upload.json");
        Path temporary = directory.resolve("upload.json.tmp");
        objectMapper.writeValue(temporary.toFile(), manifest);
        moveAtomically(temporary, target);
    }

    private static void validateFont(MultipartFile font) {
        if (font == null || font.isEmpty()) {
            return;
        }
        String name = safeFilename(font.getOriginalFilename()).toLowerCase(Locale.ROOT);
        if (font.getSize() > 10L * 1024 * 1024) {
            throw new IllegalArgumentException("Custom font upload must be 10 MB or smaller.");
        }
        if (!name.endsWith(".ttf") && !name.endsWith(".otf")) {
            throw new IllegalArgumentException("Custom fonts must use a .ttf or .otf extension.");
        }
    }

    private static String safeFilename(String originalName) {
        if (originalName == null || originalName.isBlank()) {
            throw new IllegalArgumentException("The uploaded video must have a filename.");
        }
        String portable = originalName.replace('\\', '/');
        String fileName = portable.substring(portable.lastIndexOf('/') + 1);
        if (fileName.isBlank() || fileName.equals(".") || fileName.equals("..")) {
            throw new IllegalArgumentException("The uploaded file must have a valid filename.");
        }
        return fileName;
    }

    private Path uploadDirectory(String uploadId) {
        try {
            String safeId = UUID.fromString(uploadId).toString();
            return partialUploads.resolve(safeId);
        } catch (IllegalArgumentException exception) {
            throw new java.util.NoSuchElementException("Upload session not found.");
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(
                    source,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException exception) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void removeUploadDirectory(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    public record UploadOptions(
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
            String manualTimes) {}

    public record UploadInitRequest(String fileName, long size, UploadOptions options) {}

    public record UploadStatus(
            String uploadId,
            long size,
            int chunkSize,
            int chunkCount,
            List<Integer> receivedChunks,
            JobService.JobResponse completedJob) {}

    private record UploadManifest(
            String uploadId,
            String fileName,
            long size,
            int chunkSize,
            int chunkCount,
            String ownerLabel,
            Instant createdAt,
            UploadOptions options,
            String fontName,
            JobService.JobResponse completedJob) {}
}

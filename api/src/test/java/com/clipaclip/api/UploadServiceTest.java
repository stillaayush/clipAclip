package com.clipaclip.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UploadServiceTest {
    @TempDir
    Path tempDirectory;

    @Test
    void chunkUploadsResumeFromDiskAndCompleteIdempotently() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        Path uploads = tempDirectory.resolve("uploads");
        DiskJobRepository repository = new DiskJobRepository(mapper, uploads);
        JobService jobs = new JobService(
                mapper, task -> {}, 72, repository, 5, 2L * 1024 * 1024 * 1024, tempDirectory);
        UploadService firstInstance = new UploadService(mapper, jobs, uploads, 3, 2L * 1024 * 1024 * 1024);
        byte[] sourceBytes = "video-bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        UploadService.UploadOptions options = new UploadService.UploadOptions(
                "vertical", 30, 2, null, false, false, 52,
                "#FFFFFF", "#9AF25C", "Off", false, null);
        UploadService.UploadStatus initialized = firstInstance.init(
                new UploadService.UploadInitRequest("recording.mp4", sourceBytes.length, options),
                null,
                "session-test");
        firstInstance.saveChunk(initialized.uploadId(), 0, "session-test", sourceBytes);

        UploadService afterRestart = new UploadService(mapper, jobs, uploads, 3, 2L * 1024 * 1024 * 1024);
        assertEquals(
                java.util.List.of(0),
                afterRestart.status(initialized.uploadId(), "session-test").receivedChunks());

        JobService.JobResponse completed = afterRestart.complete(initialized.uploadId(), "session-test");
        assertEquals("QUEUED", completed.status());
        Path savedVideo = uploads.resolve(completed.jobId()).resolve("recording.mp4");
        assertTrue(Files.isRegularFile(savedVideo));
        assertEquals(
                "video-bytes",
                Files.readString(savedVideo, java.nio.charset.StandardCharsets.UTF_8));

        JobService.JobResponse repeatedCompletion =
                afterRestart.complete(initialized.uploadId(), "session-test");
        assertEquals(completed.jobId(), repeatedCompletion.jobId());
        assertNotNull(afterRestart.status(initialized.uploadId(), "session-test").completedJob());
    }

    @Test
    void jobRepositoryReloadsQueuedJobsAndRequeuesThemAfterRestart() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        Path uploads = tempDirectory.resolve("uploads");
        DiskJobRepository repository = new DiskJobRepository(mapper, uploads);
        ArrayList<Runnable> firstQueue = new ArrayList<>();
        JobService firstRun = new JobService(
                mapper, firstQueue::add, 72, repository, 5, 2L * 1024 * 1024 * 1024, tempDirectory);
        org.springframework.mock.web.MockMultipartFile video =
                new org.springframework.mock.web.MockMultipartFile(
                        "file", "recording.mp4", "video/mp4", new byte[] {1, 2, 3});
        JobService.JobResponse created = firstRun.createJob(
                video, null, "vertical", 30, 2, null, false, false, 52,
                "#FFFFFF", "#9AF25C", "Off", false, null, "session-test");

        ArrayList<Runnable> restartedQueue = new ArrayList<>();
        JobService afterRestart = new JobService(
                mapper, restartedQueue::add, 72, repository, 5, 2L * 1024 * 1024 * 1024, tempDirectory);

        assertEquals(created.jobId(), afterRestart.getJob(created.jobId()).jobId());
        assertEquals("QUEUED", afterRestart.getJob(created.jobId()).status());
        assertEquals(1, restartedQueue.size());
        assertTrue(Files.isRegularFile(uploads.resolve(created.jobId()).resolve("job.json")));
    }

    @Test
    void rejectsJobsWhenSessionActiveRecentQuotaIsReached() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        Path uploads = tempDirectory.resolve("uploads");
        JobService jobs = new JobService(
                mapper,
                task -> {},
                72,
                new DiskJobRepository(mapper, uploads),
                1,
                2L * 1024 * 1024 * 1024,
                tempDirectory);
        org.springframework.mock.web.MockMultipartFile first =
                new org.springframework.mock.web.MockMultipartFile(
                        "file", "first.mp4", "video/mp4", new byte[] {1});
        org.springframework.mock.web.MockMultipartFile second =
                new org.springframework.mock.web.MockMultipartFile(
                        "file", "second.mp4", "video/mp4", new byte[] {2});
        JobService.JobResponse job = jobs.createJob(
                first, null, "vertical", 30, 2, null, false, false, 52,
                "#FFFFFF", "#9AF25C", "Off", false, null, "same-session");

        assertThrows(
                JobService.TooManyRequestsException.class,
                () -> jobs.createJob(
                        second, null, "vertical", 30, 2, null, false, false, 52,
                        "#FFFFFF", "#9AF25C", "Off", false, null, "same-session"));
        assertTrue(Files.exists(uploads.resolve(job.jobId()).resolve("job.json")));
    }
}

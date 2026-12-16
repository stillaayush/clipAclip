package com.clipaclip.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class JobControllerTest {
    @TempDir
    Path tempDirectory;

    private StubJobService jobService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        jobService = new StubJobService();
        mockMvc = MockMvcBuilders.standaloneSetup(
                new JobController(jobService, new ApiRateLimiter())).build();
    }

    @Test
    void servesMp4ByteRangesForVideoSeeking() throws Exception {
        Path clip = tempDirectory.resolve("clip.mp4");
        Files.writeString(clip, "0123456789", StandardCharsets.UTF_8);
        jobService.clipPath = clip;

        mockMvc.perform(get("/api/jobs/job-id/clips/clip.mp4").header("Range", "bytes=2-5"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string("Accept-Ranges", "bytes"))
                .andExpect(header().string("Content-Range", "bytes 2-5/10"))
                .andExpect(content().bytes("2345".getBytes(StandardCharsets.UTF_8)));
    }

    private static class StubJobService extends JobService {
        private Path clipPath;

        private StubJobService() {
            super(new ObjectMapper(), Runnable::run);
        }

        @Override
        public Path getClipPath(String jobId, String filename) {
            return clipPath;
        }
    }
}

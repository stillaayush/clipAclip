package com.clipaclip.api;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.task.TaskExecutor;

@SpringBootTest(properties = {
    "clipaclip.access-code=test-access-code",
    "clipaclip.jobs.max-concurrent=1",
    "clipaclip.jobs.queue-capacity=4"
})
class ApiContextTest {
    @Autowired
    private JobRepository jobRepository;

    @Autowired
    @Qualifier("jobExecutor")
    private TaskExecutor jobExecutor;

    @Test
    void startsWithLocalDiskPersistenceAndAConfiguredJobQueue() {
        assertNotNull(jobRepository);
        assertNotNull(jobExecutor);
    }
}

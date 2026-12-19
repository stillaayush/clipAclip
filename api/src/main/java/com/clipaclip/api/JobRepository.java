package com.clipaclip.api;

import java.io.IOException;
import java.util.List;

public interface JobRepository {
    void save(JobRecord record) throws IOException;

    List<JobRecord> loadAll() throws IOException;

    void delete(String jobId) throws IOException;
}

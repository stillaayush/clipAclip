package com.clipaclip.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class DiskJobRepository implements JobRepository {
    private final ObjectMapper objectMapper;
    private final Path uploadsDirectory;

    @Autowired
    public DiskJobRepository(ObjectMapper objectMapper) {
        this(objectMapper, JobService.locateProjectRoot().resolve("uploads"));
    }

    DiskJobRepository(ObjectMapper objectMapper, Path uploadsDirectory) {
        this.objectMapper = objectMapper.findAndRegisterModules();
        this.uploadsDirectory = uploadsDirectory;
    }

    @Override
    public void save(JobRecord record) throws IOException {
        Path directory = uploadsDirectory.resolve(record.jobId());
        Files.createDirectories(directory);
        Path target = directory.resolve("job.json");
        Path temporary = directory.resolve("job.json.tmp");
        objectMapper.writeValue(temporary.toFile(), record);
        try {
            Files.move(
                    temporary,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException exception) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    @Override
    public List<JobRecord> loadAll() throws IOException {
        if (!Files.isDirectory(uploadsDirectory)) {
            return List.of();
        }
        List<JobRecord> records = new ArrayList<>();
        try (var directories = Files.list(uploadsDirectory)) {
            for (Path directory : directories.filter(Files::isDirectory).toList()) {
                Path snapshotPath = directory.resolve("job.json");
                if (Files.isRegularFile(snapshotPath)) {
                    records.add(objectMapper.readValue(snapshotPath.toFile(), JobRecord.class));
                }
            }
        }
        return List.copyOf(records);
    }

    @Override
    public void delete(String jobId) throws IOException {
        Files.deleteIfExists(uploadsDirectory.resolve(jobId).resolve("job.json"));
    }
}

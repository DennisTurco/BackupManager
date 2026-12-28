package backupmanager.api.routes;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.ExecutionException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import backupmanager.BackupOperations;
import backupmanager.Entities.BackupExecutionContext;
import backupmanager.Entities.ConfigurationBackup;
import backupmanager.Entities.TimeInterval;
import backupmanager.Entities.ZippingContext;
import backupmanager.Enums.BackupTriggerType;
import backupmanager.Exceptions.BackupDeletionException;
import backupmanager.Helpers.BackupHelper;
import backupmanager.Services.ZippingThread;
import backupmanager.database.Repositories.BackupConfigurationRepository;
import backupmanager.database.Repositories.BackupRequestRepository;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;

public class BackupRoutes {

    private static final Logger logger = LoggerFactory.getLogger(BackupRoutes.class);

    public static void register(Javalin app) {
        app.get("/api/backups", BackupRoutes::getAll);
        app.post("/api/backups", BackupRoutes::create);
        // Static path: must come before /api/backups/{id}
        app.get("/api/backups/missing-paths", BackupRoutes::getMissingPaths);
        app.get("/api/backups/{id}", BackupRoutes::getById);
        app.put("/api/backups/{id}", BackupRoutes::update);
        app.delete("/api/backups/{id}", BackupRoutes::delete);
        app.post("/api/backups/{id}/run", BackupRoutes::runBackup);
        app.post("/api/backups/{id}/interrupt", BackupRoutes::interruptBackup);
    }

    private static void getAll(Context ctx) {
        List<ConfigurationBackup> backups = BackupConfigurationRepository.getBackupList();
        ctx.json(backups);
    }

    /**
     * Configurations that cannot run because their source or destination is gone. Such runs never
     * start, so they leave no row in the history: without this the UI would keep showing "Completed".
     * Separate from the list because checking an unreachable network path can take many seconds.
     */
    private static void getMissingPaths(Context ctx) throws InterruptedException {
        List<ConfigurationBackup> backups = BackupConfigurationRepository.getBackupList();
        List<CompletableFuture<MissingPath>> checks = new ArrayList<>();
        for (ConfigurationBackup b : backups) {
            CompletableFuture<MissingPath> check = new CompletableFuture<>();
            Thread.ofVirtual().start(() -> {
                try {
                    check.complete(findMissingPath(b.getTargetPath(), b.getDestinationPath()));
                } catch (RuntimeException e) {
                    check.completeExceptionally(e);
                }
            });
            checks.add(check);
        }

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        List<MissingPathDto> missing = new ArrayList<>();
        for (int i = 0; i < checks.size(); i++) {
            try {
                MissingPath path = checks.get(i).get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                if (path != null) missing.add(new MissingPathDto(backups.get(i).getId(), path));
            } catch (TimeoutException | ExecutionException e) {
                // unknown is not missing: say nothing rather than raise a false alarm
                logger.debug("Paths of backup {} not checked: {}", backups.get(i).getId(), e.toString());
            }
        }
        ctx.json(missing);
    }

    /** @return the path that prevents the backup from running, or null if both exist */
    public static MissingPath findMissingPath(String source, String destination) {
        if (source == null || source.isBlank() || !Files.exists(Path.of(source))) return MissingPath.SOURCE;
        if (destination == null || destination.isBlank() || !Files.exists(Path.of(destination))) return MissingPath.DESTINATION;
        return null;
    }

    private static void getById(Context ctx) {
        int id = Integer.parseInt(ctx.pathParam("id"));
        ConfigurationBackup backup = BackupConfigurationRepository.getBackupById(id);
        if (backup == null) throw new NotFoundResponse("Backup not found: " + id);
        ctx.json(backup);
    }

    private static void create(Context ctx) {
        BackupRequest req = ctx.bodyAsClass(BackupRequest.class);

        Validation v = validate(req, null);
        if (v.error() != null) {
            ctx.status(v.status()).json(new ErrorMsg(v.error()));
            return;
        }

        TimeInterval ti = v.interval();
        LocalDateTime nextDate = (req.automatic() && ti != null) ? BackupHelper.getNexDateBackup(ti) : null;
        ConfigurationBackup backup = new ConfigurationBackup(
            req.name().trim(), req.targetPath(), req.destinationPath(),
            null, req.automatic(), nextDate, ti,
            req.notes(), LocalDateTime.now(), LocalDateTime.now(), 0, req.maxToKeep()
        );
        BackupConfigurationRepository.insertBackup(backup);

        // Return the stored row (with its id); a failed insert must not look like a success
        ConfigurationBackup saved = BackupConfigurationRepository.getBackupByName(backup.getName());
        if (saved == null) {
            ctx.status(500).json(new ErrorMsg("Unable to save the backup configuration"));
            return;
        }
        ctx.status(201).json(saved);
    }

    private static void update(Context ctx) {
        int id = Integer.parseInt(ctx.pathParam("id"));
        ConfigurationBackup existing = BackupConfigurationRepository.getBackupById(id);
        if (existing == null) throw new NotFoundResponse("Backup not found: " + id);

        BackupRequest req = ctx.bodyAsClass(BackupRequest.class);

        Validation v = validate(req, id);
        if (v.error() != null) {
            ctx.status(v.status()).json(new ErrorMsg(v.error()));
            return;
        }

        // The interval is kept even when automatic backups are off, so turning them back on restores it
        TimeInterval ti = v.interval();
        // Recompute nextBackupDate when automatic is being turned on or the interval changed
        LocalDateTime nextDate;
        if (!req.automatic()) {
            nextDate = null;
        } else if (ti == null) {
            nextDate = existing.getNextBackupDate();
        } else {
            boolean wasAutomatic = existing.isAutomatic();
            boolean intervalChanged = existing.getTimeIntervalBackup() == null
                || existing.getTimeIntervalBackup().days()    != ti.days()
                || existing.getTimeIntervalBackup().hours()   != ti.hours()
                || existing.getTimeIntervalBackup().minutes() != ti.minutes();
            nextDate = (!wasAutomatic || intervalChanged)
                ? BackupHelper.getNexDateBackup(ti)
                : existing.getNextBackupDate();
        }
        ConfigurationBackup updated = new ConfigurationBackup(
            id, req.name().trim(), req.targetPath(), req.destinationPath(),
            existing.getLastBackupDate(), req.automatic(), nextDate, ti,
            req.notes(), existing.getCreationDate(), LocalDateTime.now(),
            existing.getCount(), req.maxToKeep()
        );
        BackupConfigurationRepository.updateBackup(updated);
        ctx.json(updated);
    }

    private static void delete(Context ctx) {
        int id = Integer.parseInt(ctx.pathParam("id"));
        ConfigurationBackup existing = BackupConfigurationRepository.getBackupById(id);
        if (existing == null) throw new NotFoundResponse("Backup not found: " + id);
        try {
            BackupConfigurationRepository.deleteBackup(id);
            ctx.status(204);
        } catch (BackupDeletionException e) {
            ctx.status(409).json(new ErrorMsg(e.getMessage()));
        }
    }

    private static void runBackup(Context ctx) {
        int id = Integer.parseInt(ctx.pathParam("id"));
        ConfigurationBackup backup = BackupConfigurationRepository.getBackupById(id);
        if (backup == null) throw new NotFoundResponse("Backup not found: " + id);

        if (BackupOperations.isBackupInFlight()) {
            ctx.status(409).json(new ErrorMsg("A backup is already running"));
            return;
        }

        // Validate paths here so we can return a proper HTTP error
        // instead of letting the check fail silently inside a headless virtual thread
        String src  = backup.getTargetPath();
        String dest = backup.getDestinationPath();
        if (src == null || src.isBlank() || dest == null || dest.isBlank()) {
            ctx.status(422).json(new ErrorMsg("Source or destination path is empty"));
            return;
        }
        if (!Files.exists(Path.of(src))) {
            ctx.status(422).json(new ErrorMsg("Source path does not exist: " + src));
            return;
        }
        if (!Files.exists(Path.of(dest))) {
            ctx.status(422).json(new ErrorMsg("Destination path does not exist: " + dest));
            return;
        }
        if (src.equals(dest)) {
            ctx.status(422).json(new ErrorMsg("Source and destination paths cannot be the same"));
            return;
        }

        ZippingContext zCtx = new ZippingContext(BackupExecutionContext.create(backup));
        Thread.ofVirtual().start(() -> {
            try {
                BackupOperations.requestSingleBackup(zCtx, BackupTriggerType.API);
            } catch (Exception e) {
                logger.error("Backup {} failed in background thread: {}", id, e.getMessage(), e);
            }
        });

        ctx.status(202).json(new ErrorMsg("Backup started"));
    }

    private static void interruptBackup(Context ctx) {
        int id = Integer.parseInt(ctx.pathParam("id"));
        ConfigurationBackup backup = BackupConfigurationRepository.getBackupById(id);
        if (backup == null) throw new NotFoundResponse("Backup not found: " + id);

        if (BackupRequestRepository.getLastBackupInProgressByConfigurationId(id) == null) {
            ctx.status(409).json(new ErrorMsg("No backup is currently running for this configuration"));
            return;
        }

        boolean interrupted = ZippingThread.interruptCurrentTask();
        if (!interrupted) {
            ctx.status(409).json(new ErrorMsg("No backup is currently running"));
            return;
        }

        ctx.status(202).json(new ErrorMsg("Backup interruption requested"));
    }

    private record Validation(int status, String error, TimeInterval interval) {
        static Validation fail(int status, String error) { return new Validation(status, error, null); }
    }

    /** Shared checks for create/update. {@code currentId} is null when creating. */
    private static Validation validate(BackupRequest req, Integer currentId) {
        if (req.name() == null || req.name().isBlank())
            return Validation.fail(422, "Backup name is required");
        if (req.targetPath() == null || req.targetPath().isBlank() || req.destinationPath() == null || req.destinationPath().isBlank())
            return Validation.fail(422, "Source and destination paths are required");
        if (!Files.exists(Path.of(req.targetPath())))
            return Validation.fail(422, "Source path does not exist: " + req.targetPath());
        if (!Files.exists(Path.of(req.destinationPath())))
            return Validation.fail(422, "Destination path does not exist: " + req.destinationPath());
        if (req.targetPath().equals(req.destinationPath()))
            return Validation.fail(422, "Source and destination paths cannot be the same");
        // A destination inside the source would zip previous backups (and the zip being written) into each new one
        Path source = Path.of(req.targetPath()).toAbsolutePath().normalize();
        if (Files.isDirectory(source) && Path.of(req.destinationPath()).toAbsolutePath().normalize().startsWith(source))
            return Validation.fail(422, "The destination folder cannot be inside the source folder");
        if (req.maxToKeep() < 1)
            return Validation.fail(422, "Max backups to keep must be at least 1");

        ConfigurationBackup sameName = BackupConfigurationRepository.getBackupByName(req.name().trim());
        if (sameName != null && (currentId == null || sameName.getId() != currentId))
            return Validation.fail(409, "A backup named \"" + req.name().trim() + "\" already exists");

        TimeInterval ti = null;
        TimeIntervalDto dto = req.timeIntervalBackup();
        if (dto != null && (dto.days() != 0 || dto.hours() != 0 || dto.minutes() != 0)) {
            try {
                ti = new TimeInterval(dto.days(), dto.hours(), dto.minutes());
            } catch (IllegalArgumentException e) {
                return Validation.fail(422, e.getMessage());
            }
        }
        if (req.automatic() && ti == null)
            return Validation.fail(422, "Automatic backups need a time interval");

        return new Validation(200, null, ti);
    }

    public record BackupRequest(
        String name,
        String targetPath,
        String destinationPath,
        boolean automatic,
        TimeIntervalDto timeIntervalBackup,
        String notes,
        int maxToKeep
    ) {}

    public enum MissingPath { SOURCE, DESTINATION }

    private record MissingPathDto(int id, MissingPath missing) {}

    public record TimeIntervalDto(int days, int hours, int minutes) {}

    private record ErrorMsg(String message) {}
}

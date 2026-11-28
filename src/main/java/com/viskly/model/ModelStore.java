// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.model;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.viskly.config.VisklyProperties;
import com.viskly.settings.Settings;

/**
 * The models on disk: which are there, which one the settings name, and fetching the rest.
 *
 * <p>This is what makes the packaged application distributable. Until it existed, a user
 * who downloaded the app got 155 MB of something that died on first launch because a
 * 574 MB file they had no way of knowing about was not on disk.
 *
 * <p>The download resumes and verifies, for the same reasons the shell script does: the
 * CDN serving these files ends transfers by resetting the connection often enough that
 * treating a transport error as failure would strand people who already have the bytes.
 * What decides success is the SHA-256, not the exit of the request.
 *
 * <p>Where things live: a model of one file sits directly in the models folder under its
 * own name, which is where the first release put large-v3-turbo and where a file chosen
 * from disk is copied. A model of several files gets a folder named after its id.
 *
 * <p>This class never loads a model and never decides which one is in use. A download or
 * an installed file changes nothing until {@code SpeechEngine.switchTo} has loaded it, and
 * only then is it written to the settings, through {@link #activated}. Saving the choice
 * first is how a file that would not load used to come back at every launch.
 */
@Component
public class ModelStore {

    private static final Logger log = LoggerFactory.getLogger(ModelStore.class);

    /** The file of the default model, as whisper.cpp publishes it. */
    public static final String FILE = "ggml-large-v3-turbo-q5_0.bin";

    /** A ggml file smaller than this cannot be a model, whatever its first bytes say. */
    private static final long MIN_GGML_BYTES = 10_000_000L;
    /** No byte for this long means the connection is dead, even if the socket says not. */
    private static final Duration STALL = Duration.ofSeconds(60);

    private final Path directory;
    private final Settings settings;
    private final List<ModelSpec> catalogue;
    /** One transfer at a time: they share the cancel flag, and the line they come down. */
    private final AtomicBoolean busy = new AtomicBoolean();
    private volatile boolean cancelled;
    /** What the engine has in memory right now; see {@link #activated}. */
    private volatile Path active;

    // Marked because of the second constructor, which tests use; see Settings.
    @Autowired
    public ModelStore(VisklyProperties props, Settings settings) {
        this(props.modelPath().toAbsolutePath().getParent(), settings, ModelCatalog.all());
    }

    /** For tests: a folder of their own and a catalogue that points at a local server. */
    public ModelStore(Path directory, Settings settings, List<ModelSpec> catalogue) {
        this.directory = directory.toAbsolutePath().normalize();
        this.settings = settings;
        this.catalogue = List.copyOf(catalogue);
    }

    // ------------------------------------------------------------------ what there is

    public List<ModelSpec> catalogue() {
        return catalogue;
    }

    public Optional<ModelSpec> spec(String id) {
        return catalogue.stream().filter(spec -> spec.id().equals(id)).findFirst();
    }

    /** The models folder, {@code ~/.viskly/models} unless configured otherwise. */
    public Path directory() {
        return directory;
    }

    /** The file of a single-file model, the folder of any other. Whether it exists or not. */
    public Path location(ModelSpec spec) {
        return spec.files().size() == 1
                ? directory.resolve(spec.files().getFirst().name())
                : directory.resolve(spec.id());
    }

    /**
     * Every file there and exactly as long as it should be. The checksum is not repeated
     * here: it was checked when the file arrived, and this is asked on every repaint.
     */
    public boolean isInstalled(String id) {
        return installed(id).isPresent();
    }

    public Optional<InstalledModel> installed(String id) {
        return spec(id).flatMap(this::installed);
    }

    private Optional<InstalledModel> installed(ModelSpec spec) {
        for (ModelFile file : spec.files()) {
            if (sizeOf(target(spec, file)) != file.bytes()) {
                return Optional.empty();
            }
        }
        return Optional.of(new InstalledModel(spec.id(), spec.name(), spec.family(), location(spec),
                spec.downloadBytes(), spec.ramMegabytes()));
    }

    /**
     * Everything that can be switched to: the catalogue entries that are on disk, in
     * catalogue order, then the ggml files the user added themselves, by name.
     */
    public List<InstalledModel> installed() {
        List<InstalledModel> models = new ArrayList<>();
        List<Path> known = new ArrayList<>();
        for (ModelSpec spec : catalogue) {
            installed(spec).ifPresent(models::add);
            if (spec.files().size() == 1) {
                known.add(location(spec));
            }
        }
        List<Path> own = new ArrayList<>();
        if (Files.isDirectory(directory)) {
            try (Stream<Path> files = Files.list(directory)) {
                files.filter(Files::isRegularFile)
                        .filter(file -> file.getFileName().toString().endsWith(".bin"))
                        .filter(file -> !known.contains(file))
                        .forEach(own::add);
            } catch (IOException e) {
                log.warn("Could not list {}", directory, e);
            }
        }
        // A path written into the settings by hand may point anywhere; it is still the
        // model in use and has to show up.
        selected().filter(InstalledModel::custom).map(InstalledModel::location)
                .filter(path -> !own.contains(path)).ifPresent(own::add);
        own.sort(Comparator.comparing(path -> path.getFileName().toString()));
        own.forEach(path -> models.add(custom(path)));
        return models;
    }

    /**
     * The model the settings name, if it is on disk. {@code model.id} decides when it names
     * an installed catalogue entry; otherwise {@code model.path} does, which is all an
     * install from before the catalogue has. That path is recognised as the catalogue
     * entry it belongs to, so such an install needs no migration and its settings are
     * never rewritten.
     */
    public Optional<InstalledModel> selected() {
        Optional<InstalledModel> byId = installed(settings.modelId());
        if (byId.isPresent()) {
            return byId;
        }
        Path path = settings.modelPath().toAbsolutePath().normalize();
        if (!Files.isRegularFile(path)) {
            return Optional.empty();
        }
        return Optional.of(resolve(path));
    }

    /** A ggml file as the catalogue entry it is, when it is one and complete. */
    private InstalledModel resolve(Path file) {
        for (ModelSpec spec : catalogue) {
            if (spec.files().size() == 1 && location(spec).equals(file)) {
                Optional<InstalledModel> entry = installed(spec);
                if (entry.isPresent()) {
                    return entry.get();
                }
            }
        }
        return custom(file);
    }

    private InstalledModel custom(Path file) {
        long bytes = Math.max(0, sizeOf(file));
        // Nothing is known about a file from disk except its size. The catalogue's own
        // ggml entries measured about 1.3 times the file plus 150 MB of buffers.
        int ram = (int) (150 + bytes * 13 / 10 / 1_000_000);
        return new InstalledModel("", file.getFileName().toString(), ModelSpec.Family.WHISPER,
                file, bytes, ram);
    }

    /** True while a model file is where the settings point. Says nothing about loading. */
    public boolean isPresent() {
        return selected().isPresent();
    }

    /** Where the selected model is, or would be: for showing, not for loading. */
    public Path path() {
        return selected().map(InstalledModel::location).orElseGet(settings::modelPath);
    }

    /** Bytes a catalogue model occupies, an unfinished download included. */
    public long diskUse(String id) {
        ModelSpec spec = spec(id).orElse(null);
        if (spec == null) {
            return 0;
        }
        long bytes = 0;
        for (ModelFile file : spec.files()) {
            Path target = target(spec, file);
            bytes += Math.max(0, sizeOf(target)) + Math.max(0, sizeOf(part(target)));
        }
        return bytes;
    }

    /** Bytes in the models folder altogether. */
    public long diskUse() {
        if (!Files.isDirectory(directory)) {
            return 0;
        }
        try (Stream<Path> files = Files.walk(directory)) {
            return files.filter(Files::isRegularFile).mapToLong(file -> Math.max(0, sizeOf(file))).sum();
        } catch (IOException e) {
            log.warn("Could not measure {}", directory, e);
            return 0;
        }
    }

    // ------------------------------------------------------------------ which one is in use

    /**
     * Called by the engine whenever the model in memory changes; {@code null} when there is
     * none. This is the only place the choice is written to the settings, and it happens
     * after the load, never before. Nothing is written when the settings already lead to
     * this model, so starting up with an old configuration leaves the file alone.
     */
    public void activated(InstalledModel model) {
        active = model == null ? null : model.location();
        if (model == null || selected().map(InstalledModel::location).filter(model.location()::equals).isPresent()) {
            return;
        }
        settings.modelId(model.id());
        if (model.family() == ModelSpec.Family.WHISPER) {
            // Also for a catalogue entry: model.path is what a version before the
            // catalogue reads, so going back to one keeps working.
            settings.modelPath(model.location());
        }
        settings.save();
    }

    /** Whether this is the model the engine has loaded. It cannot be deleted while it is. */
    public boolean isActive(InstalledModel model) {
        return model.location().equals(active);
    }

    // ------------------------------------------------------------------ removing

    /**
     * Removes a catalogue model, or what an unfinished download of it left behind.
     *
     * @return false when it is the model in use, or there was nothing to remove
     */
    public boolean delete(String id) {
        ModelSpec spec = spec(id).orElse(null);
        if (spec == null || location(spec).equals(active)) {
            return false;
        }
        boolean removed = false;
        for (ModelFile file : spec.files()) {
            Path target = target(spec, file);
            removed |= remove(target);
            removed |= remove(part(target));
        }
        if (spec.files().size() > 1) {
            remove(location(spec)); // the folder, which goes only once it is empty
        }
        if (removed) {
            log.info("Model {} removed from {}", id, location(spec));
        }
        return removed;
    }

    /**
     * Removes an installed model. Refused for the one in use and for a file outside the
     * models folder: a path someone wrote into the settings by hand is theirs to delete.
     */
    public boolean delete(InstalledModel model) {
        if (!model.custom()) {
            return delete(model.id());
        }
        Path file = model.location().toAbsolutePath().normalize();
        if (isActive(model) || !directory.equals(file.getParent())) {
            return false;
        }
        boolean removed = remove(file);
        if (removed) {
            log.info("Model {} removed", file);
        }
        return removed;
    }

    private boolean remove(Path path) {
        try {
            return Files.deleteIfExists(path);
        } catch (IOException e) {
            // A folder that still holds something the download did not put there.
            log.warn("Could not remove {}: {}", path, e.toString());
            return false;
        }
    }

    // ------------------------------------------------------------------ fetching

    /** Stops the download in progress; it reports {@code IDLE} and keeps what it has. */
    public void cancel() {
        cancelled = true;
    }

    /**
     * Downloads every file of a catalogue model, reporting progress across all of them.
     * Blocking: the caller runs it off the event thread. It ends with exactly one of
     * {@code DONE}, {@code FAILED} or {@code IDLE} (cancelled), and changes neither the
     * settings nor the model in use.
     *
     * <p>Files that are already complete are kept, so starting again after a failure
     * fetches only what is missing, and continues a partial file where it stopped.
     */
    public void download(String id, Consumer<ModelDownload> progress) {
        ModelSpec spec = spec(id).orElse(null);
        if (spec == null) {
            progress.accept(new ModelDownload(id, 0, 0, ModelDownload.State.FAILED, "Unknown model."));
            return;
        }
        long total = spec.downloadBytes();
        if (!busy.compareAndSet(false, true)) {
            progress.accept(new ModelDownload(id, 0, total, ModelDownload.State.FAILED,
                    "Another download is running. Wait for it, or cancel it first."));
            return;
        }
        cancelled = false;

        // HTTP/1.1 on purpose: an HTTP/2 stream through a middlebox that does not close it
        // cleanly shows up as a reset at the very end of the transfer, which is exactly the
        // failure this download kept hitting.
        try (HttpClient client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(30))
                .build()) {
            long done = 0;
            for (ModelFile file : spec.files()) {
                Path target = target(spec, file);
                Files.createDirectories(target.getParent());
                if (!matches(target, file) && !fetchFile(client, spec, file, target, done, progress)) {
                    return;
                }
                done += file.bytes();
            }
            progress.accept(new ModelDownload(id, total, total, ModelDownload.State.DONE, "Downloaded"));
            log.info("Model {} ready at {}", id, location(spec));
        } catch (Exception e) {
            log.error("Model download failed", e);
            progress.accept(new ModelDownload(id, 0, total, ModelDownload.State.FAILED,
                    e.getClass().getSimpleName() + ": " + e.getMessage()));
        } finally {
            busy.set(false);
        }
    }

    /** @return false when the file did not arrive; the reason has been reported already */
    private boolean fetchFile(HttpClient client, ModelSpec spec, ModelFile file, Path target,
                              long done, Consumer<ModelDownload> progress)
            throws IOException, InterruptedException {
        Path part = part(target);
        // A short file under the final name is a transfer something else left unfinished:
        // scripts/get-model.sh writes there directly. Continuing it saves the bytes it has.
        long existing = sizeOf(target);
        if (existing > 0 && existing < file.bytes() && !Files.exists(part)) {
            Files.move(target, part);
        }
        for (int attempt = 1; attempt <= 2; attempt++) {
            Fetch result = fetch(client, spec, file, target, part, done, progress);
            if (result != Fetch.RANGE_REJECTED) {
                return result == Fetch.VERIFIED;
            }
            // 416: the server has nothing past what .part already holds, so the file
            // is complete but wrong, or longer than the model. Resuming can never
            // fix either; one fresh start can.
            log.warn("The server refused to resume {} from {} bytes, starting over",
                    file.name(), Files.size(part));
            Files.deleteIfExists(part);
        }
        progress.accept(new ModelDownload(spec.id(), done, spec.downloadBytes(),
                ModelDownload.State.FAILED, "The server would not send the file. Try again later."));
        return false;
    }

    private enum Fetch { VERIFIED, STOPPED, RANGE_REJECTED }

    private Fetch fetch(HttpClient client, ModelSpec spec, ModelFile file, Path target, Path part,
                        long done, Consumer<ModelDownload> progress)
            throws IOException, InterruptedException {
        String id = spec.id();
        long total = spec.downloadBytes();
        long have = Math.max(0, sizeOf(part));

        // The timeout covers everything up to the response headers; the body is watched
        // separately, below.
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(file.url()))
                .timeout(Duration.ofSeconds(60)).GET();
        if (have > 0) {
            request.header("Range", "bytes=" + have + "-");
            log.info("Resuming {} from {} MB", file.name(), have / 1024 / 1024);
        } else {
            log.info("Downloading {}", file.url());
        }

        HttpResponse<InputStream> response =
                client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());

        if (response.statusCode() == 416) {
            response.body().close();
            return Fetch.RANGE_REJECTED;
        }
        boolean resumed = response.statusCode() == 206;
        if (response.statusCode() != 200 && !resumed) {
            response.body().close();
            progress.accept(new ModelDownload(id, done, total, ModelDownload.State.FAILED,
                    "Server answered " + response.statusCode()));
            return Fetch.STOPPED;
        }
        if (!resumed) {
            have = 0; // server ignored the Range header, start over
        }

        AtomicLong lastByte = new AtomicLong(System.nanoTime());
        AtomicBoolean stalled = new AtomicBoolean();

        try (InputStream in = response.body();
             var out = Files.newOutputStream(part,
                     resumed ? StandardOpenOption.APPEND : StandardOpenOption.CREATE,
                     resumed ? StandardOpenOption.WRITE : StandardOpenOption.TRUNCATE_EXISTING)) {
            // A read on a connection that went quiet without closing blocks forever, and
            // the window would sit on the same percentage with no way out. Closing the
            // stream from here is what makes that read return.
            Thread watchdog = Thread.ofVirtual().name("viskly-model-watchdog").start(() -> {
                try {
                    while (true) {
                        Thread.sleep(5_000);
                        if (System.nanoTime() - lastByte.get() > STALL.toNanos()) {
                            stalled.set(true);
                            in.close();
                            return;
                        }
                    }
                } catch (InterruptedException | IOException e) {
                    // interrupted: the transfer ended on its own
                }
            });
            try {
                byte[] buffer = new byte[1 << 16];
                long received = have;
                long lastReport = received;
                progress.accept(new ModelDownload(id, done + received, total,
                        ModelDownload.State.RUNNING, ""));
                int read;
                while ((read = in.read(buffer)) > 0) {
                    lastByte.set(System.nanoTime());
                    if (cancelled) {
                        progress.accept(new ModelDownload(id, done + received, total,
                                ModelDownload.State.IDLE, "Cancelled"));
                        return Fetch.STOPPED;
                    }
                    out.write(buffer, 0, read);
                    received += read;
                    // Reporting every chunk would repaint the window thousands of times a
                    // second for no visible gain.
                    if (received - lastReport > 1_000_000) {
                        lastReport = received;
                        progress.accept(new ModelDownload(id, done + received, total,
                                ModelDownload.State.RUNNING, ""));
                    }
                }
            } finally {
                watchdog.interrupt();
            }
        } catch (IOException e) {
            // The bytes on disk may still be complete; the checksum decides, not this.
            log.warn(stalled.get()
                    ? "No data for " + STALL.toSeconds() + " s, checking what is on disk"
                    : "The transfer ended with an error, checking what is on disk anyway", e);
        }

        long size = Files.size(part);
        progress.accept(new ModelDownload(id, done + Math.min(size, file.bytes()), total,
                ModelDownload.State.VERIFYING, "Checking the file"));

        if (!matches(part, file)) {
            if (size >= file.bytes()) {
                // Complete and still wrong: resuming would only append to a bad file and
                // fail the same way on every later attempt.
                Files.deleteIfExists(part);
                progress.accept(new ModelDownload(id, done, total, ModelDownload.State.FAILED,
                        "The downloaded file was damaged and has been removed. Try again."));
            } else {
                progress.accept(new ModelDownload(id, done + size, total, ModelDownload.State.FAILED,
                        stalled.get()
                                ? "The connection stalled. Starting again resumes where it stopped."
                                : "The file is incomplete. Starting again resumes where it stopped."));
            }
            return Fetch.STOPPED;
        }

        Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        return Fetch.VERIFIED;
    }

    /**
     * Takes a ggml model the user already has on disk and copies it into the models folder.
     *
     * <p>Worth the twenty lines: this file has been downloaded by hand more than once,
     * and without this the only way to use a copy already sitting in ~/Downloads is to
     * know the exact path the application expects and move it there in a terminal.
     *
     * <p>It is copied rather than moved. A model that stops working because the user
     * tidied up their Downloads folder is a support question with no visible cause.
     *
     * <p>The copy keeps the name it came with. It used to be saved under the name of the
     * model this class downloads, so a 3 GB large-v3 sat in the models folder, and in the
     * log, calling itself large-v3-turbo-q5_0.
     *
     * <p>The copy is not put to use here. The caller passes the result to
     * {@code SpeechEngine.switchTo} and, if that fails, to {@link #delete(InstalledModel)}:
     * the check below cannot tell a truncated model from a whole one, and a file that does
     * not load must neither stay selected nor stay on disk.
     *
     * @return the copy, or empty when the file was refused; the reason has been reported
     */
    public Optional<InstalledModel> install(Path source, Consumer<ModelDownload> progress) {
        try {
            long size = Files.size(source);
            progress.accept(new ModelDownload("", size, size, ModelDownload.State.VERIFYING,
                    "Checking the file"));

            if (!looksLikeModel(source)) {
                progress.accept(new ModelDownload("", size, size, ModelDownload.State.FAILED,
                        "That file is not a whisper.cpp model, or it is incomplete."));
                return Optional.empty();
            }

            Path copy = directory.resolve(source.getFileName());
            Files.createDirectories(directory);
            // A file picked from inside the models folder is the copy already; Files.copy
            // leaves a file copied onto itself alone.
            Files.copy(source, copy, StandardCopyOption.REPLACE_EXISTING);
            progress.accept(new ModelDownload("", size, size, ModelDownload.State.DONE, "Copied"));
            log.info("Model installed from {} to {}", source, copy);
            return Optional.of(resolve(copy));

        } catch (Exception e) {
            log.error("Could not install the model from {}", source, e);
            progress.accept(new ModelDownload("", 0, 0, ModelDownload.State.FAILED,
                    e.getClass().getSimpleName() + ": " + e.getMessage()));
            return Optional.empty();
        }
    }

    /**
     * Whether a file the user picked is a whisper.cpp model at all.
     *
     * <p>Deliberately not a checksum. A file chosen from disk is whichever model that
     * person wanted (large-v3, a quantisation with a different trade-off, an English-only
     * build) and demanding the hash of a catalogue entry would reject every one of them.
     * Which is what it did until this was split in two.
     *
     * <p>What can be checked is the shape: ggml files open with the magic number
     * 0x67676D6C, which on disk, little-endian, reads as "lmgg". Anything else is an error
     * page or a different format, and whisper.cpp would fail on it with a message nobody
     * can act on. A truncated model passes this check; only loading it tells.
     */
    private boolean looksLikeModel(Path file) {
        try {
            if (Files.size(file) < MIN_GGML_BYTES) {
                log.warn("{} is too small to be a model ({} bytes)", file, Files.size(file));
                return false;
            }
            byte[] magic = new byte[4];
            try (InputStream in = Files.newInputStream(file)) {
                if (in.read(magic) != 4) {
                    return false;
                }
            }
            if (!"lmgg".equals(new String(magic, StandardCharsets.US_ASCII))) {
                log.warn("{} does not start with the ggml magic number", file);
                return false;
            }
            return true;
        } catch (Exception e) {
            log.warn("Could not read {}", file, e);
            return false;
        }
    }

    /** A catalogue file is one known file, so the size and the whole hash have to match. */
    private boolean matches(Path path, ModelFile file) {
        try {
            if (sizeOf(path) != file.bytes()) {
                return false;
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(path)) {
                byte[] buffer = new byte[1 << 20];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    digest.update(buffer, 0, read);
                }
            }
            String actual = HexFormat.of().formatHex(digest.digest());
            if (!file.sha256().equals(actual)) {
                log.warn("Checksum mismatch for {}: {}", path, actual);
                return false;
            }
            return true;
        } catch (Exception e) {
            log.warn("Could not verify {}", path, e);
            return false;
        }
    }

    private Path target(ModelSpec spec, ModelFile file) {
        return spec.files().size() == 1 ? location(spec) : location(spec).resolve(file.name());
    }

    private static Path part(Path target) {
        return target.resolveSibling(target.getFileName() + ".part");
    }

    /** -1 when there is no such file. */
    private static long sizeOf(Path path) {
        try {
            return Files.isRegularFile(path) ? Files.size(path) : -1;
        } catch (IOException e) {
            return -1;
        }
    }
}

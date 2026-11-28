// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.viskly.model.ModelDownload.State;
import com.viskly.settings.Settings;
import com.viskly.settings.TestSettings;

/**
 * The store against a server on this machine handing out small files, so every path of
 * the download can be walked without the network: a clean transfer, one cut off half way,
 * one that arrives damaged.
 */
class ModelStoreTest {

    private static final String SINGLE = "tiny";
    private static final String MULTI = "duo";

    @TempDir
    Path home;

    private Path models;
    private Settings settings;
    private HttpServer server;
    private ModelStore store;

    /** What the server answers with, by path. Replaced by a test to serve something else. */
    private final Map<String, byte[]> served = new ConcurrentHashMap<>();
    /** Paths whose next response stops after this many bytes, as a dropped connection does. */
    private final Map<String, Integer> cutAfter = new ConcurrentHashMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();

    private byte[] tiny;
    private byte[] encoder;
    private byte[] tokens;

    @BeforeEach
    void start() throws IOException {
        models = home.resolve("models");
        settings = TestSettings.in(home, models.resolve("ggml-tiny.bin"));

        tiny = bytes(1, 3_000_000);
        encoder = bytes(2, 2_500_000);
        tokens = "a 0\nb 1\n".getBytes(StandardCharsets.UTF_8);
        served.put("/ggml-tiny.bin", tiny);
        served.put("/encoder.onnx", encoder);
        served.put("/tokens.txt", tokens);

        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String range = exchange.getRequestHeaders().getFirst("Range");
            requests.add(path + (range == null ? "" : " " + range));
            byte[] body = served.get(path);
            if (body == null) {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }
            int from = range == null ? 0 : Integer.parseInt(range.replace("bytes=", "").replace("-", ""));
            if (from >= body.length) {
                exchange.sendResponseHeaders(416, -1);
                exchange.close();
                return;
            }
            Integer cut = cutAfter.remove(path);
            exchange.sendResponseHeaders(from > 0 ? 206 : 200, body.length - from);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body, from, cut == null ? body.length - from : cut);
                if (cut != null) {
                    out.flush();
                    // Fewer bytes than promised: closing now is what a reset looks like
                    // from the other end.
                    exchange.close();
                }
            } catch (IOException e) {
                // the short response, complained about by the server itself
            }
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();

        store = new ModelStore(models, settings, List.of(
                new ModelSpec(SINGLE, "Tiny", ModelSpec.Family.WHISPER, "many", 100, "tests", "MIT", List.of(
                        new ModelFile("ggml-tiny.bin", base + "/ggml-tiny.bin", sha256(tiny), tiny.length))),
                new ModelSpec(MULTI, "Duo", ModelSpec.Family.MOONSHINE, "English", 100, "tests", "MIT", List.of(
                        new ModelFile("encoder.onnx", base + "/encoder.onnx", sha256(encoder), encoder.length),
                        new ModelFile("tokens.txt", base + "/tokens.txt", sha256(tokens), tokens.length)))));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private static byte[] bytes(long seed, int length) {
        byte[] bytes = new byte[length];
        new Random(seed).nextBytes(bytes);
        return bytes;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private List<ModelDownload> download(String id) {
        List<ModelDownload> progress = new ArrayList<>();
        store.download(id, progress::add);
        return progress;
    }

    // ------------------------------------------------------------------ downloading

    @Test
    void aSingleFileModelLandsInTheModelsFolderUnderItsOwnName() throws IOException {
        List<ModelDownload> progress = download(SINGLE);

        assertThat(progress.getLast().state()).isEqualTo(State.DONE);
        assertThat(progress.getLast().modelId()).isEqualTo(SINGLE);
        assertThat(Files.readAllBytes(models.resolve("ggml-tiny.bin"))).isEqualTo(tiny);
        assertThat(models.resolve("ggml-tiny.bin.part")).doesNotExist();
        assertThat(store.isInstalled(SINGLE)).isTrue();
        assertThat(store.installed(SINGLE).orElseThrow().location()).isEqualTo(models.resolve("ggml-tiny.bin"));
    }

    @Test
    void aModelOfSeveralFilesGetsAFolderAndProgressAcrossAllOfThem() throws IOException {
        List<ModelDownload> progress = download(MULTI);

        assertThat(progress.getLast().state()).isEqualTo(State.DONE);
        assertThat(Files.readAllBytes(models.resolve(MULTI).resolve("encoder.onnx"))).isEqualTo(encoder);
        assertThat(Files.readAllBytes(models.resolve(MULTI).resolve("tokens.txt"))).isEqualTo(tokens);
        assertThat(store.installed(MULTI).orElseThrow().location()).isEqualTo(models.resolve(MULTI));

        long total = encoder.length + tokens.length;
        assertThat(progress).allSatisfy(update -> assertThat(update.total()).isEqualTo(total));
        assertThat(progress.getLast().received()).isEqualTo(total);
        // Never backwards, so the bar does not jump when the second file starts.
        long last = 0;
        for (ModelDownload update : progress) {
            assertThat(update.received()).isGreaterThanOrEqualTo(last);
            last = update.received();
        }
        assertThat(progress.getLast().percent()).isEqualTo(100);
    }

    @Test
    void aDownloadChangesNeitherTheSettingsNorTheModelInUse() {
        download(SINGLE);

        assertThat(settings.modelId()).isEmpty();
        assertThat(settings.file()).doesNotExist();
    }

    @Test
    void anInterruptedTransferResumesWhereItStopped() throws IOException {
        cutAfter.put("/ggml-tiny.bin", 1_000_000);

        List<ModelDownload> first = download(SINGLE);

        assertThat(first.getLast().state()).isEqualTo(State.FAILED);
        assertThat(first.getLast().message()).contains("resumes where it stopped");
        assertThat(store.isInstalled(SINGLE)).isFalse();
        long kept = Files.size(models.resolve("ggml-tiny.bin.part"));
        assertThat(kept).isBetween(1L, 1_000_000L);
        assertThat(store.diskUse(SINGLE)).isEqualTo(kept);

        List<ModelDownload> second = download(SINGLE);

        assertThat(second.getLast().state()).isEqualTo(State.DONE);
        assertThat(requests.getLast()).isEqualTo("/ggml-tiny.bin bytes=" + kept + "-");
        assertThat(second.getFirst().received()).isEqualTo(kept);
        assertThat(Files.readAllBytes(models.resolve("ggml-tiny.bin"))).isEqualTo(tiny);
    }

    @Test
    void aFileThatArrivesDamagedIsRemovedAndNeverInstalled() {
        byte[] damaged = tiny.clone();
        damaged[damaged.length / 2] ^= 1;
        served.put("/ggml-tiny.bin", damaged);

        List<ModelDownload> progress = download(SINGLE);

        assertThat(progress.getLast().state()).isEqualTo(State.FAILED);
        assertThat(progress.getLast().message()).contains("damaged");
        assertThat(models.resolve("ggml-tiny.bin")).doesNotExist();
        assertThat(models.resolve("ggml-tiny.bin.part")).doesNotExist();
        assertThat(store.isInstalled(SINGLE)).isFalse();

        // And the next attempt, with the right bytes on offer, starts clean and succeeds.
        served.put("/ggml-tiny.bin", tiny);
        assertThat(download(SINGLE).getLast().state()).isEqualTo(State.DONE);
    }

    @Test
    void aPartialFileThatIsTooLongIsThrownAwayAndFetchedAgain() throws IOException {
        Files.createDirectories(models);
        Files.write(models.resolve("ggml-tiny.bin.part"), new byte[tiny.length + 10]);

        List<ModelDownload> progress = download(SINGLE);

        assertThat(progress.getLast().state()).isEqualTo(State.DONE);
        assertThat(requests).containsExactly("/ggml-tiny.bin bytes=" + (tiny.length + 10) + "-", "/ggml-tiny.bin");
        assertThat(Files.readAllBytes(models.resolve("ggml-tiny.bin"))).isEqualTo(tiny);
    }

    @Test
    void aShortFileUnderTheFinalNameIsContinuedNotStartedOver() throws IOException {
        // What scripts/get-model.sh leaves when it is stopped: the start of the model,
        // under the name of the whole one.
        Files.createDirectories(models);
        Files.write(models.resolve("ggml-tiny.bin"), Arrays.copyOf(tiny, 2_000_000));
        assertThat(store.isInstalled(SINGLE)).isFalse();

        List<ModelDownload> progress = download(SINGLE);

        assertThat(progress.getLast().state()).isEqualTo(State.DONE);
        assertThat(requests).containsExactly("/ggml-tiny.bin bytes=2000000-");
        assertThat(Files.readAllBytes(models.resolve("ggml-tiny.bin"))).isEqualTo(tiny);
    }

    @Test
    void filesThatAreAlreadyCompleteAreNotFetchedAgain() throws IOException {
        download(MULTI);
        Files.delete(models.resolve(MULTI).resolve("tokens.txt"));
        requests.clear();

        assertThat(download(MULTI).getLast().state()).isEqualTo(State.DONE);

        assertThat(requests).containsExactly("/tokens.txt");
    }

    @Test
    void aServerErrorAndAnUnknownModelAreReportedNotThrown() {
        served.remove("/ggml-tiny.bin");

        assertThat(download(SINGLE).getLast().message()).contains("404");
        assertThat(download("no-such-model").getLast().state()).isEqualTo(State.FAILED);
    }

    @Test
    void cancellingKeepsWhatHasArrived() {
        List<ModelDownload> progress = new ArrayList<>();
        store.download(SINGLE, update -> {
            progress.add(update);
            store.cancel();
        });

        assertThat(progress.getLast().state()).isEqualTo(State.IDLE);
        assertThat(store.isInstalled(SINGLE)).isFalse();
        assertThat(models.resolve("ggml-tiny.bin.part")).exists();
    }

    // ------------------------------------------------------------------ which one is in use

    @Test
    void anInstallFromBeforeTheCatalogueIsRecognisedAndItsSettingsLeftAlone() throws IOException {
        // model.id empty, model.path at the file: all an existing install has.
        Files.createDirectories(models);
        Files.write(models.resolve("ggml-tiny.bin"), tiny);

        InstalledModel selected = store.selected().orElseThrow();
        store.activated(selected);

        assertThat(selected.id()).isEqualTo(SINGLE);
        assertThat(selected.custom()).isFalse();
        assertThat(store.isActive(selected)).isTrue();
        assertThat(settings.modelId()).isEmpty();
        assertThat(settings.file()).as("nothing was saved").doesNotExist();
    }

    @Test
    void nothingIsSelectedWhileTheFileIsMissing() {
        assertThat(store.selected()).isEmpty();
        assertThat(store.isPresent()).isFalse();
        assertThat(store.installed()).isEmpty();
    }

    @Test
    void aTruncatedFileAtTheDefaultPathIsOnDiskButNotAnInstalledCatalogueModel() throws IOException {
        Files.createDirectories(models);
        Files.write(models.resolve("ggml-tiny.bin"), Arrays.copyOf(tiny, 1000));

        assertThat(store.isInstalled(SINGLE)).isFalse();
        // Still what the settings point at, so the engine tries it and can say why not.
        assertThat(store.selected().orElseThrow().custom()).isTrue();
    }

    @Test
    void theChoiceIsSavedWhenTheEngineReportsAModelLoaded() {
        download(SINGLE);
        download(MULTI);

        store.activated(store.installed(MULTI).orElseThrow());

        assertThat(settings.modelId()).isEqualTo(MULTI);
        assertThat(settings.file()).exists();
        assertThat(store.selected().orElseThrow().id()).isEqualTo(MULTI);
        // A second instance, as after a restart, reads the same choice back.
        Settings again = TestSettings.in(home, models.resolve("ggml-tiny.bin"));
        assertThat(new ModelStore(models, again, store.catalogue()).selected().orElseThrow().id()).isEqualTo(MULTI);

        store.activated(store.installed(SINGLE).orElseThrow());

        assertThat(settings.modelId()).isEqualTo(SINGLE);
        assertThat(settings.modelPath()).isEqualTo(models.resolve("ggml-tiny.bin"));
    }

    // ------------------------------------------------------------------ removing and adding

    @Test
    void theModelInUseCannotBeDeletedAndAnyOtherCan() {
        download(SINGLE);
        download(MULTI);
        store.activated(store.installed(SINGLE).orElseThrow());

        assertThat(store.delete(SINGLE)).isFalse();
        assertThat(store.delete(store.installed(SINGLE).orElseThrow())).isFalse();
        assertThat(store.isInstalled(SINGLE)).isTrue();

        assertThat(store.delete(MULTI)).isTrue();
        assertThat(store.isInstalled(MULTI)).isFalse();
        assertThat(models.resolve(MULTI)).doesNotExist();
        assertThat(store.delete(MULTI)).as("nothing left to remove").isFalse();

        store.activated(null);
        assertThat(store.delete(SINGLE)).isTrue();
        assertThat(store.diskUse()).isZero();
    }

    @Test
    void deletingAlsoClearsAnUnfinishedDownload() {
        cutAfter.put("/encoder.onnx", 500_000);
        download(MULTI);
        assertThat(store.diskUse(MULTI)).isPositive();

        assertThat(store.delete(MULTI)).isTrue();

        assertThat(store.diskUse(MULTI)).isZero();
        assertThat(models.resolve(MULTI)).doesNotExist();
    }

    @Test
    void aFileFromDiskIsCopiedInListedAndNotPutToUse() throws IOException {
        Path downloads = Files.createDirectories(home.resolve("Downloads"));
        Path source = ggml(downloads.resolve("ggml-large-v3-turbo-q8_0.bin"));
        List<ModelDownload> progress = new ArrayList<>();

        InstalledModel copy = store.install(source, progress::add).orElseThrow();

        assertThat(progress.getLast().state()).isEqualTo(State.DONE);
        assertThat(copy.custom()).isTrue();
        assertThat(copy.name()).isEqualTo("ggml-large-v3-turbo-q8_0.bin");
        assertThat(copy.location()).isEqualTo(models.resolve("ggml-large-v3-turbo-q8_0.bin"));
        assertThat(source).as("copied, not moved").exists();
        assertThat(store.installed()).containsExactly(copy);
        assertThat(settings.file()).as("not selected until it has loaded").doesNotExist();

        store.activated(copy);
        assertThat(settings.modelId()).isEmpty();
        assertThat(settings.modelPath()).isEqualTo(copy.location());
        assertThat(store.selected()).contains(copy);

        store.activated(null);
        assertThat(store.delete(copy)).isTrue();
        assertThat(copy.location()).doesNotExist();
    }

    @Test
    void aFileThatIsNotAGgmlModelIsRefused() throws IOException {
        Path page = home.resolve("error.bin");
        try (RandomAccessFile file = new RandomAccessFile(page.toFile(), "rw")) {
            file.write("<html>".getBytes(StandardCharsets.US_ASCII));
            file.setLength(11_000_000);
        }
        List<ModelDownload> progress = new ArrayList<>();

        assertThat(store.install(page, progress::add)).isEmpty();

        assertThat(progress.getLast().state()).isEqualTo(State.FAILED);
        assertThat(models.resolve("error.bin")).doesNotExist();
    }

    @Test
    void aModelOutsideTheModelsFolderIsListedButNeverDeleted() throws IOException {
        Path elsewhere = ggml(home.resolve("elsewhere").resolve("ggml-mine.bin"));
        settings.modelPath(elsewhere);

        InstalledModel selected = store.selected().orElseThrow();

        assertThat(store.installed()).containsExactly(selected);
        assertThat(store.delete(selected)).isFalse();
        assertThat(elsewhere).exists();
    }

    // ------------------------------------------------------------------ never over a file that is there

    @Test
    void aFileFromDiskNeverReplacesAnInstalledModelOfTheSameName() throws IOException {
        Files.createDirectories(models);
        Path installed = ggml(models.resolve("ggml-small-q5_1.bin"));
        byte[] verified = Files.readAllBytes(installed);
        // The same name, picked from somewhere else, and not the same file: a truncated
        // download, or another model altogether.
        Path source = ggml(home.resolve("Downloads").resolve("ggml-small-q5_1.bin"), 12_000_000);

        InstalledModel copy = store.install(source, update -> { }).orElseThrow();

        assertThat(Files.readAllBytes(installed)).as("the model that was there").isEqualTo(verified);
        assertThat(copy.location()).isEqualTo(models.resolve("ggml-small-q5_1-2.bin"));
        assertThat(Files.size(copy.location())).isEqualTo(12_000_000);
        assertThat(store.installed()).extracting(InstalledModel::name)
                .containsExactly("ggml-small-q5_1-2.bin", "ggml-small-q5_1.bin");

        // What the caller does when the copy will not load: only the copy goes.
        assertThat(store.delete(copy)).isTrue();
        assertThat(Files.readAllBytes(installed)).isEqualTo(verified);
    }

    @Test
    void aFileFromDiskNeverOverwritesTheModelInUse() throws IOException {
        Files.createDirectories(models);
        InstalledModel active = store.install(ggml(home.resolve("first").resolve("ggml-mine.bin")),
                update -> { }).orElseThrow();
        store.activated(active);
        byte[] inUse = Files.readAllBytes(active.location());
        Path source = ggml(home.resolve("second").resolve("ggml-mine.bin"), 12_000_000);

        InstalledModel copy = store.install(source, update -> { }).orElseThrow();

        assertThat(Files.readAllBytes(active.location())).as("what the engine has open").isEqualTo(inUse);
        assertThat(copy.location()).as("a different location, so switching to it really loads it")
                .isNotEqualTo(active.location());
        assertThat(store.isActive(copy)).isFalse();
    }

    @Test
    void aUserFileNeverTakesTheNameOfACatalogueFile() throws IOException {
        download(SINGLE);
        Path source = ggml(home.resolve("Downloads").resolve("ggml-tiny.bin"));

        InstalledModel copy = store.install(source, update -> { }).orElseThrow();

        assertThat(Files.readAllBytes(models.resolve("ggml-tiny.bin"))).isEqualTo(tiny);
        assertThat(store.isInstalled(SINGLE)).isTrue();
        assertThat(copy.custom()).isTrue();
        assertThat(copy.location()).isEqualTo(models.resolve("ggml-tiny-2.bin"));
    }

    @Test
    void aUserFileDoesNotTakeACatalogueNameEvenWhileThatModelIsNotInstalled() throws IOException {
        // Under that name the next download would take it for an unfinished transfer of the
        // catalogue file and continue it, which destroys it.
        Path source = ggml(home.resolve("Downloads").resolve("ggml-tiny.bin"));

        InstalledModel copy = store.install(source, update -> { }).orElseThrow();

        assertThat(copy.location()).isEqualTo(models.resolve("ggml-tiny-2.bin"));
        assertThat(models.resolve("ggml-tiny.bin")).doesNotExist();
        assertThat(download(SINGLE).getLast().state()).isEqualTo(State.DONE);
        assertThat(Files.size(copy.location())).as("and the download left it alone").isEqualTo(11_000_000);
    }

    @Test
    void pickingAFileThatIsAlreadyInTheModelsFolderCopiesNothing() throws IOException {
        Files.createDirectories(models);
        Path there = ggml(models.resolve("ggml-mine.bin"));

        InstalledModel again = store.install(there, update -> { }).orElseThrow();

        assertThat(again.location()).isEqualTo(there);
        assertThat(store.installed()).hasSize(1);
        try (var files = Files.list(models)) {
            assertThat(files).containsExactly(there);
        }
    }

    @Test
    void whatAnInterruptedCopyLeftBehindIsNeverListedAndGoesAtTheNextInstall() throws IOException {
        Files.createDirectories(models);
        // What a crash in the middle of a copy leaves: the start of a model, not under a
        // name that is offered as one.
        Path leftover = models.resolve("ggml-big.bin.incoming");
        Files.write(leftover, new byte[1000]);

        assertThat(store.installed()).isEmpty();

        store.install(ggml(home.resolve("Downloads").resolve("ggml-mine.bin")), update -> { }).orElseThrow();

        assertThat(leftover).doesNotExist();
        assertThat(store.installed()).extracting(InstalledModel::name).containsExactly("ggml-mine.bin");
        try (var files = Files.list(models)) {
            assertThat(files).as("no temporary file stays").containsExactly(models.resolve("ggml-mine.bin"));
        }
    }

    // ------------------------------------------------------------------ the download, once more

    @Test
    void aCompleteAndValidPartIsAdoptedWithoutAskingTheServer() throws IOException {
        // The application was quit during "Checking the file": everything had arrived.
        Files.createDirectories(models);
        Files.write(models.resolve("ggml-tiny.bin.part"), tiny);

        List<ModelDownload> progress = download(SINGLE);

        assertThat(progress.getLast().state()).isEqualTo(State.DONE);
        assertThat(requests).as("nothing was fetched").isEmpty();
        assertThat(Files.readAllBytes(models.resolve("ggml-tiny.bin"))).isEqualTo(tiny);
        assertThat(models.resolve("ggml-tiny.bin.part")).doesNotExist();
    }

    @Test
    void aServerThatSendsMoreThanTheFileHoldsIsStoppedAtTheExpectedSize() {
        byte[] endless = Arrays.copyOf(tiny, tiny.length + 9_000_000);
        served.put("/ggml-tiny.bin", endless);

        List<ModelDownload> progress = download(SINGLE);

        assertThat(progress.getLast().state()).isEqualTo(State.FAILED);
        assertThat(progress.getLast().message()).contains("more than");
        assertThat(progress).allSatisfy(update ->
                assertThat(update.received()).as("never past the size of the model").isLessThanOrEqualTo(tiny.length));
        assertThat(models.resolve("ggml-tiny.bin.part")).doesNotExist();
        assertThat(store.isInstalled(SINGLE)).isFalse();
    }

    @Test
    void aPageInsteadOfTheModelIsNotKeptAsTheStartOfADownload() {
        // What a network that wants a sign-in first answers with: 200, and a few bytes.
        served.put("/ggml-tiny.bin", "<html>Sign in to continue</html>".getBytes(StandardCharsets.UTF_8));

        List<ModelDownload> progress = download(SINGLE);

        assertThat(progress.getLast().state()).isEqualTo(State.FAILED);
        assertThat(models.resolve("ggml-tiny.bin.part")).doesNotExist();

        served.put("/ggml-tiny.bin", tiny);
        requests.clear();
        assertThat(download(SINGLE).getLast().state()).isEqualTo(State.DONE);
        assertThat(requests).as("from the beginning, not resumed from the page").containsExactly("/ggml-tiny.bin");
    }

    @Test
    void cancellingWhileAFileIsCheckedStopsBeforeTheNextFileAndKeepsWhatArrived() {
        List<ModelDownload> progress = new ArrayList<>();
        store.download(MULTI, update -> {
            progress.add(update);
            if (update.state() == State.VERIFYING) {
                store.cancel();
            }
        });

        assertThat(progress.getLast().state()).isEqualTo(State.IDLE);
        assertThat(requests).as("the second file was never asked for").containsExactly("/encoder.onnx");
        assertThat(store.isInstalled(MULTI)).isFalse();

        requests.clear();
        assertThat(download(MULTI).getLast().state()).isEqualTo(State.DONE);
        assertThat(requests).as("the first file was whole and is not fetched again").containsExactly("/tokens.txt");
    }

    @Test
    void aModelCannotBeDeletedWhileItIsBeingDownloaded() {
        List<Boolean> deleted = new ArrayList<>();
        List<ModelDownload> progress = new ArrayList<>();
        store.download(MULTI, update -> {
            progress.add(update);
            // Between the files as well as during one: the first is on disk by then.
            deleted.add(store.delete(MULTI));
        });

        assertThat(deleted).isNotEmpty().containsOnly(false);
        assertThat(progress.getLast().state()).isEqualTo(State.DONE);
        assertThat(store.isInstalled(MULTI)).as("\"Downloaded\" means the files are there").isTrue();
        assertThat(store.delete(MULTI)).as("and afterwards it can go").isTrue();
    }

    @Test
    void aModelCannotBeDeletedWhileTheEngineIsLoadingIt() {
        download(SINGLE);
        InstalledModel model = store.installed(SINGLE).orElseThrow();

        store.loading(model);
        assertThat(store.delete(SINGLE)).isFalse();
        assertThat(store.delete(model)).isFalse();

        store.loading(null);
        assertThat(store.delete(SINGLE)).isTrue();
    }

    /** A sparse file with the ggml magic number: enough for install() to accept it. */
    private static Path ggml(Path path) throws IOException {
        return ggml(path, 11_000_000);
    }

    private static Path ggml(Path path, long length) throws IOException {
        Files.createDirectories(path.getParent());
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "rw")) {
            file.write("lmgg".getBytes(StandardCharsets.US_ASCII));
            file.setLength(length);
        }
        return path;
    }
}

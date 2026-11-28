// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.health;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.viskly.audio.MicrophoneConsent;
import com.viskly.audio.MicrophoneStatus;
import com.viskly.health.Health.Model;
import com.viskly.health.Health.Readings;
import com.viskly.health.HealthSnapshot.Fix;
import com.viskly.health.HealthSnapshot.Kind;
import com.viskly.health.HealthSnapshot.Level;
import com.viskly.health.HealthSnapshot.Problem;

/** The judgement, over readings a test makes up: no model, no microphone, no macOS. */
class HealthTest {

    private static final Model PARAKEET = new Model(Model.State.READY, "Parakeet TDT v3");
    private static final MicrophoneStatus HEARING =
            new MicrophoneStatus(true, "", false, MicrophoneConsent.AUTHORIZED, false);
    private static final Readings FINE = new Readings(PARAKEET, HEARING, true, true, true, "auto");

    // ---------- one thing wrong at a time ----------

    @Test
    void withEverythingInPlaceThereIsNothingToSayButWhatIsInUse() {
        HealthSnapshot health = Health.assess(FINE);

        assertThat(health.level()).isEqualTo(Level.OK);
        assertThat(health.problems()).isEmpty();
        assertThat(health.first()).isEmpty();
        assertThat(health.status()).isEqualTo("Parakeet TDT v3 · auto");
    }

    @Test
    void noModelIsBrokenAndFixedInModels() {
        HealthSnapshot health = Health.assess(with(Model.of(Model.State.MISSING)));

        assertThat(health.level()).isEqualTo(Level.BROKEN);
        assertThat(health.problems()).containsExactly(new Problem(Kind.MODEL_MISSING, Level.BROKEN,
                "No speech model. Download one in Models", Fix.MODELS));
        assertThat(health.status()).as("nothing is in use").isEmpty();
    }

    @Test
    void aModelThatDidNotLoadIsBrokenAndFixedInModels() {
        HealthSnapshot health = Health.assess(with(Model.of(Model.State.FAILED)));

        assertThat(health.level()).isEqualTo(Level.BROKEN);
        assertThat(health.problems()).singleElement()
                .satisfies(problem -> {
                    assertThat(problem.kind()).isEqualTo(Kind.MODEL_FAILED);
                    assertThat(problem.fix()).isEqualTo(Fix.MODELS);
                });
    }

    @Test
    void aModelThatIsLoadingIsOnlyDegradedAndOpensNothing() {
        HealthSnapshot health = Health.assess(with(Model.of(Model.State.LOADING)));

        assertThat(health.level()).as("the key records and the dictation waits").isEqualTo(Level.DEGRADED);
        assertThat(health.problems()).containsExactly(new Problem(Kind.MODEL_LOADING, Level.DEGRADED,
                "Loading the speech model", Fix.NONE));
    }

    @Test
    void noOpenMicrophoneIsBrokenAndFixedInGeneral() {
        HealthSnapshot health = Health.assess(with(
                new MicrophoneStatus(false, "", false, MicrophoneConsent.AUTHORIZED, false)));

        assertThat(health.level()).isEqualTo(Level.BROKEN);
        assertThat(health.problems()).containsExactly(new Problem(Kind.MICROPHONE_CLOSED, Level.BROKEN,
                "No microphone could be opened", Fix.GENERAL));
    }

    @Test
    void aDeniedMicrophoneIsBrokenAndFixedInPermissions() {
        HealthSnapshot denied = Health.assess(with(consent(MicrophoneConsent.DENIED)));
        HealthSnapshot restricted = Health.assess(with(consent(MicrophoneConsent.RESTRICTED)));

        assertThat(denied.level()).isEqualTo(Level.BROKEN);
        assertThat(denied.problems()).containsExactly(new Problem(Kind.MICROPHONE_DENIED, Level.BROKEN,
                "Microphone access is switched off", Fix.PERMISSIONS));
        assertThat(restricted.level()).isEqualTo(Level.BROKEN);
        assertThat(restricted.problems()).singleElement()
                .extracting(Problem::kind).isEqualTo(Kind.MICROPHONE_RESTRICTED);
    }

    @Test
    void aMicrophoneNobodyWasAskedAboutIsOnlyDegraded() {
        HealthSnapshot health = Health.assess(with(consent(MicrophoneConsent.NOT_DETERMINED)));

        assertThat(health.level()).as("the first recording makes macOS ask").isEqualTo(Level.DEGRADED);
        assertThat(health.problems()).containsExactly(new Problem(Kind.MICROPHONE_NOT_ASKED,
                Level.DEGRADED, "macOS will ask for the microphone on first use", Fix.PERMISSIONS));
    }

    @Test
    void whenMacOsGivesNoAnswerOnlyASilentRecordingCounts() {
        MicrophoneStatus quiet = new MicrophoneStatus(true, "", false, MicrophoneConsent.UNKNOWN, false);
        MicrophoneStatus zeros = new MicrophoneStatus(true, "", false, MicrophoneConsent.UNKNOWN, true);
        MicrophoneStatus mutedButAllowed =
                new MicrophoneStatus(true, "", false, MicrophoneConsent.AUTHORIZED, true);

        assertThat(Health.assess(with(quiet)).level()).isEqualTo(Level.OK);
        assertThat(Health.assess(with(zeros)).level()).isEqualTo(Level.BROKEN);
        assertThat(Health.assess(with(zeros)).problems()).containsExactly(new Problem(
                Kind.MICROPHONE_SILENT, Level.BROKEN, "The microphone delivers only silence",
                Fix.PERMISSIONS));
        assertThat(Health.assess(with(mutedButAllowed)).level())
                .as("macOS said yes: one silent recording proves nothing").isEqualTo(Level.OK);
    }

    @Test
    void aChosenMicrophoneThatIsMissingIsDegradedBecauseTheDefaultStandsIn() {
        HealthSnapshot health = Health.assess(with(
                new MicrophoneStatus(true, "", true, MicrophoneConsent.AUTHORIZED, false)));

        assertThat(health.level()).isEqualTo(Level.DEGRADED);
        assertThat(health.problems()).containsExactly(new Problem(Kind.MICROPHONE_FALLBACK,
                Level.DEGRADED, "Chosen microphone not found, using the default", Fix.GENERAL));
        assertThat(health.status()).as("dictation works, so what is in use is still known")
                .isEqualTo("Parakeet TDT v3 · auto");
    }

    @Test
    void withoutAccessibilityTheTextOnlyReachesTheClipboardWhichIsDegraded() {
        HealthSnapshot health = Health.assess(
                new Readings(PARAKEET, HEARING, false, true, true, "auto"));

        assertThat(health.level()).isEqualTo(Level.DEGRADED);
        assertThat(health.problems()).containsExactly(new Problem(Kind.NO_ACCESSIBILITY,
                Level.DEGRADED, "Cannot paste without Accessibility", Fix.PERMISSIONS));
    }

    @Test
    void withPastingSwitchedOffAccessibilityIsStillMissedForEscape() {
        HealthSnapshot health = Health.assess(
                new Readings(PARAKEET, HEARING, false, false, true, "auto"));

        assertThat(health.level()).isEqualTo(Level.DEGRADED);
        assertThat(health.problems()).singleElement().extracting(Problem::message)
                .isEqualTo("Escape cannot cancel without Accessibility");
    }

    @Test
    void aShortcutNobodyReceivesIsBrokenAndNoSettingFixesIt() {
        HealthSnapshot health = Health.assess(
                new Readings(PARAKEET, HEARING, true, true, false, "auto"));

        assertThat(health.level()).isEqualTo(Level.BROKEN);
        assertThat(health.problems()).containsExactly(new Problem(Kind.SHORTCUT_INACTIVE,
                Level.BROKEN, "The shortcut is not being received. Restart Viskly", Fix.NONE));
    }

    // ---------- several at once ----------

    @Test
    void theWorstProblemDecidesTheLevelAndComesFirst() {
        HealthSnapshot health = Health.assess(new Readings(Model.of(Model.State.MISSING),
                new MicrophoneStatus(true, "", true, MicrophoneConsent.AUTHORIZED, false),
                false, true, true, "auto"));

        assertThat(health.level()).isEqualTo(Level.BROKEN);
        assertThat(health.problems()).extracting(Problem::kind).containsExactly(
                Kind.MODEL_MISSING, Kind.NO_ACCESSIBILITY, Kind.MICROPHONE_FALLBACK);
        assertThat(health.first()).get().extracting(Problem::kind).isEqualTo(Kind.MODEL_MISSING);
    }

    @Test
    void everythingWrongAtOnceIsListedBrokenFirstThenInTheOrderWorthFixing() {
        HealthSnapshot health = Health.assess(new Readings(Model.of(Model.State.FAILED),
                new MicrophoneStatus(false, "", true, MicrophoneConsent.DENIED, true),
                false, true, false, "pl"));

        assertThat(health.problems()).extracting(Problem::kind).containsExactly(
                Kind.SHORTCUT_INACTIVE, Kind.MODEL_FAILED, Kind.MICROPHONE_CLOSED,
                Kind.MICROPHONE_DENIED, Kind.NO_ACCESSIBILITY);
        assertThat(health.problems()).extracting(Problem::level).containsExactly(
                Level.BROKEN, Level.BROKEN, Level.BROKEN, Level.BROKEN, Level.DEGRADED);
        assertThat(health.has(Kind.MICROPHONE_FALLBACK))
                .as("no default stands in when nothing opened").isFalse();
    }

    @Test
    void amongTheLesserProblemsAccessibilityComesFirst() {
        HealthSnapshot health = Health.assess(new Readings(Model.of(Model.State.LOADING),
                new MicrophoneStatus(true, "", true, MicrophoneConsent.NOT_DETERMINED, false),
                false, true, true, "auto"));

        assertThat(health.level()).isEqualTo(Level.DEGRADED);
        assertThat(health.problems()).extracting(Problem::kind).containsExactly(
                Kind.NO_ACCESSIBILITY, Kind.MICROPHONE_NOT_ASKED, Kind.MICROPHONE_FALLBACK,
                Kind.MODEL_LOADING);
    }

    @Test
    void theVerdictOnTheMicrophoneNeverContradictsTheStatusItself() {
        for (MicrophoneConsent consent : MicrophoneConsent.values()) {
            for (boolean open : new boolean[] {true, false}) {
                for (boolean silent : new boolean[] {true, false}) {
                    MicrophoneStatus status = new MicrophoneStatus(open, "", false, consent, silent);
                    HealthSnapshot health = Health.assess(with(status));
                    if (status.usable()) {
                        assertThat(health.level()).as("%s", status).isEqualTo(Level.OK);
                    } else {
                        assertThat(health.problems()).as("%s", status).isNotEmpty();
                    }
                    if (health.level() == Level.BROKEN) {
                        assertThat(status.usable()).as("%s", status).isFalse();
                    }
                }
            }
        }
    }

    @Test
    void everyMessageFitsAMenuItem() {
        List<Problem> all = new ArrayList<>();
        for (Model.State state : Model.State.values()) {
            for (MicrophoneConsent consent : MicrophoneConsent.values()) {
                for (boolean flag : new boolean[] {true, false}) {
                    all.addAll(Health.assess(new Readings(new Model(state, "m"),
                            new MicrophoneStatus(flag, "", true, consent, true),
                            false, flag, false, "auto")).problems());
                }
            }
        }

        assertThat(all).extracting(Problem::kind).as("every kind was produced")
                .containsAll(Arrays.asList(Kind.values()));
        assertThat(all).allSatisfy(problem -> assertThat(problem.message())
                .doesNotContain("—").doesNotEndWith(".").hasSizeLessThanOrEqualTo(56));
    }

    // ---------- telling only when something changed ----------

    @Test
    void theFirstVerdictIsPublishedEvenWhenAllIsWellAndThenOnlyChanges() {
        List<Object> published = new ArrayList<>();
        Readings[] now = {FINE};
        Health health = new Health(() -> now[0], published::add);
        assertThat(health.current()).isSameAs(HealthSnapshot.UNKNOWN);

        assertThat(health.refresh()).as("the menu needs its status line").isTrue();
        assertThat(health.refresh()).isFalse();
        assertThat(health.refresh()).isFalse();
        assertThat(published).containsExactly(new HealthChanged(Health.assess(FINE)));

        now[0] = new Readings(PARAKEET, HEARING, false, true, true, "auto");
        assertThat(health.refresh()).isTrue();
        assertThat(health.refresh()).isFalse();
        assertThat(health.current().level()).isEqualTo(Level.DEGRADED);

        now[0] = FINE;
        assertThat(health.refresh()).as("and when it is put right").isTrue();
        assertThat(published).hasSize(3);
        assertThat(health.current().level()).isEqualTo(Level.OK);
    }

    @Test
    void aChangeOfLanguageOrModelAloneIsAChange() {
        List<Object> published = new ArrayList<>();
        Readings[] now = {FINE};
        Health health = new Health(() -> now[0], published::add);
        health.refresh();

        now[0] = new Readings(PARAKEET, HEARING, true, true, true, "pl");
        assertThat(health.refresh()).isTrue();
        assertThat(health.current().status()).isEqualTo("Parakeet TDT v3 · pl");

        now[0] = new Readings(new Model(Model.State.READY, "Whisper small"), HEARING, true, true, true, "pl");
        assertThat(health.refresh()).isTrue();
        assertThat(published).hasSize(3);
    }

    @Test
    void aReadingThatFailsPublishesNothingAndTheNextOneStillCounts() {
        List<Object> published = new ArrayList<>();
        boolean[] broken = {true};
        Health health = new Health(() -> {
            if (broken[0]) {
                throw new IllegalStateException("AppKit said no");
            }
            return FINE;
        }, published::add);

        assertThat(health.refresh()).isFalse();
        assertThat(published).isEmpty();

        broken[0] = false;
        assertThat(health.refresh()).isTrue();
    }

    // ---------- the thread ----------

    @Test
    void aRequestIsAnsweredOffTheCallersThreadAndTheWatcherEndsWithTheContext() throws Exception {
        List<Object> published = new CopyOnWriteArrayList<>();
        List<Thread> readers = new CopyOnWriteArrayList<>();
        Readings[] now = {FINE};
        Health health = new Health(() -> {
            readers.add(Thread.currentThread());
            return now[0];
        }, published::add);

        health.refreshSoon();
        assertThat(readers).as("nothing is read before the application is ready, or by the asker").isEmpty();

        health.onReady();
        await(() -> published.size() == 1);

        now[0] = with(Model.of(Model.State.MISSING));
        health.refreshSoon();
        health.refreshSoon();
        health.refreshSoon();
        await(() -> published.size() == 2);

        assertThat(readers).doesNotContain(Thread.currentThread())
                .allSatisfy(thread -> assertThat(thread.getName()).isEqualTo("viskly-health"));
        Thread watcher = readers.getFirst();

        health.destroy();
        watcher.join(2_000);
        assertThat(watcher.isAlive()).as("nothing polls after shutdown").isFalse();

        int reads = readers.size();
        health.refreshSoon();
        health.onReady();
        // "Nothing happened" after a pause proves little: nothing might have had the time.
        // A second watcher, started after those calls and seen to have read, is the
        // measure: one started by them would have read by now as well.
        List<Thread> control = new CopyOnWriteArrayList<>();
        Health other = new Health(() -> {
            control.add(Thread.currentThread());
            return FINE;
        }, event -> { });
        other.onReady();
        await(() -> !control.isEmpty());
        other.destroy();
        assertThat(readers).as("and asking afterwards starts nothing").hasSize(reads);
    }

    @Test
    void springIsToldWhichConstructorIsItsOwn() {
        assertThat(Health.class.getDeclaredConstructors())
                .filteredOn(constructor -> constructor.isAnnotationPresent(Autowired.class))
                .as("with two constructors and no marker the application dies at startup")
                .hasSize(1);
    }

    private static void await(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("timed out waiting for the watcher").isLessThan(deadline);
            Thread.sleep(5);
        }
    }

    private static Readings with(Model model) {
        return new Readings(model, HEARING, true, true, true, "auto");
    }

    private static Readings with(MicrophoneStatus microphone) {
        return new Readings(PARAKEET, microphone, true, true, true, "auto");
    }

    private static MicrophoneStatus consent(MicrophoneConsent consent) {
        return new MicrophoneStatus(true, "", false, consent, false);
    }
}

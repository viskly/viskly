// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.Container;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import javax.swing.JComponent;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.viskly.config.VisklyProperties;
import com.viskly.history.Dictation;
import com.viskly.history.HistoryStore;
import com.viskly.session.SessionEvents;
import com.viskly.settings.Settings;
import com.viskly.ui.theme.Scroll;

/**
 * The list driven the way the settings window and a user drive it, with no screen: the
 * components are given their peers by hand and the pointer is a dispatched event.
 */
class HistoryListTest {

    static {
        // Before anything touches AWT: on macOS a test JVM that initialises it otherwise
        // puts an icon in the Dock for as long as the tests run.
        System.setProperty("java.awt.headless", "true");
    }

    @TempDir
    Path home;

    private RecordingStore store;
    private HistoryList list;
    private JScrollPane scroll;

    @BeforeEach
    void aStoreWithAFewDictations() {
        String real = System.getProperty("user.home");
        System.setProperty("user.home", home.toString());
        try {
            Settings settings = new Settings(new VisklyProperties(
                    Path.of("model.bin"), "pl", 0,
                    new VisklyProperties.Hotkey("RIGHT_COMMAND"),
                    new VisklyProperties.Audio(16_000, 300, 300),
                    new VisklyProperties.Inject(true, 40, 200),
                    new VisklyProperties.Ui(40),
                    new VisklyProperties.Asr(true, 96, false)));
            store = new RecordingStore(settings);
        } finally {
            System.setProperty("user.home", real);
        }
        for (String text : List.of("Jutro jadę do Łodzi", "Call the dentist", "Buy milk",
                "Notatka: w Łodzi o dziewiątej")) {
            store.onTranscript(new SessionEvents.TranscriptReady(text, 300, 1500));
        }
    }

    @AfterEach
    void close() throws Exception {
        if (scroll != null) {
            SwingUtilities.invokeAndWait(scroll::removeNotify);
        }
        HistoryList.source(null);
        store.destroy();
    }

    /** As the settings window does it: in the theme's scroll pane, rows handed in. */
    private void showIn(HistoryList built) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            list = built;
            scroll = Scroll.of(list);
            scroll.setSize(600, 400);
            scroll.addNotify();
            list.reload(store.recent(200));
        });
    }

    private JTextField searchField() {
        return scroll.getColumnHeader() == null ? null
                : find(scroll.getColumnHeader(), JTextField.class);
    }

    private void type(String text) throws Exception {
        SwingUtilities.invokeAndWait(() -> searchField().setText(text));
    }

    private List<JComponent> cards() throws Exception {
        List<JComponent> cards = new ArrayList<>();
        SwingUtilities.invokeAndWait(() -> {
            for (java.awt.Component child : list.getComponents()) {
                if (child instanceof JComponent c && c.isFocusable()) {
                    cards.add(c);
                }
            }
        });
        return cards;
    }

    /**
     * With the screen coordinates given outright: the shorter constructor asks the component
     * where on the screen it is, and here there is no screen.
     */
    private void press(JComponent card, int x) throws Exception {
        SwingUtilities.invokeAndWait(() -> card.dispatchEvent(new MouseEvent(card,
                MouseEvent.MOUSE_PRESSED, System.currentTimeMillis(), 0, x, 20, x, 20, 1, false,
                MouseEvent.BUTTON1)));
    }

    private void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < deadline) {
            boolean[] met = new boolean[1];
            SwingUtilities.invokeAndWait(() -> met[0] = condition.getAsBoolean());
            if (met[0]) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("Timed out waiting for the list");
    }

    private int cardCount() {
        int count = 0;
        for (java.awt.Component child : list.getComponents()) {
            if (child instanceof JComponent c && c.isFocusable()) {
                count++;
            }
        }
        return count;
    }

    @Test
    void theToolbarIsPinnedAboveTheScrollingCards() throws Exception {
        showIn(new HistoryList(store));

        assertThat(searchField()).as("in the column header, which does not scroll").isNotNull();
        assertThat(find(list, JTextField.class)).as("and not among the cards").isNull();
        assertThat(cards()).hasSize(4);
    }

    @Test
    void aListBuiltWithNoArgumentsFindsTheStoreThroughTheBridge() throws Exception {
        HistoryList.source(store);

        showIn(new HistoryList());

        assertThat(searchField()).isNotNull();
    }

    @Test
    void withNoStoreItIsThePlainListItAlwaysWas() throws Exception {
        showIn(new HistoryList());

        assertThat(scroll.getColumnHeader()).isNull();
        assertThat(cards()).hasSize(4);
    }

    @Test
    void typingFiltersAfterAPauseAndNeverOnTheEventThread() throws Exception {
        showIn(new HistoryList(store));

        // Three edits inside one pause: one question to the database, not three.
        type("ł");
        type("ło");
        type("łodzi");
        assertThat(store.searches).as("nothing is asked before the pause is over").isEmpty();

        await(() -> cardCount() == 2);
        assertThat(store.searches).containsExactly("łodzi");
        assertThat(store.searchedOnEventThread).isFalse();
    }

    @Test
    void emptyingTheFieldBringsEverythingBack() throws Exception {
        showIn(new HistoryList(store));
        type("dentist");
        await(() -> cardCount() == 1);

        type("");

        await(() -> cardCount() == 4);
    }

    @Test
    void rowsHandedInDuringASearchDoNotReplaceItsResults() throws Exception {
        showIn(new HistoryList(store));
        type("dentist");
        await(() -> cardCount() == 1);
        store.onTranscript(new SessionEvents.TranscriptReady("A second dentist appointment", 300, 1500));

        // What the settings window does whenever it thinks the history changed.
        SwingUtilities.invokeAndWait(() -> list.reload(store.recent(200)));

        await(() -> cardCount() == 2);
        assertThat(store.searches).containsExactly("dentist", "dentist");
    }

    @Test
    void theCrossAsksFirstAndDeletesOnTheSecondPress() throws Exception {
        showIn(new HistoryList(store));
        List<String> copiedTexts = new CopyOnWriteArrayList<>();
        list.onCopy(dictation -> copiedTexts.add(dictation.text()));
        JComponent newest = cards().get(0);
        SwingUtilities.invokeAndWait(scroll::validate);
        int cross = newest.getWidth() - 20;
        assertThat(newest.getWidth()).isGreaterThan(100);

        press(newest, cross);
        assertThat(store.count()).as("one press only asks").isEqualTo(4);

        press(newest, cross);
        await(() -> cardCount() == 3);
        assertThat(store.count()).isEqualTo(3);
        assertThat(store.recent(10)).extracting(Dictation::text)
                .doesNotContain("Notatka: w Łodzi o dziewiątej");
        assertThat(copiedTexts).as("a press on the cross is not a copy").isEmpty();
    }

    @Test
    void aPressAnywhereElseTakesTheQuestionBackAndTheNextOneCopies() throws Exception {
        showIn(new HistoryList(store));
        List<String> copiedTexts = new CopyOnWriteArrayList<>();
        list.onCopy(dictation -> copiedTexts.add(dictation.text()));
        JComponent newest = cards().get(0);
        SwingUtilities.invokeAndWait(scroll::validate);

        press(newest, newest.getWidth() - 20);
        press(newest, 100);
        assertThat(copiedTexts).as("backing out of a delete is not a copy either").isEmpty();
        press(newest, newest.getWidth() - 20);
        assertThat(store.count()).as("asked again, not deleted").isEqualTo(4);

        press(newest, 100);
        press(newest, 100);
        assertThat(copiedTexts).containsExactly("Notatka: w Łodzi o dziewiątej");
    }

    @Test
    void theStatusLineSaysHowMuchOfTheHistoryIsOnScreen() {
        assertThat(HistoryList.statusLine(0, 0, "", 200)).isEmpty();
        assertThat(HistoryList.statusLine(1, 1, "", 200)).isEqualTo("1 dictation");
        assertThat(HistoryList.statusLine(48, 48, "", 200)).isEqualTo("48 dictations");
        assertThat(HistoryList.statusLine(200, 1834, "", 200)).isEqualTo("The latest 200 of 1,834");

        assertThat(HistoryList.statusLine(0, 1834, "x", 200)).isEmpty();
        assertThat(HistoryList.statusLine(1, 1834, "x", 200)).isEqualTo("1 match");
        assertThat(HistoryList.statusLine(12, 1834, "x", 200)).isEqualTo("12 matches");
        assertThat(HistoryList.statusLine(200, 1834, "x", 200)).isEqualTo("The latest 200 matches");
    }

    @Test
    void anExportFailureIsSaidInWordsNotAsAPath() {
        assertThat(HistoryList.reason(new AccessDeniedException("/Volumes/x/out.md")))
                .isEqualTo("no permission to write there");
        assertThat(HistoryList.reason(new NoSuchFileException("/gone/out.md")))
                .isEqualTo("that folder does not exist");
        assertThat(HistoryList.reason(new IOException("No space left on device")))
                .isEqualTo("No space left on device");
        assertThat(HistoryList.reason(new IllegalStateException())).isEqualTo("IllegalStateException");
    }

    private static <T> T find(Container root, Class<T> type) {
        for (java.awt.Component child : root.getComponents()) {
            if (type.isInstance(child)) {
                return type.cast(child);
            }
            if (child instanceof Container inner) {
                T found = find(inner, type);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** The real store, noting what it was asked and on which thread. */
    private static final class RecordingStore extends HistoryStore {

        final List<String> searches = new CopyOnWriteArrayList<>();
        volatile boolean searchedOnEventThread;

        RecordingStore(Settings settings) {
            super(settings);
        }

        @Override
        public synchronized List<Dictation> search(String query, int limit) {
            searches.add(query);
            searchedOnEventThread |= SwingUtilities.isEventDispatchThread();
            return super.search(query, limit);
        }
    }
}

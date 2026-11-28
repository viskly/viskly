// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.asr;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** How far what a model heard is from what was said, for {@link ModelBenchmark}. */
final class WordErrorRate {

    private WordErrorRate() {
    }

    /**
     * Words as the comparison sees them: lower case, composed Unicode, and everything that
     * is neither a letter nor a digit taken as a space. So punctuation and capitals do not
     * count, "O'Neill" is two words on both sides, and Polish letters do count: "zolc" for
     * "żółć" is an error. Numbers are compared as written, and the references write them
     * in digits, so a model that spells a number out is charged for it.
     */
    static List<String> words(String text) {
        String folded = Normalizer.normalize(text, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
        return Arrays.stream(folded.split("[^\\p{L}\\p{Nd}]+")).filter(word -> !word.isEmpty()).toList();
    }

    /** Substitutions, deletions and insertions needed to turn what was heard into the reference. */
    static int errors(String reference, String heard) {
        List<String> ref = words(reference);
        List<String> hyp = words(heard);
        int[] previous = new int[hyp.size() + 1];
        for (int j = 0; j <= hyp.size(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= ref.size(); i++) {
            int[] current = new int[hyp.size() + 1];
            current[0] = i;
            for (int j = 1; j <= hyp.size(); j++) {
                int substitute = previous[j - 1] + (ref.get(i - 1).equals(hyp.get(j - 1)) ? 0 : 1);
                current[j] = Math.min(substitute, Math.min(previous[j], current[j - 1]) + 1);
            }
            previous = current;
        }
        return previous[hyp.size()];
    }
}

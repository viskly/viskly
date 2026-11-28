#!/usr/bin/env bash
# Copyright (C) 2026 Karol Krawczyk
# SPDX-License-Identifier: GPL-3.0-only
# Makes the test recordings for the model benchmark (ModelBenchmark in src/test).
#
#   ./scripts/make-bench-audio.sh <directory>
#
# Output: <name>.wav (16 kHz, mono, 16-bit) and <name>.txt (what was said) for each line
# below. The recordings are not committed: they are synthetic and this script makes the
# same ones again on any Mac that has the voices. The name says what a file is for:
#
#   pl-NN, en-NN         sentences of 4 to 15 seconds
#   pl-long, en-long     one passage of about 45 seconds, for the path past 30 seconds
#   short-pl-NN, ...     one or two words, about a second: the audio-context floor
#   mid-pl-NN, ...       a short sentence of two to three seconds, for the same question
#
# This is text-to-speech, not a person at a microphone: no accent, no hesitation, no room,
# no noise. It ranks models against each other on clean speech and says little about how
# any of them copes with a real voice. The texts carry what dictation trips over: names,
# numbers, and in Polish the diacritics and the inflection.
#
# Needs the voices Zosia (Polish) and Samantha (English): System Settings > Accessibility >
# Spoken Content > System voice > Manage Voices.

set -euo pipefail

OUT="${1:?Usage: make-bench-audio.sh <directory>}"
PL_VOICE="${VISKLY_BENCH_PL_VOICE:-Zosia}"
EN_VOICE="${VISKLY_BENCH_EN_VOICE:-Samantha}"

for voice in "${PL_VOICE}" "${EN_VOICE}"; do
  say -v '?' | grep -q "^${voice} " || { echo "No voice ${voice} installed."; exit 1; }
done
mkdir -p "${OUT}"

speak() {
  local name="$1" voice="$2" text="$3"
  say -v "${voice}" -o "${OUT}/${name}.aiff" "${text}"
  afconvert -f WAVE -d LEI16@16000 -c 1 "${OUT}/${name}.aiff" "${OUT}/${name}.wav"
  rm "${OUT}/${name}.aiff"
  printf '%s\n' "${text}" > "${OUT}/${name}.txt"
}

speak pl-01 "${PL_VOICE}" "Dzień dobry, chciałbym umówić wizytę u doktora Wiśniewskiego na przyszły czwartek."
speak pl-02 "${PL_VOICE}" "Zażółć gęślą jaźń, a potem sprawdź, czy źdźbło trawy rośnie w ogródku."
speak pl-03 "${PL_VOICE}" "Spotkanie z Katarzyną Nowak i Grzegorzem Brzęczyszczykiewiczem przenosimy na piątek o piętnastej trzydzieści."
speak pl-04 "${PL_VOICE}" "Faktura numer 2047 opiewa na 1350 złotych i trzeba ją opłacić do 14 grudnia."
speak pl-05 "${PL_VOICE}" "Wyślij proszę tę wiadomość do całego zespołu jeszcze dzisiaj wieczorem."
speak pl-06 "${PL_VOICE}" "W Szczecinie i w Łodzi pada deszcz, natomiast w Krakowie świeci słońce, a temperatura wynosi 12 stopni."
speak pl-07 "${PL_VOICE}" "Nie jestem pewna, czy zdążymy przed zamknięciem sklepu, więc lepiej zadzwońmy wcześniej."
speak pl-08 "${PL_VOICE}" "Zanim wyjdziesz z biura, zapisz wszystkie otwarte dokumenty, wyłącz drukarkę na drugim piętrze i zostaw klucze u pani Małgorzaty w recepcji, bo jutro rano przyjeżdża ekipa remontowa."
speak pl-long "${PL_VOICE}" "Wczoraj wieczorem wróciłam z Gdańska pociągiem, który miał prawie 40 minut opóźnienia. Na dworcu czekał na mnie Michał Zieliński, mój kolega ze studiów, z którym nie widziałam się od 6 lat. Poszliśmy na kolację do małej restauracji przy ulicy Świętojańskiej, gdzie podają najlepsze pierogi z kapustą i grzybami w całym mieście. Rozmawialiśmy o pracy, o podróżach i o tym, jak bardzo zmieniło się nasze życie. Michał opowiedział mi, że w marcu przeprowadza się do Wrocławia, ponieważ dostał tam propozycję pracy w firmie zajmującej się sztuczną inteligencją. Obiecałam, że odwiedzę go wiosną, kiedy tylko skończę obecny projekt i znajdę kilka wolnych dni."

speak en-01 "${EN_VOICE}" "Good morning, I would like to book an appointment with Doctor Henderson for next Thursday."
speak en-02 "${EN_VOICE}" "The quick brown fox jumps over the lazy dog while the cat watches from the window."
speak en-03 "${EN_VOICE}" "We are moving the meeting with Catherine O'Neill and Rajesh Patel to Friday at half past three."
speak en-04 "${EN_VOICE}" "Invoice number 2047 comes to 1350 dollars and has to be paid by December 14."
speak en-05 "${EN_VOICE}" "Please send this message to the whole team before the end of the day."
speak en-06 "${EN_VOICE}" "It is raining in Seattle and in Boston, but the sun is shining in Phoenix and the temperature is 72 degrees."
speak en-07 "${EN_VOICE}" "I am not sure we will make it before the shop closes, so we had better call ahead."
speak en-08 "${EN_VOICE}" "Before you leave the office, save every open document, switch off the printer on the second floor and leave the keys with Margaret at reception, because the builders are arriving first thing tomorrow morning."
speak en-long "${EN_VOICE}" "Yesterday evening I came back from Edinburgh on a train that was almost 40 minutes late. Michael Thompson, a friend from university I had not seen for 6 years, was waiting for me at the station. We went for dinner at a small restaurant on Victoria Street, where they serve the best mushroom risotto in the whole city. We talked about work, about travelling, and about how much our lives have changed. Michael told me that he is moving to Manchester in March, because he was offered a job at a company that works on artificial intelligence. I promised to visit him in the spring, as soon as I finish my current project and find a few free days. Until then we agreed to call each other every other Sunday, which we both know is the kind of promise that is easy to make and hard to keep."

speak short-pl-01 "${PL_VOICE}" "Tak."
speak short-pl-02 "${PL_VOICE}" "Nie."
speak short-pl-03 "${PL_VOICE}" "Dziękuję."
speak short-pl-04 "${PL_VOICE}" "Dzięki."
speak short-pl-05 "${PL_VOICE}" "Wyślij wiadomość."
speak short-pl-06 "${PL_VOICE}" "Otwórz nowy plik."
speak short-pl-07 "${PL_VOICE}" "Zamknij okno."
speak short-pl-08 "${PL_VOICE}" "Zapisz dokument."
speak short-en-01 "${EN_VOICE}" "Okay."
speak short-en-02 "${EN_VOICE}" "Thanks."
speak short-en-03 "${EN_VOICE}" "Yes."
speak short-en-04 "${EN_VOICE}" "No."
speak short-en-05 "${EN_VOICE}" "Save the document."
speak short-en-06 "${EN_VOICE}" "See you tomorrow."
speak short-en-07 "${EN_VOICE}" "New paragraph."
speak short-en-08 "${EN_VOICE}" "Sure."

speak mid-pl-01 "${PL_VOICE}" "Wyślij to jutro rano do Anny."
speak mid-pl-02 "${PL_VOICE}" "Zadzwonię do ciebie po obiedzie."
speak mid-pl-03 "${PL_VOICE}" "Proszę zamówić taksówkę na ósmą."
speak mid-pl-04 "${PL_VOICE}" "Nie wiem, czy to dobry pomysł."
speak mid-pl-05 "${PL_VOICE}" "Spotkajmy się w środę przed południem."
speak mid-pl-06 "${PL_VOICE}" "Dodaj mleko i chleb do listy zakupów."
speak mid-en-01 "${EN_VOICE}" "Send it to Anna tomorrow morning."
speak mid-en-02 "${EN_VOICE}" "I will call you back after lunch."
speak mid-en-03 "${EN_VOICE}" "Please book a taxi for eight o'clock."
speak mid-en-04 "${EN_VOICE}" "I am not sure that is a good idea."
speak mid-en-05 "${EN_VOICE}" "Let us meet on Wednesday before noon."
speak mid-en-06 "${EN_VOICE}" "Add milk and bread to the shopping list."

echo "Done: $(find "${OUT}" -name '*.wav' | wc -l | tr -d ' ') recordings in ${OUT}"

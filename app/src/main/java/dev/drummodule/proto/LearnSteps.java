package dev.drummodule.proto;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** The zones the "Learn my module" wizard asks for, and the GM note each one should play. */
final class LearnSteps {
    private LearnSteps() {}

    static final class Step {
        final String prompt;
        final int kitNote; // -1 for the pedal step

        Step(String prompt, int kitNote) {
            this.prompt = prompt;
            this.kitNote = kitNote;
        }

        boolean isPedal() {
            return kitNote < 0;
        }
    }

    static final List<Step> ALL = Collections.unmodifiableList(Arrays.asList(
            new Step("Open and close the hi-hat pedal fully a few times, then tap Next", -1),
            new Step("Kick", 36),
            new Step("Snare head", 38),
            new Step("Snare rim shot", 40),
            new Step("Snare cross-stick (skip if your module has none)", 37),
            new Step("Tom 1 head", 48),
            new Step("Tom 1 rim", 48),
            new Step("Tom 2 head", 45),
            new Step("Tom 2 rim", 45),
            new Step("Tom 3 head", 43),
            new Step("Tom 3 rim", 43),
            new Step("Tom 4 head", 41),
            new Step("Hi-hat bow, pedal fully OPEN", 46),     // 12
            new Step("Hi-hat bow, pedal fully CLOSED", 42),   // 13
            new Step("Hi-hat edge, pedal fully OPEN", 46),    // 14
            new Step("Hi-hat edge, pedal fully CLOSED", 42),  // 15
            new Step("Hi-hat pedal chick (press the pedal down)", 44),
            new Step("Crash 1 bow", 49),
            new Step("Crash 1 edge", 49),
            new Step("Ride bow", 51),
            new Step("Ride edge", 51),
            new Step("Ride bell", 53),
            new Step("Crash 2 bow", 57),
            new Step("Crash 2 edge", 57)));

    /** Step indexes of {open, closed} hits on the same hi-hat zone. */
    static final int[][] HH_PAIRS = { { 12, 13 }, { 14, 15 } };
}

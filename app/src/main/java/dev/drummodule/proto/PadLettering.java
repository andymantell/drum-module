package dev.drummodule.proto;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a pad on the Play kit picture has engraved (cymbals) or printed (drum
 * heads) on it, worked out from the name of the sound it plays:
 * the size in the middle at the top ("16″"), the type round the bottom edge
 * ("CRASH", "TOM 1") and anything else the name says round the top edge
 * ("SABIAN AA", "TIGHT", "HYBRID"). Only words in the name are used, so a size
 * or a maker only shows where the kit's source states one. A store kit can
 * give its own wording for a sound in KitSoundNames ("name {TOP/BOTTOM}").
 */
final class PadLettering {
    /** The middle size numeral ("16″"), or null. */
    final String size;
    /** Round the top edge, or null. */
    final String top;
    /** Round the bottom edge, or null. */
    final String bottom;

    PadLettering(String size, String top, String bottom) {
        this.size = empty(size) ? null : size;
        this.top = empty(top) ? null : top;
        this.bottom = empty(bottom) ? null : bottom;
    }

    boolean isEmpty() {
        return size == null && top == null && bottom == null;
    }

    private static boolean empty(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static final Pattern SIZE = Pattern.compile("(\\d{1,2})(?:\"|\u2033|in\\b)");
    private static final Pattern OVERRIDE = Pattern.compile("\\{([^}/]*)/([^}]*)\\}\\s*$");

    /** A sound name with any {TOP/BOTTOM} wording taken off, for showing as text. */
    static String plainName(String name) {
        return name == null ? null : OVERRIDE.matcher(name).replaceAll("").trim();
    }

    /** The lettering for a pad playing this sound. */
    static PadLettering of(boolean cymbal, String name) {
        if (name == null) return new PadLettering(null, null, null);
        String plain = plainName(name);
        String size = size(plain);
        Matcher o = OVERRIDE.matcher(name);
        if (o.find()) return new PadLettering(size, o.group(1).trim(), o.group(2).trim());
        String type = cymbal ? or(cymbalType(plain), drumType(plain)) : or(drumType(plain), cymbalType(plain));
        String l = plain.toLowerCase(Locale.ROOT);
        String top;
        if (type == null) {
            // Not a drum or cymbal by name (a clap, a cowbell): the whole name round the bottom.
            String rest = words(SIZE.matcher(l).replaceAll(" "));
            return new PadLettering(size, null, rest.toUpperCase(Locale.ROOT));
        }
        int as = l.indexOf("played as a");
        if (as >= 0) {
            // "22" snare played as a tom": the drum it is round the top, what it's played as below.
            top = l.substring(0, as);
        } else {
            top = l;
        }
        top = SIZE.matcher(top).replaceAll(" ");
        top = top.replace("pedal sets openness", " ");
        if (as < 0) top = top.replaceAll("\\b(" + TYPE_WORDS.get(type) + ")\\b", " ");
        // Plain numbers ("Tom 1", "Hybrid snare 3") go with the type: TOM 1, SNARE 3.
        StringBuilder num = new StringBuilder();
        List<String> kept = new ArrayList<>();
        for (String w : words(top).split(" ")) {
            if (w.isEmpty()) continue;
            if (w.matches("\\d{1,2}") && as < 0) num.append(' ').append(w);
            else kept.add(w);
        }
        // With a maker or model round the top, how it's played joins the type below
        // ("SABIAN AA" / "CRASH CHOKE"), so neither edge gets crowded.
        List<String> maker = new ArrayList<>(), playing = new ArrayList<>();
        for (String w : kept) (PLAYING.contains(w) ? playing : maker).add(w);
        StringBuilder bottom = new StringBuilder(type).append(num);
        if (!maker.isEmpty() && !playing.isEmpty()) {
            for (String w : playing) bottom.append(' ').append(w);
            kept = maker;
        }
        return new PadLettering(size, String.join(" ", kept).toUpperCase(Locale.ROOT),
                bottom.toString().toUpperCase(Locale.ROOT));
    }

    /** Words for how a sound is played, not what it is. */
    private static final java.util.Set<String> PLAYING = new java.util.HashSet<>(java.util.Arrays.asList(
            "closed", "open", "half-open", "tight", "loose", "pedal", "foot", "shank", "bell", "choke", "edge",
            "bow", "tip", "rimshot", "cross-stick", "crashed", "ridden", "swish", "splash", "second", "left",
            "right", "hand", "off-centre", "muted", "stick", "shot", "extra", "hit", "brush", "stir", "dig",
            "flutter", "long", "short", "snares", "off", "clicks"));

    private static final java.util.Map<String, String> TYPE_WORDS = new java.util.HashMap<>();
    static {
        TYPE_WORDS.put("CRASH", "crash");
        TYPE_WORDS.put("RIDE", "ride");
        TYPE_WORDS.put("HI-HAT", "hi-hat|hihat|hat");
        TYPE_WORDS.put("CHINA", "china");
        TYPE_WORDS.put("SPLASH", "splash");
        TYPE_WORDS.put("STACK", "stack|cymbal");
        TYPE_WORDS.put("KICK", "kick");
        TYPE_WORDS.put("SNARE", "snare");
        TYPE_WORDS.put("TOM", "toms?");
        TYPE_WORDS.put("FLOOR TOM", "floor|toms?");
    }

    private static String or(String a, String b) {
        return a != null ? a : b;
    }

    /** Lower-case words with punctuation (but not & or -) turned into single spaces. */
    private static String words(String s) {
        return s.replaceAll("[^\\p{L}\\p{N}&\\-]+", " ").replaceAll("(^|\\s)-+|-+(\\s|$)", " ").trim()
                .replaceAll("\\s+", " ");
    }

    /** The size a name states ("17\" Sabian AAX crash" gives 17″), or null; a stack names several, so none. */
    static String size(String name) {
        if (name == null || name.toLowerCase(Locale.ROOT).contains("stack")) return null;
        Matcher m = SIZE.matcher(name);
        return m.find() ? m.group(1) + "\u2033" : null;
    }

    /** The kind of cymbal a sound name says (CRASH, RIDE, CHINA, SPLASH, HI-HAT, STACK), or null. */
    static String cymbalType(String name) {
        if (name == null) return null;
        String l = name.toLowerCase(Locale.ROOT);
        if (l.contains("stack")) return "STACK";
        if (l.contains("china")) return "CHINA";
        if (l.contains("splash") && !l.contains("hat")) return "SPLASH";
        if (l.contains("hat")) return "HI-HAT";
        if (l.contains("ride")) return "RIDE";
        if (l.contains("crash")) return "CRASH";
        return null;
    }

    /**
     * The kind of drum a sound name says (KICK, SNARE, TOM, FLOOR TOM), or null.
     * "22\" snare played as a tom" is a tom: the pad is what it's played as.
     */
    static String drumType(String name) {
        if (name == null) return null;
        String l = name.toLowerCase(Locale.ROOT);
        int as = l.indexOf("played as a");
        if (as >= 0) l = l.substring(as);
        if (l.contains("floor")) return "FLOOR TOM";
        if (l.matches(".*\\btoms?\\b.*")) return "TOM"; // not the "tom" in "Custom"
        if (l.contains("kick")) return "KICK"; // "kick with snare wires" is a kick
        if (l.contains("snare") || l.contains("side stick") || l.contains("cross-stick")) return "SNARE";
        return null;
    }

    @Override
    public String toString() {
        return "[" + size + " | " + top + " | " + bottom + "]";
    }
}

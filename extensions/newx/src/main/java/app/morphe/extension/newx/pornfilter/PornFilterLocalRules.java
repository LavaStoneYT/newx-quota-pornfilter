package app.morphe.extension.newx.pornfilter;

import java.util.Locale;

/**
 * Deterministic offline pre-filter for unambiguous porn triggers. Runs before any network
 * scan on the combined post + quoted/reposted text, so explicit solicitations, adult-site
 * links, and sexual emoji signaling are hidden instantly (and cached as verdicts) without
 * spending model calls.
 *
 * <p>Every term here is chosen to be unambiguous in social-media context: word-boundary
 * matching (letters/digits/underscore count as word characters) keeps ordinary words that
 * merely contain a trigger as a substring ("Essex", "xxxHolic", "sextet") safe. Anything
 * borderline is intentionally left to the model questions instead.
 */
final class PornFilterLocalRules {

    /**
     * Unambiguous trigger terms matched on word boundaries (lowercase input). A post whose
     * text matches any of these is hidden deterministically.
     */
    private static final String[] WORD_TERMS = {
            // general markers
            "nsfw", "porn", "porno", "pornos", "pornography", "pornographic",
            "xxx", "hentai", "ecchi", "rule34", "r34", "lewd", "smut", "fappening",
            "nudes", "noodz",
            // acts and body-part slang with no clean reading
            "blowjob", "blowjobs", "blow job", "handjob", "handjobs", "hand job",
            "cumshot", "creampie", "creampies", "gangbang", "orgy", "orgies",
            "dildo", "dildos", "threesome", "threesomes", "foursome",
            "anal sex", "oral sex", "sexting", "bdsm", "gooning", "horny",
            "jerk off", "jerking off",
            // adult-platform and solicitation markers
            "onlyfans", "fansly", "camgirl", "camgirls", "cam girl", "cam girls",
            "premium snapchat",
    };

    /**
     * Adult-site domain fragments matched as substrings; typed-out links are unambiguous
     * regardless of surrounding characters. X rewrites posted links to t.co, but visibly
     * typed domains survive in the text.
     */
    private static final String[] DOMAIN_FRAGMENTS = {
            "onlyfans.com", "fansly.com", "pornhub.com", "xvideos.com", "xhamster",
            "redtube.com", "youporn.com", "spankbang", "stripchat", "chaturbate",
            "camsoda", "bongacams", "manyvids", "clips4sale", "iwantclips",
            "loyalfans.com", "mym.fans", "frisk.chat",
    };

    private static final String EGGPLANT = "\uD83C\uDF46";        // 🍆
    private static final String PEACH = "\uD83C\uDF51";           // 🍑
    private static final String SWEAT_DROPS = "\uD83D\uDCA6";     // 💦
    private static final String HOT_FACE = "\uD83E\uDD75";        // 🥵

    private PornFilterLocalRules() {
    }

    /** Whether the combined text carries an unambiguous local porn trigger. */
    static boolean hasTrigger(String text) {
        if (text == null || text.isEmpty()) return false;
        String value = text.toLowerCase(Locale.ROOT);
        for (String term : WORD_TERMS) {
            if (containsWord(value, term)) return true;
        }
        for (String fragment : DOMAIN_FRAGMENTS) {
            if (value.contains(fragment)) return true;
        }
        return hasSexualEmojiCombo(value);
    }

    /**
     * Word-boundary containment: the match must not be preceded or followed by a word
     * character, so "porn" matches "#porn" and "porn." but not "Essex" or "xxxHolic".
     */
    private static boolean containsWord(String value, String term) {
        int index = value.indexOf(term);
        while (index >= 0) {
            int end = index + term.length();
            boolean startBoundary = index == 0 || !isWordChar(value.charAt(index - 1));
            boolean endBoundary = end >= value.length() || !isWordChar(value.charAt(end));
            if (startBoundary && endBoundary) return true;
            index = value.indexOf(term, end);
        }
        return false;
    }

    private static boolean isWordChar(char character) {
        return character == '_'
                || Character.isLetterOrDigit(character);
    }

    /**
     * A single eggplant or peach emoji can be food; paired with the sweat-droplets or
     * hot-face emoji it is the established sexual signal. The combination is treated as a
     * trigger while each emoji alone stays allowed.
     */
    private static boolean hasSexualEmojiCombo(String value) {
        boolean arousal = value.contains(SWEAT_DROPS) || value.contains(HOT_FACE);
        if (!arousal) return false;
        return value.contains(EGGPLANT) || value.contains(PEACH);
    }
}

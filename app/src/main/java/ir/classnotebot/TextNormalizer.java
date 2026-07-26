package ir.classnotebot;

/**
 * Persian text normalisation used for button / course matching.
 *
 * Handles: ZWNJ (\u200c), RTL/LTR marks, Arabic vs Persian Yeh and Kaf,
 * Arabic-Indic digits, repeated whitespace, case folding.
 *
 * The same algorithm is mirrored in JS inside Automation.java so that
 * Java-side and DOM-side matching never disagree.
 */
public class TextNormalizer {

    public static String norm(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                // directionality + zero-width marks -> drop
                case '\u200c': case '\u200d': case '\u200e': case '\u200f':
                case '\u202a': case '\u202b': case '\u202c': case '\u202d': case '\u202e':
                case '\ufeff':
                    continue;
                // Arabic Yeh / Alef Maksura -> Persian Yeh
                case '\u064a': case '\u0649': c = '\u06cc'; break;
                // Arabic Kaf -> Persian Keheh
                case '\u0643': c = '\u06a9'; break;
                // Heh variants
                case '\u06c0': c = '\u0647'; break;
                default:
                    // Arabic-Indic and Extended Arabic-Indic digits -> ASCII
                    if (c >= '\u0660' && c <= '\u0669') c = (char) ('0' + (c - '\u0660'));
                    else if (c >= '\u06f0' && c <= '\u06f9') c = (char) ('0' + (c - '\u06f0'));
                    break;
            }
            if (Character.isWhitespace(c) || c == '\u00a0') c = ' ';
            sb.append(c);
        }
        // collapse whitespace, lowercase
        return sb.toString().replaceAll("\\s+", " ").trim().toLowerCase();
    }

    public static boolean contains(String haystack, String needle) {
        return norm(haystack).contains(norm(needle));
    }

    /** Safe filename fragment: spaces -> dash, path separators removed. */
    public static String slug(String s) {
        if (s == null) return "class";
        String t = s.replaceAll("[\\\\/:*?\"<>|]", "").trim();
        t = t.replaceAll("\\s+", "-");
        return t.isEmpty() ? "class" : t;
    }
}

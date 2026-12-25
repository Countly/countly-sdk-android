package ly.count.android.sdk.sessionreplay;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds what reads as an email, a card number, an IBAN or a phone number in the texts of a screen, for the projects that
 * hide it. Only which of them it was leaves the device. The web SDK finds the same: they share the examples in
 * sensitive-texts.json.
 */
final class SessionReplaySensitiveTexts {
    private static final String[] LABELS = { "[email]", "[card]", "[iban]", "[phone]" };
    private static final int EMAIL = 0;
    private static final int CARD = 1;
    private static final int IBAN = 2;
    private static final int PHONE = 3;

    /** What of a typed value says nothing: all but letters, digits and the signs of an email */
    private static final Pattern NOT_TYPED = Pattern.compile("[^\\p{L}\\p{N}@._+]");
    private static final Pattern NUMBER_ONLY = Pattern.compile("[0-9+]+");

    /** The first character of a found text says its kind, the rest go on: characters no text holds, as many as it had */
    private static final char FIRST = '﷐';
    private static final char REST = '﷟';
    /** Between the texts of two nodes */
    private static final char NEXT_NODE = '\n';

    private static final String SPACES = " \\u00a0\\u2007\\u2009\\u202f";
    private static final String DASHES = "\\-\\u2010-\\u2013";
    private static final String GAP = "(?:[" + SPACES + "]?[" + DASHES + "./][" + SPACES + "]?|[" + SPACES + "])";
    private static final String ENDS = "(?![\\p{L}\\p{N}@]|[.,:\\-]\\d)";

    /** Also one the app cut short ("jane@exam…") */
    private static final Pattern EMAILS = Pattern.compile("[\\p{L}\\p{N}._%+*'\\-]{0,63}[\\p{L}\\p{N}_*+\\-]@"
        + "(?:(?:[\\p{L}\\p{N}\\-]{1,63}\\.){1,8}\\p{L}[\\p{L}\\p{N}\\-]{0,62}|[\\p{L}\\p{N}][\\p{L}\\p{N}.\\-]{0,63}(?=\\u2026|\\.\\.))");
    private static final Pattern IBANS = Pattern.compile("[A-Za-z]{2}[0-9]{2}(?:[" + SPACES + DASHES + "\\n]?[A-Za-z0-9]){11,30}");
    private static final Pattern NUMBERS = Pattern.compile("[0-9]+(?:[" + SPACES + DASHES + ".\\n][0-9]+)*");
    private static final Pattern DIGITS = Pattern.compile("[0-9]+");
    /** The numbers a card can start with */
    private static final Pattern CARD_START = Pattern.compile("^(?:3[04-9]|4|5|6|2[2-7]|81|9792)");
    private static final Pattern[] PHONES = {
        // +90 532 123 45 67, +1 (555) 123-4567
        phone("\\+[0-9](?:" + GAP + "?\\(?[0-9]\\)?){7,14}"),
        // 0532 123 45 67, 0 (532) 123 45 67, 020 7946 0958
        phone("0(?:[0-9]{2,4}" + GAP + "|" + GAP + "?\\([0-9]{2,4}\\)" + GAP + "?)[0-9]{2,4}(?:" + GAP + "[0-9]{2,4}){1,4}"),
        // 01 42 68 53 00
        phone("0[1-9](?:" + GAP + "[0-9]{2}){4}"),
        // 8 (912) 345-67-89
        phone("8" + GAP + "?\\(?[0-9]{3}\\)?" + GAP + "?[0-9]{3}" + GAP + "[0-9]{2}" + GAP + "[0-9]{2}"),
        // (555) 123-4567, 555 123 45 67, 1-555-123-4567
        phone("(?:1" + GAP + ")?(?:\\([2-9][0-9]{2}\\)" + GAP + "?|[2-9][0-9]{2}" + GAP + ")[0-9]{3}" + GAP + "[0-9]{2}" + GAP + "?[0-9]{2}"),
        // 05321234567
        phone("0[1-9][0-9]{8,9}"),
        // 0171 2345678, 01632 960001
        phone("0[1-9][0-9]{1,4}" + GAP + "[0-9]{5,8}"),
        // (11) 98765-4321
        phone("\\([0-9]{2}\\)" + GAP + "?[0-9]{4,5}" + GAP + "[0-9]{4}"),
        // 98765 43210
        phone("[6-9][0-9]{4}" + GAP + "[0-9]{5}"),
        // 138 0013 8000
        phone("1[3-9][0-9]" + GAP + "[0-9]{4}" + GAP + "[0-9]{4}"),
        // 612 34 56 78
        phone("[67][0-9]{2}(?:" + GAP + "[0-9]{2}){3}")
    };
    /** One that is still being typed, at the end of its text or before the marks for what is missing ("4111 1111 1••• ••••") */
    private static final String REST_TO_TYPE = "(?=[\\s\u2022\u25cf\u00b7*_#xX\\-]*\\z)";
    private static final Pattern TYPED_CARD = Pattern.compile("(?:[0-9]{4}(?:[ \\-][0-9]{4}){1,2}[ \\-][0-9]{1,4}|3[47][0-9]{2}[ \\-][0-9]{6}(?:[ \\-][0-9]{1,4})?)" + REST_TO_TYPE);
    private static final Pattern TYPED_IBAN = Pattern.compile("[A-Z]{2}[0-9]{2}(?: [A-Z0-9]{4})+(?: [A-Z0-9]{1,3})?" + REST_TO_TYPE);
    private static final Pattern TYPED_EMAIL = Pattern.compile("[\\p{L}\\p{N}._%+*'\\-]{0,63}[\\p{L}\\p{N}_*+\\-]@(?:\\p{L}[\\p{L}\\p{N}.\\-]{0,63})?\\z");
    private static final Pattern AFTER_DIGIT = Pattern.compile("[0-9][ \\-]$");
    /** The first digits of a card number name its bank, no person */
    private static final int LEAST_TYPED_DIGITS = 9;
    private static final int LEAST_TYPED_EMAIL = 3;
    private static final int LONGEST_TYPED = 80;
    /** How long an IBAN is, by its country */
    private static final String IBAN_LENGTHS = "AD24AE23AL28AT20AZ28BA20BE16BG22BH22BR29BY28CH21CR22CY28CZ24DE22DK18DO28EE20EG29ES24FI18FO18FR27GB22GE22GI23GL18GR27GT28HR21HU28IE22IL23IQ23IS26IT27JO30KW30KZ20LB28LC32"
        + "LI21LT20LU20LV21LY25MC27MD24ME22MK19MR27MT31MU30NL18NO15PK24PL28PS29PT25QA29RO24RS22SA24SC31SE24SI19SK24SM27ST25SV28TN24TR26UA29VA22VG24XK20";
    /** The zeros of other scripts' digits */
    private static final char[] ZEROS = { 0x0660, 0x06F0, 0x0966, 0x09E6, 0x0E50, 0xFF10 };
    /** What a number or an IBAN can not come right after: it would be the end of something longer */
    private static final Pattern IN_WORD = Pattern.compile("[\\p{L}\\p{N}]$");
    private static final Pattern IN_NUMBER = Pattern.compile("(?:[\\p{L}\\p{N}@#_]|[0-9][.,:\\-])$");
    /** +12.345.678: an amount */
    private static final Pattern GROUPED = Pattern.compile("\\+?[0-9]{1,3}(?:([.,])[0-9]{3})(?:\\1[0-9]{3})*");
    /** All ten digits in order are the ones a rolling counter turns through */
    private static final String COUNTER = "0123456789";
    /** The digits a number that was cut short needs for its start to be hidden */
    private static final int CUT_DIGITS = 6;
    /** How far apart the parts of one number are at most, in heights of their text */
    private static final double MOST_GAP = 2.5;

    /** A shorter text is a name or a number more often than not: no part of it shows */
    private static final int LEAST_PART_LENGTH = 6;
    /** The most characters of a text that show where only a part does */
    private static final int MOST_PART_SHOWN = 10;

    /** A part of a text to hide */
    private static final class Found {
        final int kind;
        final int from;
        final int to;

        Found(int kind, int from, int to) {
            this.kind = kind;
            this.from = from;
            this.to = to;
        }
    }

    /** A text as it reads, and where in the text each of its characters is, null when nothing changed */
    private static final class Read {
        final String text;
        @Nullable final int[] at;

        Read(@NonNull String text, @Nullable int[] at) {
            this.text = text;
            this.at = at;
        }

        int from(int place) {
            return at == null ? place : at[place];
        }

        int to(int place) {
            return at == null ? place : at[place - 1] + 1;
        }
    }

    /** What a field holds that is sensitive, without what is between its parts */
    private static final class Typed {
        final int kind;
        final String text;

        Typed(int kind, @NonNull String text) {
            this.kind = kind;
            this.text = text;
        }
    }

    /** What the fields of the screen being read hold that is sensitive */
    private final List<Typed> typed = new ArrayList<>();
    /** The texts of the screen read last, with what was found in them marked */
    private Map<String, String> known = new HashMap<>();

    @NonNull private static Pattern phone(@NonNull String form) {
        return Pattern.compile(form + ENDS);
    }

    // Finding

    private static boolean isUnseen(char c) {
        return c == 0x00AD || c >= 0x200B && c <= 0x200F || c >= 0x202A && c <= 0x202E || c >= 0x2060 && c <= 0x2069 || c == 0xFEFF;
    }

    private static boolean isBlank(char c) {
        return c == ' ' || c == 0x00A0 || c == 0x2007 || c == 0x2009 || c == 0x202F;
    }

    private static char plain(char c) {
        for (char zero : ZEROS) {
            if (c >= zero && c <= zero + 9) {
                return (char) ('0' + c - zero);
            }
        }
        return c >= 0xFF01 && c <= 0xFF5E ? (char) (c - 0xFEE0) : c;
    }

    /**
     * A text as it reads: no characters that show nothing, one space for several, and digits and signs of other scripts
     * and widths as the usual ones.
     */
    @NonNull private static Read asRead(@NonNull String text) {
        StringBuilder read = new StringBuilder(text.length());
        int[] at = new int[text.length()];
        boolean changed = false;
        for (int index = 0; index < text.length(); index++) {
            char c = text.charAt(index);
            if (isUnseen(c) || isBlank(c) && read.length() > 0 && isBlank(read.charAt(read.length() - 1))) {
                changed = true;
                continue;
            }
            char plain = plain(c);
            changed = changed || plain != c;
            at[read.length()] = index;
            read.append(plain);
        }
        return changed ? new Read(read.toString(), at) : new Read(text, null);
    }

    /** Finds the start of a card number, an IBAN or an email that is still being typed */
    private static void findTyped(@NonNull String text, @NonNull List<Found> found) {
        int start = Math.max(text.length() - LONGEST_TYPED, 0);
        String end = text.substring(start);
        Matcher card = TYPED_CARD.matcher(end);
        Matcher iban = TYPED_IBAN.matcher(end);
        Matcher email = TYPED_EMAIL.matcher(end);
        if (card.find() && isTypedCard(card.group(), text.substring(0, start + card.start()))) {
            add(found, CARD, start + card.start(), start + card.end());
        } else if (iban.find() && iban.group().replace(" ", "").length() < ibanLengthOf(iban.group()) && !IN_WORD.matcher(text.substring(0, start + iban.start())).find()) {
            add(found, IBAN, start + iban.start(), start + iban.end());
        } else if (email.find() && !IN_WORD.matcher(text.substring(0, start + email.start())).find()) {
            add(found, EMAIL, start + email.start(), start + email.end());
        }
    }

    private static boolean isTypedCard(@NonNull String number, @NonNull String before) {
        int digits = digitCount(number);
        return digits >= LEAST_TYPED_DIGITS && digits < 16 && CARD_START.matcher(number).find() && !IN_WORD.matcher(before).find() && !AFTER_DIGIT.matcher(before).find();
    }

    private static int digitCount(@NonNull String text) {
        int count = 0;
        for (int index = 0; index < text.length(); index++) {
            count += text.charAt(index) >= '0' && text.charAt(index) <= '9' ? 1 : 0;
        }
        return count;
    }

    /** How long an IBAN that starts with a country is, or 0 for none */
    private static int ibanLengthOf(@NonNull String text) {
        for (int index = 0; text.length() >= 2 && index < IBAN_LENGTHS.length(); index += 4) {
            if (IBAN_LENGTHS.startsWith(text.substring(0, 2), index)) {
                return Integer.parseInt(IBAN_LENGTHS.substring(index + 2, index + 4));
            }
        }
        return 0;
    }

    /**
     * Whether the last digit of a card number checks the others (Luhn).
     *
     * @param digits the digits
     * @return true when it does
     */
    private static boolean checksAsCard(@NonNull String digits) {
        int sum = 0;
        for (int index = 0; index < digits.length(); index++) {
            int digit = digits.charAt(digits.length() - 1 - index) - '0';
            int twice = digit * 2;
            sum += index % 2 == 0 ? digit : twice > 9 ? twice - 9 : twice;
        }
        return sum % 10 == 0;
    }

    /** Whether the two check digits of an IBAN are right */
    private static boolean checksAsIban(@NonNull String text) {
        int rest = 0;
        String turned = text.substring(4) + text.substring(0, 4);
        for (int index = 0; index < turned.length(); index++) {
            int value = Character.digit(turned.charAt(index), 36);
            rest = (rest * (value > 9 ? 100 : 10) + value) % 97;
        }
        return rest == 1;
    }

    private static void add(@NonNull List<Found> found, int kind, int from, int to) {
        for (Found other : found) {
            if (to > other.from && from < other.to) {
                return;
            }
        }
        found.add(new Found(kind, from, to));
    }

    /** Moves to the next match that does not come right after what it can not */
    private static boolean findNext(@NonNull Matcher matcher, @NonNull Pattern after, @NonNull String text, int from) {
        int start = from;
        while (start <= text.length() && matcher.find(start)) {
            if (!after.matcher(text.substring(Math.max(matcher.start() - 2, 0), matcher.start())).find()) {
                return true;
            }
            start = matcher.start() + 1;
        }
        return false;
    }

    private static boolean isLetterOrDigit(char c) {
        return c >= '0' && c <= '9' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
    }

    /** The longest part of a match that is an IBAN, as it can run on into the words after it, or 0 */
    private static int ibanLength(@NonNull String text, int from, int to) {
        for (int end = to; end - from >= 15; end--) {
            if (!isLetterOrDigit(text.charAt(end - 1)) || end < text.length() && isLetterOrDigit(text.charAt(end))) {
                continue;
            }
            String plain = text.substring(from, end).replaceAll("[^A-Za-z0-9]", "");
            if (plain.length() >= 15 && plain.replaceAll("[^0-9]", "").length() >= 10 && checksAsIban(plain)) {
                return end - from;
            }
        }
        return 0;
    }

    private static void findIbans(@NonNull String text, @NonNull List<Found> found) {
        Matcher matcher = IBANS.matcher(text);
        int from = 0;
        while (findNext(matcher, IN_WORD, text, from)) {
            int length = ibanLength(text, matcher.start(), matcher.end());
            if (length > 0) {
                add(found, IBAN, matcher.start(), matcher.start() + length);
            }
            from = matcher.end();
        }
    }

    /** Finds the card numbers in a run of digits: each on its own, or in groups of which the first has four */
    private static void findCardsIn(@NonNull String text, int from, int to, @NonNull List<Found> found) {
        List<int[]> groups = new ArrayList<>();
        Matcher matcher = DIGITS.matcher(text).region(from, to);
        while (matcher.find()) {
            groups.add(new int[] { matcher.start(), matcher.end() });
        }
        for (int first = 0; first < groups.size(); first++) {
            int last = lastGroupOfCard(text, groups, first);
            if (last >= 0) {
                add(found, CARD, groups.get(first)[0], groups.get(last)[1]);
                first = last;
            }
        }
    }

    /** The last group of the longest card number that starts with a group, or -1 */
    private static int lastGroupOfCard(@NonNull String text, @NonNull List<int[]> groups, int first) {
        int[] start = groups.get(first);
        if (start[1] - start[0] < 4 || !CARD_START.matcher(text.substring(start[0], start[1])).find()) {
            return -1;
        }
        StringBuilder all = new StringBuilder();
        for (int index = first; index < groups.size() && all.length() < 19; index++) {
            int[] before = groups.get(Math.max(index - 1, 0));
            // in groups, only the last can be short
            if (index > first && (start[1] - start[0] > 6 || index > first + 1 && before[1] - before[0] < 4)) {
                break;
            }
            all.append(text, groups.get(index)[0], groups.get(index)[1]);
            if (all.length() >= 13 && all.length() <= 19 && checksAsCard(all.toString())) {
                // (what comes after it can check too)
                return index;
            }
        }
        return -1;
    }

    private static void findCards(@NonNull String text, @NonNull List<Found> found) {
        Matcher matcher = NUMBERS.matcher(text);
        while (matcher.find()) {
            findCardsIn(text, matcher.start(), matcher.end(), found);
        }
    }

    private static void findPhones(@NonNull String text, @NonNull List<Found> found) {
        for (Pattern pattern : PHONES) {
            Matcher matcher = pattern.matcher(text);
            int from = 0;
            while (findNext(matcher, IN_NUMBER, text, from)) {
                String number = matcher.group();
                int digits = number.replaceAll("[^0-9]", "").length();
                if (digits >= 8 && digits <= 15 && !GROUPED.matcher(number).matches() && !COUNTER.equals(number)) {
                    add(found, PHONE, matcher.start(), matcher.end());
                }
                from = matcher.end();
            }
        }
    }

    private static boolean canHoldAny(@NonNull String text) {
        for (int index = 0; index < text.length(); index++) {
            char c = text.charAt(index);
            if (c == '@' || c >= '0' && c <= '9' || c > 0x7F && (plain(c) == '@' || plain(c) >= '0' && plain(c) <= '9')) {
                return true;
            }
        }
        return false;
    }

    // Hiding

    /** Puts characters no text holds in place of what was found, as many as it had */
    private static void mark(@NonNull StringBuilder text, int kind, int from, int to, boolean goesOn) {
        for (int index = from; index < to; index++) {
            text.setCharAt(index, index == from && !goesOn ? (char) (FIRST + kind) : REST);
        }
    }

    @NonNull private static String marked(@NonNull String text) {
        if (!canHoldAny(text)) {
            return text;
        }
        Read read = asRead(text.replaceAll("[\\n\\r\\t\\f]", " "));
        String line = read.text;
        List<Found> found = new ArrayList<>();
        Matcher emails = EMAILS.matcher(line);
        while (line.indexOf('@') >= 0 && emails.find()) {
            add(found, EMAIL, emails.start(), emails.end());
        }
        findIbans(line, found);
        findCards(line, found);
        findTyped(line, found);
        findPhones(line, found);
        if (found.isEmpty()) {
            return text;
        }
        StringBuilder marked = new StringBuilder(text);
        for (Found part : found) {
            mark(marked, part.kind, read.from(part.from), read.to(part.to), false);
        }
        return marked.toString();
    }

    /** The marked text as it is recorded: each part found as its kind, once */
    @NonNull private static String labelled(@NonNull String marked) {
        StringBuilder text = new StringBuilder();
        for (int index = 0; index < marked.length(); index++) {
            char c = marked.charAt(index);
            if (c >= FIRST && c < FIRST + LABELS.length) {
                text.append(LABELS[c - FIRST]);
            } else if (c != REST) {
                text.append(c);
            }
        }
        return text.toString();
    }

    /**
     * Hides what is sensitive in a text that is on its own.
     *
     * @param text the text
     * @return the text with the kind of what was found in its place
     */
    @NonNull static String hideIn(@NonNull String text) {
        return labelled(marked(text));
    }

    /** A text that was cut to its longest, or by its view, without what can be the start of something sensitive */
    @NonNull private static String withoutCutEnd(@NonNull String text) {
        boolean byView = text.endsWith("…");
        if (!byView && text.length() < SessionReplayRecorder.MAX_TEXT - 1) {
            return text;
        }
        int limit = byView ? text.length() - 1 : text.length();
        int end = limit;
        int digits = 0;
        while (end > 0) {
            int start = end;
            while (start > 0 && !Character.isWhitespace(text.charAt(start - 1)) && !Character.isSpaceChar(text.charAt(start - 1))) {
                start--;
            }
            int inWord = text.substring(start, end).replaceAll("[^0-9]", "").length();
            boolean isCutWord = end == limit && !byView;
            if (start < end && inWord == 0 && !isCutWord) {
                break;
            }
            digits += inWord;
            end = start > 0 ? start - 1 : 0;
        }
        if (byView && digits < CUT_DIGITS) {
            return text;
        }
        return text.substring(0, end) + (byView ? "…" : "");
    }

    /**
     * A text of which only the start or the end shows: at most a third of it and ten characters, no digits, and nothing of
     * a short one. What was found in it is still marked.
     *
     * @param marked the text, with what is sensitive in it marked
     * @param fromEnd whether its end shows
     * @return the text as long as it was, with '*' for what is hidden
     */
    @NonNull private static String partOf(@NonNull String marked, boolean fromEnd) {
        int length = 0;
        for (int index = 0; index < marked.length(); index += Character.charCount(marked.codePointAt(index))) {
            length += isSpace(marked.codePointAt(index)) ? 0 : 1;
        }
        int shown = length < LEAST_PART_LENGTH ? 0 : Math.min(MOST_PART_SHOWN, length / 3);
        int from = fromEnd ? length - shown : 0;
        StringBuilder text = new StringBuilder();
        int at = 0;
        for (int index = 0; index < marked.length(); index += Character.charCount(marked.codePointAt(index))) {
            int c = marked.codePointAt(index);
            boolean isKept = isSpace(c) || c >= FIRST && c <= REST;
            if (isKept || at >= from && at < from + shown && !isNumber(c)) {
                text.appendCodePoint(c);
            } else {
                text.append(Character.charCount(c) > 1 ? "**" : "*");
            }
            at += isSpace(c) ? 0 : 1;
        }
        return text.toString();
    }

    private static boolean isSpace(int c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    private static boolean isNumber(int c) {
        int type = Character.getType(c);
        return type == Character.DECIMAL_DIGIT_NUMBER || type == Character.LETTER_NUMBER || type == Character.OTHER_NUMBER;
    }

    /** A text that is on its own, of which only the start or the end shows, with what is sensitive in it as its kind */
    @NonNull static String partIn(@NonNull String text, boolean fromEnd) {
        return labelled(partOf(marked(text), fromEnd));
    }

    /** Whether a node shows a text that is not hidden already */
    private static boolean isOpenText(@NonNull List<Object> node) {
        return node.get(SessionReplayRecorder.NODE_TEXT) instanceof String && ((Integer) node.get(SessionReplayRecorder.NODE_FLAGS) & SessionReplayRecorder.FLAG_MASKED) == 0;
    }

    /** Forgets what the fields of the screen before held */
    void begin() {
        typed.clear();
    }

    /**
     * Notes what a field holds, when it is or can become something sensitive: an app often shows it a second time, on a
     * drawing of a card or in "We will write to ...", also while it is typed. It is compared here and never leaves.
     *
     * @param value what is typed, not of a secret field
     * @param hint what the field is for: "email", "phone", "card", or an empty string
     */
    void noteTyped(@NonNull CharSequence value, @NonNull String hint) {
        String read = asRead(value.subSequence(0, Math.min(value.length(), LONGEST_TYPED)).toString()).text;
        String text = NOT_TYPED.matcher(read).replaceAll("").toLowerCase(Locale.ROOT);
        int digits = digitCount(text);
        boolean isNumber = digits >= LEAST_TYPED_DIGITS && NUMBER_ONLY.matcher(text).matches();
        int kind = -1;
        if ("email".equals(hint) || text.indexOf('@') > 0) {
            kind = EMAIL;
        } else if ("card".equals(hint) || isNumber && !"phone".equals(hint) && CARD_START.matcher(text).find()) {
            kind = CARD;
        } else if ("phone".equals(hint) || isNumber) {
            kind = PHONE;
        } else if (digits >= LEAST_TYPED_DIGITS && ibanLengthOf(text.toUpperCase(Locale.ROOT)) > 0 && digitCount(text.substring(2, 4)) == 2) {
            kind = IBAN;
        }
        // the first few characters say nothing yet, and are in many texts
        if (kind >= 0 && text.length() >= (kind == EMAIL ? LEAST_TYPED_EMAIL : LEAST_TYPED_DIGITS)) {
            typed.add(new Typed(kind, text));
        }
    }

    /** Marks what is a copy of what was typed in a text: whole, or as one of its parts ("1111") */
    private void markTyped(@NonNull StringBuilder text) {
        Read read = asRead(text.toString());
        StringBuilder plain = new StringBuilder();
        int[] at = new int[read.text.length()];
        for (int index = 0; index < read.text.length(); index++) {
            char c = read.text.charAt(index);
            if (Character.isLetterOrDigit(c) || c == '@' || c == '.' || c == '_' || c == '+') {
                at[plain.length()] = read.from(index);
                plain.append(Character.toLowerCase(c));
            }
        }
        String all = plain.toString();
        for (Typed one : typed) {
            if (one.kind != EMAIL && all.length() >= 4 && digitCount(all) == all.length() && one.text.contains(all)) {
                mark(text, one.kind, at[0], at[all.length() - 1] + 1, false);
                return;
            }
            for (int from = all.indexOf(one.text); from >= 0; from = all.indexOf(one.text, from + one.text.length())) {
                int start = at[from];
                int end = at[from + one.text.length() - 1] + 1;
                boolean isPart = start > 0 && Character.isLetterOrDigit(text.charAt(start - 1)) || end < text.length() && Character.isLetterOrDigit(text.charAt(end));
                if (!isPart) {
                    mark(text, one.kind, start, end, false);
                }
            }
        }
    }

    /**
     * Hides what is sensitive in the texts of a screen, also a number in several texts, as a card number in four boxes.
     *
     * Of a text of which only a part may show, the rest is hidden too.
     *
     * @param scene the nodes of the screen; one whose text changes is replaced, as its reader can keep it
     * @param showsEnd whether the part that shows is the end
     */
    void hideInScene(@NonNull List<List<Object>> scene, boolean showsEnd) {
        Map<String, String> read = new HashMap<>();
        List<List<Object>> nodes = new ArrayList<>();
        List<Integer> places = new ArrayList<>();
        List<StringBuilder> texts = new ArrayList<>();
        for (int place = 0; place < scene.size(); place++) {
            List<Object> node = scene.get(place);
            if (!isOpenText(node)) {
                continue;
            }
            String text = (String) node.get(SessionReplayRecorder.NODE_TEXT);
            String marked = known.get(text);
            if (marked == null) {
                marked = withoutCutEnd(marked(text));
            }
            read.put(text, marked);
            nodes.add(node);
            places.add(place);
            texts.add(new StringBuilder(marked));
        }
        known = read;
        for (StringBuilder text : typed.isEmpty() ? Collections.<StringBuilder>emptyList() : texts) {
            markTyped(text);
        }
        hideAcross(scene, nodes, texts);
        for (int index = 0; index < nodes.size(); index++) {
            scene.set(places.get(index), shown(nodes.get(index), texts.get(index).toString(), showsEnd));
        }
    }

    /** The node with its text as it is recorded, and with a flag when a kind stands in it */
    @NonNull private static List<Object> shown(@NonNull List<Object> read, @NonNull String marked, boolean showsEnd) {
        boolean showsPart = ((Integer) read.get(SessionReplayRecorder.NODE_FLAGS) & SessionReplayRecorder.FLAG_PART) != 0;
        String text = labelled(showsPart ? partOf(marked, showsEnd) : marked);
        if (text.equals(read.get(SessionReplayRecorder.NODE_TEXT))) {
            return read;
        }
        List<Object> node = new ArrayList<>(read);
        node.set(SessionReplayRecorder.NODE_TEXT, text.isEmpty() ? null : text);
        for (int kind = 0; kind < LABELS.length; kind++) {
            if (marked.indexOf(FIRST + kind) >= 0) {
                node.set(SessionReplayRecorder.NODE_FLAGS, (Integer) node.get(SessionReplayRecorder.NODE_FLAGS) | SessionReplayRecorder.FLAG_SENSITIVE);
            }
        }
        return node;
    }

    /** Finds the card numbers and IBANs that go on over several texts */
    private static void hideAcross(@NonNull List<List<Object>> scene, @NonNull List<List<Object>> nodes, @NonNull List<StringBuilder> texts) {
        StringBuilder joined = new StringBuilder();
        int[] starts = new int[texts.size()];
        for (int index = 0; index < starts.length; index++) {
            starts[index] = joined.length();
            joined.append(texts.get(index).toString().replaceAll("[\\n\\r\\t\\f]", " ")).append(NEXT_NODE);
        }
        Map<Integer, List<Object>> nodesById = new HashMap<>();
        for (List<Object> node : scene) {
            nodesById.put((Integer) node.get(SessionReplayRecorder.NODE_ID), node);
        }
        Read all = asRead(joined.toString());
        List<Found> found = new ArrayList<>();
        findIbans(all.text, found);
        findCards(all.text, found);
        for (Found read : found) {
            Found part = new Found(read.kind, all.from(read.from), all.to(read.to));
            int first = 0;
            while (first + 1 < starts.length && starts[first + 1] <= part.from) {
                first++;
            }
            int last = first;
            while (last + 1 < starts.length && starts[last + 1] < part.to) {
                last++;
            }
            // the parts are texts of their own, with nothing else in them
            boolean isWhole = part.from == starts[first] && part.to == starts[last] + texts.get(last).length();
            if (last == first || !isWhole || !areOneNumber(nodesById, nodes.subList(first, last + 1))) {
                continue;
            }
            for (int index = first; index <= last; index++) {
                StringBuilder text = texts.get(index);
                mark(text, part.kind, Math.max(part.from - starts[index], 0), Math.min(part.to - starts[index], text.length()), index > first);
            }
        }
    }

    /**
     * Whether texts stand beside each other as the parts of one number do, not as the cells of a table. The view around
     * them does not tell: one that shows nothing itself is no node.
     */
    private static boolean areOneNumber(@NonNull Map<Integer, List<Object>> nodesById, @NonNull List<List<Object>> nodes) {
        int[] before = null;
        for (List<Object> node : nodes) {
            int[] box = boxOf(nodesById, node);
            if (before != null) {
                int height = Math.max(before[3], box[3]);
                int gap = Math.max(box[0] - before[0] - before[2], before[0] - box[0] - box[2]);
                boolean isBeside = Math.abs(2 * before[1] + before[3] - 2 * box[1] - box[3]) <= height && gap <= height * MOST_GAP;
                if (!isBeside) {
                    return false;
                }
            }
            before = box;
        }
        return true;
    }

    /** Where a node is on the screen, but for how far it is scrolled: left, top, width and height */
    @NonNull private static int[] boxOf(@NonNull Map<Integer, List<Object>> nodesById, @NonNull List<Object> node) {
        int left = 0;
        int top = 0;
        for (List<Object> current = node; current != null; current = nodesById.get((Integer) current.get(SessionReplayRecorder.NODE_PARENT))) {
            left += (Integer) current.get(SessionReplayRecorder.NODE_LEFT);
            top += (Integer) current.get(SessionReplayRecorder.NODE_LEFT + 1);
        }
        return new int[] { left, top, (Integer) node.get(SessionReplayRecorder.NODE_LEFT + 2), (Integer) node.get(SessionReplayRecorder.NODE_LEFT + 3) };
    }
}

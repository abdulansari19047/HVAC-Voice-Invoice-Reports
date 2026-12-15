package com.hvacvoice.reports;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * On-device, rule-based HVAC voice-note parser (no backend, no AI service).
 *
 * Design rules learned from the reference apps:
 *  - HVAC vocabulary is recognised as HVAC terms ("service call" must never
 *    become a "condenser coil" bill item like it did in JobVoice).
 *  - The spoken customer name becomes the client.
 *  - Unpriced findings (checked refrigerant, readings, recommendations) go
 *    to the service-report notes and NEVER block the total or the PDF.
 *  - A spoken total that disagrees with the item sum is flagged, not hidden.
 *
 * Pure Java with no Android imports so the exact shipped code can be
 * compiled and unit-tested on a desktop JVM (see tests/ParserTest.java).
 */
public final class HvacParser {

    private HvacParser() {
    }

    public static final String SAMPLE_TRANSCRIPT =
            "Customer is Mrs. Johnson. Her air conditioner was not cooling. "
                    + "I checked the outdoor unit and found a bad capacitor. "
                    + "I replaced the capacitor, cleaned the condenser coil, "
                    + "and checked the refrigerant level, which was normal. "
                    + "Service call is 89 dollars, capacitor is 145 dollars, "
                    + "coil cleaning is 75 dollars, and labor is 120 dollars. "
                    + "Total before tax is 429 dollars. Payment is due on completion.";

    public static final class Item {
        public String name;
        public double price;
        public boolean fromRates;
        int order;

        public Item(String name, double price, boolean fromRates) {
            this.name = name;
            this.price = price;
            this.fromRates = fromRates;
        }
    }

    public static final class Result {
        public String customer = "";
        public String problem = "";
        public String workSummary = "";
        public String reportNotes = "";
        public String paymentTerms = "";
        public double spokenTotal = -1;
        public final List<Item> items = new ArrayList<Item>();
        public String transcript = "";

        public double itemsTotal() {
            double sum = 0;
            for (Item item : items) {
                sum += item.price;
            }
            return sum;
        }

        /** True when a spoken total exists and disagrees with the item sum. */
        public boolean totalMismatch() {
            return spokenTotal >= 0 && Math.abs(spokenTotal - itemsTotal()) > 0.51;
        }
    }

    /** One catalog entry: canonical item name plus spoken synonyms. */
    private static final class CatalogEntry {
        final String name;
        final String[] synonyms;

        CatalogEntry(String name, String... synonyms) {
            this.name = name;
            this.synonyms = synonyms;
        }
    }

    // Most specific phrases first so "condenser coil cleaning" wins over
    // any shorter phrase that also appears in the same window.
    private static final CatalogEntry[] CATALOG = new CatalogEntry[]{
            new CatalogEntry("Service call", "service call", "diagnostic fee", "diagnostics",
                    "diagnostic",
                    "trip charge", "call out fee", "callout fee", "call-out fee"),
            new CatalogEntry("Capacitor replacement", "capacitor"),
            new CatalogEntry("Condenser coil replacement", "condenser coil replacement",
                    "replaced the condenser coil", "new condenser coil"),
            new CatalogEntry("Evaporator coil replacement", "evaporator coil", "evap coil"),
            new CatalogEntry("Condenser coil cleaning", "condenser coil cleaning",
                    "coil cleaning", "cleaned the condenser coil", "clean the condenser coil",
                    "cleaned the coil", "clean the coil", "coil"),
            new CatalogEntry("Evaporator coil cleaning", "evaporator coil cleaning",
                    "evap coil cleaning", "cleaned the evaporator coil"),
            new CatalogEntry("Refrigerant recharge", "refrigerant recharge",
                    "recharged the refrigerant", "recharge refrigerant", "added refrigerant",
                    "refrigerant top up", "refrigerant top-up", "freon recharge", "added freon"),
            new CatalogEntry("Filter replacement", "filter replacement", "changed the filter",
                    "change the filter", "new filter", "filter"),
            new CatalogEntry("Thermostat replacement", "thermostat"),
            new CatalogEntry("Contactor replacement", "contactor"),
            new CatalogEntry("Condenser fan motor replacement", "condenser fan motor", "fan motor"),
            new CatalogEntry("Blower motor replacement", "blower motor"),
            new CatalogEntry("Igniter replacement", "igniter", "ignitor"),
            new CatalogEntry("Flame sensor cleaning", "flame sensor"),
            new CatalogEntry("Drain cleaning", "drain cleaning", "cleaned the drain",
                    "clean the drain", "condensate drain cleaning", "condensation drain",
                    "cleared the drain"),
            new CatalogEntry("Tune-up / maintenance", "tune-up", "tune up", "maintenance visit",
                    "seasonal maintenance", "maintenance"),
            new CatalogEntry("Compressor replacement", "compressor"),
            new CatalogEntry("Control board replacement", "control board", "circuit board"),
            new CatalogEntry("Transformer replacement", "transformer"),
            new CatalogEntry("Hard start kit", "hard start kit"),
            new CatalogEntry("Surge protector", "surge protector"),
            new CatalogEntry("Condensate pump replacement", "condensate pump"),
            new CatalogEntry("Float switch replacement", "float switch"),
            new CatalogEntry("Pressure switch replacement", "pressure switch"),
            new CatalogEntry("Defrost board replacement", "defrost board"),
            new CatalogEntry("Reversing valve replacement", "reversing valve"),
            new CatalogEntry("Expansion valve replacement", "expansion valve", "txv"),
            new CatalogEntry("Duct cleaning", "duct cleaning", "cleaned the ducts"),
            new CatalogEntry("Disconnect replacement", "disconnect"),
            new CatalogEntry("Breaker replacement", "breaker"),
            new CatalogEntry("Labor", "labor", "labour"),
    };

    private static final String[] PROBLEM_PHRASES = new String[]{
            "not cooling", "no cooling", "not heating", "no heat", "won't start",
            "wont start", "will not start", "freezing up", "frozen", "ice on",
            "leaking", "water leak", "strange noise", "loud noise", "making noise",
            "short cycling", "keeps shutting off", "blank thermostat", "burning smell",
            "high electric bill", "weak airflow", "no airflow", "warm air",
            "cold air", "not working", "stopped working", "no power"
    };

    private static final String[] ACTION_VERBS = new String[]{
            "replaced", "replace", "changed", "change", "installed", "install",
            "cleaned", "clean", "repaired", "repair", "added", "add", "fixed",
            "swapped", "put in", "cleared", "recharged"
    };

    /**
     * Fix the speech recognizer's classic HVAC mishearings before parsing,
     * so a sound-alike guess still becomes the right bill item. Only
     * phrases that are wrong in an HVAC note are rewritten; customer
     * names and prices are never touched.
     */
    public static String correctTranscript(String text) {
        if (text == null) {
            return "";
        }
        String out = text;
        String[][] fixes = new String[][]{
                // Titles spoken in full: "misses Johnson" -> "Mrs. Johnson"
                {"\\bmisses\\s+", "Mrs. "},
                {"\\bmister\\s+", "Mr. "},
                // Capacitor sound-alikes
                {"\\bcap\\s*a\\s*sitter\\b", "capacitor"},
                {"\\bcapaciter\\b", "capacitor"},
                {"\\bcapassitor\\b", "capacitor"},
                {"\\bcapicitor\\b", "capacitor"},
                {"\\bcapacitors\\b", "capacitor"},
                // Service call sound-alikes (JobVoice heard "coil is $89")
                {"\\bservice\\s+coal\\b", "service call"},
                {"\\bservice\\s+cawl\\b", "service call"},
                // Coil sound-alikes, only where coil is clearly meant
                {"\\bcondenser\\s+coal\\b", "condenser coil"},
                {"\\bevaporator\\s+coal\\b", "evaporator coil"},
                {"\\bcoal\\s+cleaning\\b", "coil cleaning"},
                {"\\bcall\\s+cleaning\\b", "coil cleaning"},
                {"\\bcondensor\\b", "condenser"},
                {"\\bcondencer\\b", "condenser"},
                // Refrigerant / freon sound-alikes
                {"\\brefrigerator\\s+gas\\b", "refrigerant"},
                {"\\brefrigerent\\b", "refrigerant"},
                {"\\brefridgerant\\b", "refrigerant"},
                {"\\bfree\\s*on\\b", "freon"},
                {"\\bfreeon\\b", "freon"},
                // Thermostat / igniter / flame sensor / contactor / compressor
                {"\\bthermo\\s+stat\\b", "thermostat"},
                {"\\bthermostate\\b", "thermostat"},
                {"\\bflame\\s+censor\\b", "flame sensor"},
                {"\\bcontacter\\b", "contactor"},
                {"\\bcompresser\\b", "compressor"},
                {"\\bfurness\\b", "furnace"},
                // Duct cleaning is not duck cleaning
                {"\\bduck\\s+cleaning\\b", "duct cleaning"},
                {"\\bcleaned\\s+the\\s+ducks\\b", "cleaned the ducts"},
                // Payment wording
                {"\\bdo\\s+on\\s+completion\\b", "due on completion"},
                {"\\bdue\\s+on\\s+complete\\b", "due on completion"},
        };
        for (String[] fix : fixes) {
            out = out.replaceAll("(?i)" + fix[0], fix[1]);
        }
        return out;
    }

    public static Result parse(String transcript, Map<String, Double> rates) {
        Result result = new Result();
        if (transcript == null) {
            transcript = "";
        }
        result.transcript = correctTranscript(transcript).trim();
        if (rates == null) {
            rates = new HashMap<String, Double>();
        }
        String lower = result.transcript.toLowerCase(Locale.US);

        result.customer = extractCustomer(result.transcript);
        List<String> sentences = splitSentences(result.transcript);
        result.problem = extractProblem(sentences);
        result.workSummary = extractWork(sentences);
        result.reportNotes = extractReportNotes(sentences);
        result.paymentTerms = extractPaymentTerms(lower);

        // ---- Priced items -------------------------------------------------
        Map<String, Item> byName = new LinkedHashMap<String, Item>();
        List<PriceMention> prices = findPrices(result.transcript);
        for (PriceMention mention : prices) {
            String before = window(lower, mention.start - 80, mention.start);
            String clauseBefore = lastClause(before);
            if (clauseBefore.contains("total")) {
                result.spokenTotal = mention.value;
                continue;
            }
            if (clauseBefore.contains("deposit")) {
                if (result.paymentTerms.isEmpty()) {
                    result.paymentTerms = "Deposit $" + trimMoney(mention.value);
                }
                continue;
            }
            String canonical = matchCatalog(before, true);
            if (canonical == null) {
                String after = window(lower, mention.end, mention.end + 45);
                if (after.trim().startsWith("for")) {
                    canonical = matchCatalog(after, false);
                }
            }
            if (canonical == null) {
                canonical = genericItemName(clauseBefore);
            }
            if (canonical == null || canonical.isEmpty()) {
                continue;
            }
            Item item = new Item(canonical, mention.value, false);
            item.order = mention.start;
            // A repeated item keeps the last spoken price (spoken corrections
            // like "labor is 121, 120" end with the intended number).
            byName.put(canonical, item);
        }

        // ---- Unpriced work found in the note ------------------------------
        // Fill from My Rates and mark it; never block the bill. A priced
        // tune-up already includes cleaning/checks, so don't double-add them.
        boolean hasTuneUp = byName.containsKey("Tune-up / maintenance");
        for (CatalogEntry entry : CATALOG) {
            if (byName.containsKey(entry.name)) {
                continue;
            }
            if (hasTuneUp && (entry.name.contains("cleaning")
                    || entry.name.equals("Filter replacement"))) {
                continue;
            }
            int pos = unpricedWorkPosition(lower, entry);
            if (pos < 0) {
                continue;
            }
            Double rate = rates.get(entry.name);
            double price = rate == null ? 0 : rate.doubleValue();
            Item item = new Item(entry.name, price, true);
            item.order = 100000 + pos; // unpriced items list after priced ones
            byName.put(entry.name, item);
        }

        result.items.addAll(byName.values());
        Collections.sort(result.items, new Comparator<Item>() {
            @Override
            public int compare(Item a, Item b) {
                return a.order - b.order;
            }
        });
        return result;
    }

    // ------------------------------------------------------------------ names

    private static String extractCustomer(String text) {
        Pattern[] patterns = new Pattern[]{
                Pattern.compile("(?i)customer(?:\\s+name)?\\s+is\\s+"
                        + "(mrs?\\.?|ms\\.?|miss|dr\\.?)?\\s*([A-Za-z][a-z]+)"),
                Pattern.compile("(?i)(?:for|at)\\s+(mrs?\\.?|ms\\.?|miss|dr\\.?)\\s+([A-Za-z][a-z]+)"),
                Pattern.compile("(?i)\\b(mrs?\\.?|ms\\.?|miss|dr\\.?)\\s+([A-Z][a-z]+)\\b")
        };
        for (Pattern pattern : patterns) {
            Matcher matcher = pattern.matcher(text);
            if (matcher.find()) {
                String title = matcher.group(1);
                String name = capitalize(matcher.group(2));
                if (title == null || title.trim().isEmpty()) {
                    return name;
                }
                return normalizeTitle(title) + " " + name;
            }
        }
        return "";
    }

    private static String normalizeTitle(String title) {
        String t = title.toLowerCase(Locale.US).replace(".", "");
        if (t.equals("mrs")) {
            return "Mrs.";
        }
        if (t.equals("mr")) {
            return "Mr.";
        }
        if (t.equals("ms")) {
            return "Ms.";
        }
        if (t.equals("dr")) {
            return "Dr.";
        }
        return capitalize(t);
    }

    // -------------------------------------------------------------- sentences

    private static List<String> splitSentences(String text) {
        List<String> out = new ArrayList<String>();
        for (String part : text.split("(?<=[.!?])\\s+")) {
            String s = part.trim();
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return out;
    }

    private static boolean isPriceSentence(String lowerSentence) {
        return lowerSentence.contains("dollar") || lowerSentence.contains("$");
    }

    private static String extractProblem(List<String> sentences) {
        for (String sentence : sentences) {
            String lower = sentence.toLowerCase(Locale.US);
            if (isPriceSentence(lower) || lower.startsWith("customer")) {
                continue;
            }
            for (String phrase : PROBLEM_PHRASES) {
                if (lower.contains(phrase)) {
                    return capitalize(sentence.replaceAll("[.!?]+$", ""));
                }
            }
        }
        return "";
    }

    private static String extractWork(List<String> sentences) {
        List<String> kept = new ArrayList<String>();
        for (String sentence : sentences) {
            String lower = sentence.toLowerCase(Locale.US);
            if (isPriceSentence(lower) || lower.startsWith("customer")
                    || lower.startsWith("payment") || lower.startsWith("total")) {
                continue;
            }
            if (containsAny(lower, ACTION_VERBS) || lower.contains("found")) {
                kept.add(capitalize(sentence.replaceAll("[.!?]+$", "")));
            }
        }
        return join(kept, ". ") + (kept.isEmpty() ? "" : ".");
    }

    private static String extractReportNotes(List<String> sentences) {
        List<String> kept = new ArrayList<String>();
        String[] markers = new String[]{"normal", "checked", "inspected", "tested",
                "reading", "pressure", "temperature", "recommend", "model", "serial",
                "filter size", "refrigerant level", "looks good", "in good shape"};
        for (String sentence : sentences) {
            String lower = sentence.toLowerCase(Locale.US);
            if (isPriceSentence(lower) || lower.startsWith("customer")
                    || lower.startsWith("payment") || lower.startsWith("total")) {
                continue;
            }
            if (!containsAny(lower, markers)) {
                continue;
            }
            // Keep only the checking clause of a long sentence, e.g.
            // "replaced the capacitor, cleaned the coil, and checked the
            // refrigerant level, which was normal" -> the checked clause.
            String clause = checkingClause(sentence);
            if (!clause.isEmpty() && !kept.contains(clause)) {
                kept.add(clause);
            }
        }
        return join(kept, ". ") + (kept.isEmpty() ? "" : ".");
    }

    private static String checkingClause(String sentence) {
        String clean = sentence.replaceAll("[.!?]+$", "");
        String lower = clean.toLowerCase(Locale.US);
        int checkedAt = lower.indexOf("checked");
        if (checkedAt < 0) {
            checkedAt = lower.indexOf("inspected");
        }
        if (checkedAt < 0) {
            checkedAt = lower.indexOf("tested");
        }
        if (checkedAt > 0) {
            String tail = clean.substring(checkedAt).trim();
            return capitalize(tail);
        }
        return capitalize(clean);
    }

    private static String extractPaymentTerms(String lower) {
        if (lower.contains("due on completion")) {
            return "Due on completion";
        }
        if (lower.contains("due on receipt")) {
            return "Due on receipt";
        }
        Matcher net = Pattern.compile("net\\s*(\\d{1,2})").matcher(lower);
        if (net.find()) {
            return "Net " + net.group(1);
        }
        return "";
    }

    // ----------------------------------------------------------------- prices

    private static final class PriceMention {
        final double value;
        final int start;
        final int end;

        PriceMention(double value, int start, int end) {
            this.value = value;
            this.start = start;
            this.end = end;
        }
    }

    private static List<PriceMention> findPrices(String text) {
        List<PriceMention> out = new ArrayList<PriceMention>();
        Pattern dollarSign = Pattern.compile(
                "\\$\\s*(\\d{1,3}(?:,\\d{3})*(?:\\.\\d{1,2})?|\\d+(?:\\.\\d{1,2})?)");
        Matcher m1 = dollarSign.matcher(text);
        while (m1.find()) {
            out.add(new PriceMention(parseNumber(m1.group(1)), m1.start(), m1.end()));
        }
        Pattern digitsDollars = Pattern.compile(
                "(?<!\\$)\\b(\\d+(?:\\.\\d{1,2})?)\\s*(?:dollars?|bucks)\\b",
                Pattern.CASE_INSENSITIVE);
        Matcher m2 = digitsDollars.matcher(text);
        while (m2.find()) {
            out.add(new PriceMention(parseNumber(m2.group(1)), m2.start(), m2.end()));
        }
        out.addAll(findWordPrices(text));

        Collections.sort(out, new Comparator<PriceMention>() {
            @Override
            public int compare(PriceMention a, PriceMention b) {
                return a.start - b.start;
            }
        });
        // Drop overlaps (e.g. "$89 dollars" matched twice).
        List<PriceMention> deduped = new ArrayList<PriceMention>();
        int lastEnd = -1;
        for (PriceMention mention : out) {
            if (mention.start >= lastEnd) {
                deduped.add(mention);
                lastEnd = mention.end;
            }
        }
        return deduped;
    }

    private static double parseNumber(String raw) {
        try {
            return Double.parseDouble(raw.replace(",", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static final Map<String, Integer> NUMBER_WORDS = new HashMap<String, Integer>();

    static {
        String[] ones = {"zero", "one", "two", "three", "four", "five", "six", "seven",
                "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen",
                "fifteen", "sixteen", "seventeen", "eighteen", "nineteen"};
        for (int i = 0; i < ones.length; i++) {
            NUMBER_WORDS.put(ones[i], i);
        }
        String[] tens = {"twenty", "thirty", "forty", "fifty", "sixty", "seventy",
                "eighty", "ninety"};
        for (int i = 0; i < tens.length; i++) {
            NUMBER_WORDS.put(tens[i], (i + 2) * 10);
        }
    }

    /** Finds "eighty nine dollars" / "one hundred forty five dollars". */
    private static List<PriceMention> findWordPrices(String text) {
        List<PriceMention> out = new ArrayList<PriceMention>();
        Pattern tokenPattern = Pattern.compile("[A-Za-z]+(?:-[A-Za-z]+)?");
        List<String> tokens = new ArrayList<String>();
        List<Integer> starts = new ArrayList<Integer>();
        List<Integer> ends = new ArrayList<Integer>();
        Matcher matcher = tokenPattern.matcher(text);
        while (matcher.find()) {
            tokens.add(matcher.group().toLowerCase(Locale.US));
            starts.add(matcher.start());
            ends.add(matcher.end());
        }
        for (int i = 0; i < tokens.size(); i++) {
            if (!tokens.get(i).equals("dollars") && !tokens.get(i).equals("dollar")
                    && !tokens.get(i).equals("bucks")) {
                continue;
            }
            // Walk backwards collecting number words (hyphenated split too).
            List<String> words = new ArrayList<String>();
            int firstToken = i;
            for (int j = i - 1; j >= 0 && i - j <= 7; j--) {
                String token = tokens.get(j);
                String[] parts = token.split("-");
                boolean allNumber = true;
                for (String part : parts) {
                    if (!NUMBER_WORDS.containsKey(part) && !part.equals("hundred")
                            && !part.equals("thousand") && !part.equals("and")) {
                        allNumber = false;
                    }
                }
                if (!allNumber) {
                    break;
                }
                for (int k = parts.length - 1; k >= 0; k--) {
                    words.add(0, parts[k]);
                }
                firstToken = j;
            }
            if (words.isEmpty()) {
                continue;
            }
            double value = wordsToNumber(words);
            if (value > 0) {
                out.add(new PriceMention(value, starts.get(firstToken), ends.get(i)));
            }
        }
        return out;
    }

    private static double wordsToNumber(List<String> words) {
        double total = 0;
        double current = 0;
        for (String word : words) {
            if (word.equals("and")) {
                continue;
            }
            if (word.equals("hundred")) {
                current = (current == 0 ? 1 : current) * 100;
            } else if (word.equals("thousand")) {
                total += (current == 0 ? 1 : current) * 1000;
                current = 0;
            } else {
                Integer value = NUMBER_WORDS.get(word);
                if (value != null) {
                    current += value.intValue();
                }
            }
        }
        return total + current;
    }

    // ---------------------------------------------------------------- matching

    /**
     * Finds the catalog item whose synonym ends closest to the price.
     * When {@code nearestEnd} is false (price before item), the synonym
     * starting closest to the price wins instead.
     */
    private static String matchCatalog(String windowLower, boolean nearestEnd) {
        String best = null;
        int bestScore = -1;
        for (CatalogEntry entry : CATALOG) {
            for (String synonym : entry.synonyms) {
                int at = windowLower.lastIndexOf(synonym);
                if (at < 0) {
                    continue;
                }
                int score = nearestEnd ? at + synonym.length() : windowLower.length() - at;
                if (score > bestScore) {
                    bestScore = score;
                    best = entry.name;
                }
            }
        }
        return best;
    }

    /**
     * Position of an unpriced catalog mention that describes work actually
     * done (action verb in the same sentence), or -1. Pure checks
     * ("checked the filter") are report notes, not bill items.
     */
    private static int unpricedWorkPosition(String lower, CatalogEntry entry) {
        for (String synonym : entry.synonyms) {
            int at = lower.indexOf(synonym);
            while (at >= 0) {
                int sentenceStart = Math.max(lower.lastIndexOf('.', at),
                        lower.lastIndexOf('!', at)) + 1;
                int sentenceEnd = lower.indexOf('.', at);
                if (sentenceEnd < 0) {
                    sentenceEnd = lower.length();
                }
                String sentence = lower.substring(sentenceStart, sentenceEnd);
                boolean priced = sentence.contains("dollar") || sentence.contains("$");
                // "Cleaned the condenser coil" is cleaning, not a replacement.
                boolean cleanOnly = entry.name.contains("replacement")
                        && sentence.contains("clean")
                        && !sentence.contains("replac") && !sentence.contains("changed")
                        && !sentence.contains("installed") && !sentence.contains("swapped");
                if (!priced && !cleanOnly && containsAny(sentence, ACTION_VERBS)) {
                    return at;
                }
                at = lower.indexOf(synonym, at + synonym.length());
            }
        }
        return -1;
    }

    /** Fallback name for a priced thing outside the catalog. */
    private static String genericItemName(String clauseBeforeLower) {
        String clause = clauseBeforeLower
                .replaceAll("(?i)\\b(is|was|are|were|for|the|a|an|and|it|that|this|cost|costs)\\b", " ")
                .replaceAll("[^a-z ]", " ")
                .replaceAll("\\s+", " ")
                .trim();
        if (clause.isEmpty()) {
            return null;
        }
        String[] words = clause.split(" ");
        int from = Math.max(0, words.length - 4);
        StringBuilder name = new StringBuilder();
        for (int i = from; i < words.length; i++) {
            if (name.length() > 0) {
                name.append(' ');
            }
            name.append(words[i]);
        }
        return capitalize(name.toString());
    }

    // ------------------------------------------------------------------ utils

    private static String window(String text, int from, int to) {
        int start = Math.max(0, Math.min(from, text.length()));
        int end = Math.max(start, Math.min(to, text.length()));
        return text.substring(start, end);
    }

    private static String lastClause(String before) {
        int cut = Math.max(before.lastIndexOf(','), before.lastIndexOf('.'));
        cut = Math.max(cut, before.lastIndexOf(';'));
        return cut >= 0 ? before.substring(cut + 1) : before;
    }

    private static boolean containsAny(String text, String[] phrases) {
        for (String phrase : phrases) {
            if (text.contains(phrase)) {
                return true;
            }
        }
        return false;
    }

    private static String capitalize(String text) {
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return trimmed;
        }
        return Character.toUpperCase(trimmed.charAt(0)) + trimmed.substring(1);
    }

    private static String join(List<String> parts, String separator) {
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            if (out.length() > 0) {
                out.append(separator);
            }
            out.append(part);
        }
        return out.toString();
    }

    private static String trimMoney(double value) {
        if (value == Math.floor(value)) {
            return String.valueOf((long) value);
        }
        return String.format(Locale.US, "%.2f", value);
    }
}

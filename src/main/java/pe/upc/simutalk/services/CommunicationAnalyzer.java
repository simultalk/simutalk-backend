package pe.upc.simutalk.services;

import pe.upc.simutalk.dtos.CommunicationAnalysis;
import pe.upc.simutalk.dtos.CommunicationAnalysis.AnswerCommunication;
import pe.upc.simutalk.dtos.CommunicationAnalysis.FillerWordCount;
import pe.upc.simutalk.entities.Answer;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.ToIntFunction;
import java.util.regex.Pattern;

/**
 * Pure rules of the communication analysis of an interview (Spanish and English). Deterministic and explainable:
 * every flag points to the literal sentence that triggered it, and the patterns avoid common false positives
 * (for instance, "este" counts as a filler in "este, …" or "este pero…" but not in "este proyecto").
 * Matching runs on the lower-cased text without accents.
 *
 * <p>Dictated answers arrive without commas and the browser's speech recognition drops sounds such as "eh" or
 * "mmm", so most rules also recognise a filler by the word that follows it or by its position at the start or
 * end of a sentence, not only by a written pause.
 */
public final class CommunicationAnalyzer {

    public static final int SHORT_ANSWER_WORDS = 25;
    public static final int LONG_ANSWER_WORDS = 250;
    static final int EVIDENCE_MAX_LENGTH = 200;

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+(?:['’-][\\p{L}\\p{N}]+)*");
    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[.!?…])\\s+|\\n+");

    /** Start of the answer or of a sentence (after . ! ? ¿ ¡ ; : … or a line break), without consuming it. */
    private static final String START = "(?:^\\s*|(?<=[.!?¿¡;:…\\n])\\s*)";
    /** Right after the word: a written pause (comma or ellipsis). */
    private static final String PAUSE = "\\s*(?:,|\\.{2,}|…)";
    /** Right after the word: the end of a sentence or of the answer. */
    private static final String END = "(?=\\s*(?:[,.!?…]|$))";
    /** Words that, right after "este", show it is a filler and not a demonstrative ("este proyecto"). */
    private static final String AFTER_ESTE = "(?:pero|y|o|que|en|bueno|pues|entonces|o\\s?sea|como|cuando|porque|yo"
            + "|nosotros|digamos|eh+|em+|m{2,}|ya|igual|nada|tambien|ahi|bien|este)";
    /** Words that, right after "bueno", "pues" or "entonces", show they are fillers. */
    private static final String AFTER_FILLER = "(?:este|bueno|pues|entonces|nada|digamos|o\\s?sea|eh+|em+|m{2,}|ya)";

    /** Label shown to the user -> how many times it appears in the folded text. Report order on ties. */
    private static final Map<String, ToIntFunction<String>> FILLERS = new LinkedHashMap<>();

    static {
        // Sounds (they only appear when the answer is typed: speech recognition drops them)
        FILLERS.put("eh", count("\\beh+m*\\b"));
        FILLERS.put("mmm", count("\\b(?:em+|m{2,}|hmm+)\\b"));
        // Words with a context rule
        FILLERS.put("este", count("\\beste(?:" + PAUSE + "|\\s+(?!en particular\\b)(?=" + AFTER_ESTE + "\\b))"));
        FILLERS.put("bueno", count("(?:" + START + "bueno\\b|\\bbueno" + PAUSE + "|\\bbueno\\s+(?=" + AFTER_FILLER
                + "\\b))"));
        FILLERS.put("pues", count("(?:" + START + "pues\\b|\\bpues" + PAUSE + "|\\bpues" + END + "|\\bpues\\s+(?="
                + AFTER_FILLER + "\\b))"));
        FILLERS.put("pe", count("\\bpe" + END));
        FILLERS.put("entonces", CommunicationAnalyzer::entonces);
        FILLERS.put("tipo", count("\\btipo(?:" + PAUSE + "|\\s+(?=(?:que|como)\\b))"));
        FILLERS.put("nada", count(START + "nada(?:" + PAUSE + "|\\s+(?!que ver\\b)(?=(?:que|eso|bueno|este|o\\s?sea"
                + "|pues)\\b))"));
        FILLERS.put("igual", count(START + "igual(?:" + PAUSE + "|\\s+(?=(?:yo|creo|pienso|siento|nosotros|me|no|lo"
                + "|hay|era|fue|se)\\b))"));
        // Expressions that are almost always fillers
        FILLERS.put("o sea", count("\\bo\\s?sea\\b"));
        FILLERS.put("digamos", count("\\bdigamos\\b"));
        FILLERS.put("como que", count("\\bcomo que\\b"));
        FILLERS.put("a ver", count("(?<!\\b(?:vamos|voy|va|ir|fui|fue|fuimos|vas|van|vine|vino|vinieron) )\\ba ver\\b"
                + "(?!\\s+si\\b)"));
        FILLERS.put("la verdad que", count("\\bla verdad que\\b"));
        FILLERS.put("básicamente", count("\\bbasicamente\\b"));
        FILLERS.put("literalmente", count("\\bliteralmente\\b"));
        FILLERS.put("¿me entiendes?", count("\\b(?:me entiendes|entiendes|me explico|me captas|cachas)" + END));
        FILLERS.put("¿sabes?", count("\\bsabes" + END));
        FILLERS.put("y todo eso", count("\\by todo eso\\b"));
        FILLERS.put("y eso", count("\\by eso(?=\\s*(?:[.!?…]|$))"));
        FILLERS.put("cosas así", count("\\bcosas asi\\b"));
        FILLERS.put("y así", count("\\by asi(?=\\s*(?:[.!?…]|$))"));
        // Hesitation: the same word twice in a row ("que que", "yo yo"), except emphatic ones
        FILLERS.put("palabra repetida", count("\\b(?!(?:este|bueno|pues|entonces|no|si|muy)\\b)([a-z0-9]+)"
                + "(?:\\s+\\1\\b)+"));
        // English
        FILLERS.put("um", count("\\bu+m+\\b"));
        FILLERS.put("uh", count("\\bu+h+\\b"));
        FILLERS.put("like,", count("\\blike\\s*,"));
        FILLERS.put("you know", count("\\byou know\\b"));
        FILLERS.put("i mean", count("\\bi mean\\b"));
        FILLERS.put("basically", count("\\bbasically\\b"));
        FILLERS.put("literally", count("\\bliterally\\b"));
    }

    private static final Pattern ENTONCES = Pattern.compile("\\bentonces\\b");
    /** "entonces…" (a hesitation) or "entonces este…"; "Entonces, organicé…" is a normal connector. */
    private static final Pattern ENTONCES_FILLER = Pattern.compile("\\bentonces(?:\\s*(?:\\.{2,}|…)|\\s+(?="
            + AFTER_FILLER + "\\b))");

    private static ToIntFunction<String> count(String regex) {
        var pattern = Pattern.compile(regex);
        return text -> (int) pattern.matcher(text).results().count();
    }

    /**
     * "entonces" is a normal connector, so it counts only when it is followed by another filler ("entonces este…")
     * or when it is overused: every use beyond the second one in the same answer.
     */
    private static int entonces(String text) {
        var followed = (int) ENTONCES_FILLER.matcher(text).results().count();
        var overuse = Math.max(0, (int) ENTONCES.matcher(text).results().count() - 2);
        return Math.max(followed, overuse);
    }

    /** "una vez" introduces an example ("Una vez tuve que…") except in "de una vez" / "más de una vez". */
    private static final Pattern CONCRETE_EXAMPLE = Pattern.compile("\\b(?:por ejemplo|(?<!de )una vez|en el proyecto"
            + "|en mi (?:anterior|ultimo|ultima|trabajo|empresa|equipo|practica|practicas|proyecto)"
            + "|cuando (?:trabaje|estaba|estuve|lidere|tuve|hice)"
            + "|for example|for instance|in my (?:last|previous|current) (?:job|role|team|project|company)|once i)\\b");

    private static final Pattern RESULT = Pattern.compile("\\b(?:logre|logramos|consegui|conseguimos|reduje|redujimos"
            + "|aumente|aumentamos|incremente|incrementamos|mejore|mejoramos|ahorre|ahorramos|el resultado|como resultado"
            + "|achieved|reduced|increased|improved|saved|as a result)\\b|\\d+(?:[.,]\\d+)?\\s?%");

    private CommunicationAnalyzer() {
    }

    public static CommunicationAnalysis analyze(Long interviewSessionId, List<Answer> answers) {
        var perAnswer = new ArrayList<AnswerCommunication>();
        var fillerTotals = new LinkedHashMap<String, Integer>();
        var totalWords = 0;
        var totalSeconds = 0;
        var dictatedWords = 0;
        var dictatedSeconds = 0;
        var withExample = 0;
        var withResult = 0;
        for (var answer : answers == null ? List.<Answer>of() : answers) {
            var text = answer.getTranscript() == null ? "" : answer.getTranscript();
            var words = countWords(text);
            var seconds = Math.max(0, answer.getDurationSeconds());
            var fillers = 0;
            var written = answer.isWritten();
            if (!written) {
                dictatedWords += words;
                dictatedSeconds += seconds;
                var folded = fold(text);
                for (var filler : FILLERS.entrySet()) {
                    var count = filler.getValue().applyAsInt(folded);
                    if (count > 0) {
                        fillers += count;
                        fillerTotals.merge(filler.getKey(), count, Integer::sum);
                    }
                }
            }
            var example = firstSentenceMatching(text, CONCRETE_EXAMPLE);
            var result = firstSentenceMatching(text, RESULT);
            withExample += example == null ? 0 : 1;
            withResult += result == null ? 0 : 1;
            totalWords += words;
            totalSeconds += seconds;
            perAnswer.add(new AnswerCommunication(answer.getId(), answer.getQuestionId(), answer.isFollowUp(), words,
                    seconds, written ? null : wordsPerMinute(words, seconds), length(words), fillers, example, result, written));
        }
        var fillerCount = fillerTotals.values().stream().mapToInt(Integer::intValue).sum();
        var fillerWords = fillerTotals.entrySet().stream()
                .map(entry -> new FillerWordCount(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparingInt(FillerWordCount::count).reversed())
                .toList();
        var per100 = dictatedWords == 0 ? BigDecimal.ZERO.setScale(1)
                : BigDecimal.valueOf(fillerCount * 100.0 / dictatedWords).setScale(1, RoundingMode.HALF_UP);
        return new CommunicationAnalysis(interviewSessionId, perAnswer.size(), totalWords, totalSeconds,
                wordsPerMinute(dictatedWords, dictatedSeconds), fillerCount, per100, fillerWords, withExample, withResult,
                List.copyOf(perAnswer));
    }

    static int countWords(String text) {
        return text == null ? 0 : (int) WORD.matcher(text).results().count();
    }

    static String length(int words) {
        return words < SHORT_ANSWER_WORDS ? "SHORT" : words > LONG_ANSWER_WORDS ? "LONG" : "ADEQUATE";
    }

    private static Integer wordsPerMinute(int words, int seconds) {
        return seconds <= 0 ? null : (int) Math.round(words * 60.0 / seconds);
    }

    /** The first sentence of {@code text} (as written) whose folded form matches {@code pattern}. */
    private static String firstSentenceMatching(String text, Pattern pattern) {
        for (var sentence : SENTENCE_END.split(text)) {
            var trimmed = sentence.strip();
            if (!trimmed.isEmpty() && pattern.matcher(fold(trimmed)).find()) {
                return trimmed.length() <= EVIDENCE_MAX_LENGTH ? trimmed
                        : trimmed.substring(0, EVIDENCE_MAX_LENGTH - 1).strip() + "…";
            }
        }
        return null;
    }

    private static String fold(String text) {
        return Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
    }
}

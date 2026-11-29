package pe.upc.simutalk.services;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import pe.upc.simutalk.entities.Answer;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CommunicationAnalyzerTest {

    private static Answer answer(long id, String transcript, int seconds) {
        var answer = new Answer(5L, transcript, null, seconds, Instant.now(), false, null);
        ReflectionTestUtils.setField(answer, "id", id);
        return answer;
    }

    @Test
    void countsFillerWordsButNotTheSameWordsUsedNormally() {
        var analysis = CommunicationAnalyzer.analyze(1L, List.of(answer(10L,
                "Eh, bueno, este... o sea, en este proyecto revisé los datos. Mmm, digamos que salió bien.", 60)));

        assertThat(analysis.fillerWordCount()).isEqualTo(6);
        assertThat(analysis.fillerWords()).extracting("word")
                .containsExactlyInAnyOrder("eh", "bueno", "este", "o sea", "mmm", "digamos");
        assertThat(analysis.answers().get(0).fillerWordCount()).isEqualTo(6);
    }

    @Test
    void measuresWordsPaceAndLength() {
        var analysis = CommunicationAnalyzer.analyze(1L, List.of(answer(10L, "Usaría un LEFT JOIN.", 30)));

        var answer = analysis.answers().get(0);
        assertThat(answer.words()).isEqualTo(4);
        assertThat(answer.wordsPerMinute()).isEqualTo(8);
        assertThat(answer.length()).isEqualTo("SHORT");
        assertThat(analysis.totalWords()).isEqualTo(4);
        assertThat(analysis.totalSeconds()).isEqualTo(30);
        assertThat(analysis.fillerWordsPer100Words()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void writtenAnswersKeepContentEvidenceWithoutAffectingFillerCountsOrSpeechPace() {
        var dictated = answer(10L, "Eh, limpié los datos.", 30);
        var written = new Answer(6L, "Eh, por ejemplo, automaticé el informe.", null, 90,
                Instant.now(), false, null, true);
        ReflectionTestUtils.setField(written, "id", 11L);

        var analysis = CommunicationAnalyzer.analyze(1L, List.of(dictated, written));

        assertThat(analysis.answerCount()).isEqualTo(2);
        assertThat(analysis.fillerWordCount()).isEqualTo(1);
        assertThat(analysis.fillerWordsPer100Words()).isEqualByComparingTo("25.0");
        assertThat(analysis.wordsPerMinute()).isEqualTo(8);
        assertThat(analysis.answersWithConcreteExample()).isEqualTo(1);
        var writtenStats = analysis.answers().get(1);
        assertThat(writtenStats.written()).isTrue();
        assertThat(writtenStats.fillerWordCount()).isZero();
        assertThat(writtenStats.wordsPerMinute()).isNull();
    }

    @Test
    void answersPersistedBeforeTheModalityColumnStillCountAsDictated() {
        var olderAnswer = answer(10L, "Eh, limpié los datos.", 30);
        ReflectionTestUtils.setField(olderAnswer, "written", null);

        var analysis = CommunicationAnalyzer.analyze(1L, List.of(olderAnswer));

        assertThat(analysis.answers().get(0).written()).isFalse();
        assertThat(analysis.fillerWordCount()).isEqualTo(1);
    }

    @Test
    void pointsToTheLiteralSentenceOfAnExampleAndOfAResult() {
        var transcript = "Me gusta analizar datos. Por ejemplo, en mi último trabajo automaticé un reporte semanal. "
                + "Con eso redujimos el tiempo de cierre en 40 %.";

        var answer = CommunicationAnalyzer.analyze(1L, List.of(answer(10L, transcript, 90))).answers().get(0);

        assertThat(answer.concreteExampleEvidence())
                .isEqualTo("Por ejemplo, en mi último trabajo automaticé un reporte semanal.");
        assertThat(answer.resultEvidence()).isEqualTo("Con eso redujimos el tiempo de cierre en 40 %.");
    }

    @Test
    void anAnswerWithoutExampleOrResultHasNoEvidence() {
        var analysis = CommunicationAnalyzer.analyze(1L, List.of(answer(10L, "Soy una persona responsable.", 20)));

        assertThat(analysis.answersWithConcreteExample()).isZero();
        assertThat(analysis.answersWithResult()).isZero();
        assertThat(analysis.answers().get(0).concreteExampleEvidence()).isNull();
        assertThat(analysis.answers().get(0).resultEvidence()).isNull();
    }

    @Test
    void understandsEnglishAnswers() {
        var analysis = CommunicationAnalyzer.analyze(1L, List.of(answer(10L,
                "Um, you know, for example in my last job I improved the onboarding. As a result we saved two days.", 40)));

        assertThat(analysis.fillerWordCount()).isEqualTo(2);
        assertThat(analysis.answersWithConcreteExample()).isEqualTo(1);
        assertThat(analysis.answersWithResult()).isEqualTo(1);
    }

    @Test
    void countsFillersInADictatedAnswerWithoutCommas() {
        // What Chrome's dictation wrote for "mmm, este, em, pero en esto claro": no commas and no "mmm"
        var analysis = CommunicationAnalyzer.analyze(1L, List.of(answer(10L, "este pero en esto claro", 10)));

        assertThat(analysis.fillerWords()).extracting("word").containsExactly("este");
    }

    @Test
    void doesNotCountTheSameWordsWhenTheyAreUsedNormally() {
        var analysis = CommunicationAnalyzer.analyze(1L, List.of(
                answer(10L, "Este proyecto fue difícil y este año organicé un evento como este en particular. "
                        + "Lo hice bien y obtuve un buen resultado. Entonces, presenté el informe.", 60),
                answer(11L, "No tiene nada que ver con el puesto. Vamos a ver el resultado.", 20)));

        assertThat(analysis.fillerWordCount()).isZero();
    }

    @Test
    void recognisesFillersByTheWordThatFollowsThemOrByTheirPosition() {
        var analysis = CommunicationAnalyzer.analyze(1L, List.of(answer(10L,
                "Bueno pues este pero organicé la feria. Nada que al final básicamente salió bien y todo eso. "
                        + "Tipo que nadie lo esperaba me entiendes", 60)));

        assertThat(analysis.fillerWordCount()).isEqualTo(8);
        assertThat(analysis.fillerWords()).extracting("word").containsExactlyInAnyOrder("bueno", "pues", "este",
                "nada", "básicamente", "y todo eso", "tipo", "¿me entiendes?");
    }

    @Test
    void entoncesCountsOnlyWhenItIsOverused() {
        var analysis = CommunicationAnalyzer.analyze(1L, List.of(answer(10L,
                "Entonces hice esto entonces aquello entonces lo otro entonces terminé", 30)));

        assertThat(analysis.fillerWords()).singleElement()
                .satisfies(filler -> {
                    assertThat(filler.word()).isEqualTo("entonces");
                    assertThat(filler.count()).isEqualTo(2);
                });
    }

    @Test
    void countsHesitationRepeatsButNotEmphasis() {
        var analysis = CommunicationAnalyzer.analyze(1L, List.of(answer(10L,
                "yo yo creo que que el equipo no no se rindió y fue muy muy bueno", 20)));

        assertThat(analysis.fillerWords()).singleElement()
                .satisfies(filler -> {
                    assertThat(filler.word()).isEqualTo("palabra repetida");
                    assertThat(filler.count()).isEqualTo(2);
                });
    }

    @Test
    void aVerCountsAsAFillerButNotWhenItMeansToSee() {
        var analysis = CommunicationAnalyzer.analyze(1L, List.of(answer(10L,
                "Vamos a ver el resultado. A ver lo que hice fue revisar. Veremos a ver si funciona.", 30)));

        assertThat(analysis.fillerWords()).extracting("word").containsExactly("a ver");
        assertThat(analysis.fillerWordCount()).isEqualTo(1);
    }

    @Test
    void anInterviewWithoutAnswersGivesZeros() {
        var analysis = CommunicationAnalyzer.analyze(1L, List.of());

        assertThat(analysis.answerCount()).isZero();
        assertThat(analysis.totalWords()).isZero();
        assertThat(analysis.wordsPerMinute()).isNull();
        assertThat(analysis.fillerWords()).isEmpty();
    }

    @Test
    void repeatedThingsAreNotTakenAsAnExample() {
        var analysis = CommunicationAnalyzer.analyze(1L, List.of(
                answer(10L, "Contaría cuántos clientes aparecen más de una vez con el mismo documento.", 30),
                answer(11L, "Una vez tuve que limpiar una base con duplicados.", 30)));

        assertThat(analysis.answers().get(0).concreteExampleEvidence()).isNull();
        assertThat(analysis.answers().get(1).concreteExampleEvidence())
                .isEqualTo("Una vez tuve que limpiar una base con duplicados.");
    }
}

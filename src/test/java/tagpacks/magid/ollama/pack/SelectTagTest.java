package tagpacks.magid.ollama.pack;

import com.fasterxml.jackson.databind.JsonNode;
import com.zarterstein.magid.api.tags.BadTagAttributeException;
import com.zarterstein.magid.api.tags.MissingTagAttributeException;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static tagpacks.magid.ollama.pack.TagTestKit.JSON;
import static tagpacks.magid.ollama.pack.TagTestKit.element;

/**
 * {@link SelectTag}: the model's choice among the author's options goes into the receiver, with the flags and the
 * assessments, all or nothing. On the chat route the model answers a JSON object; on the decision route it answers a
 * decision request. And the author's mistakes the tag refuses before it asks. The Ollama server is a local fake
 * ({@link TagTestKit}).
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (agentic implementation)
 */
class SelectTagTest {

    private static final String INPUT = "I would share my bread with everyone";
    private static final String RULE = "Decide whether the answer is by a worthy person.";

    private TagTestKit kit;

    @BeforeEach
    void setUp() throws IOException {
        kit = new TagTestKit();
    }

    @AfterEach
    void tearDown() {
        kit.stop();
    }

    // ─── the story's tags ────────────────────────────────────────────────────

    private static Map<String, String> attributes(String... namesAndValues) {
        Map<String, String> attributes = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            attributes.put(namesAndValues[i], namesAndValues[i + 1]);
        }
        return attributes;
    }

    private static TagElement option(String value, String when) {
        return element("olla-option", attributes("value", value, "when", when));
    }

    private static TagElement defaultOption(String value, String when) {
        return element("olla-option", attributes("value", value, "when", when, "default", "yes"));
    }

    private static final TagElement WORTHY = option("worthy", "they think of others' happiness");
    private static final TagElement UNWORTHY = option("unworthy", "they want things only for themselves");
    private static final TagElement UNSURE = defaultOption("unsure", "you can't tell");

    private static TagElement flag(String name, String when, String receiver) {
        return element("olla-flag", attributes("name", name, "when", when, "receiver", receiver));
    }

    private static final TagElement FOOD = flag("food", "the answer is about food or drink", "$food");

    private static TagElement assess(String... namesAndValues) {
        return element("olla-assess", attributes(namesAndValues));
    }

    /** How generous, a whole number from 1 to 5, into {@code $generous}. */
    private static final TagElement GENEROUS = assess("name", "generous", "ask", "how generous is the answer?",
            "min", "1", "max", "5", "receiver", "$generous");
    /** How sure, a number from 0 to 1, into {@code $sure}. */
    private static final TagElement SURE = assess("name", "sure", "ask", "how sure are you?", "type", "float",
            "min", "0", "max", "1", "receiver", "$sure");
    /** The mood, one of three, into {@code $mood}. */
    private static final TagElement MOOD = assess("name", "mood", "ask", "which mood speaks in this answer?",
            "one-of", "calm, greedy, angry", "receiver", "$mood");

    /** Runs {@code <olla-select input="…" rule="…" receiver="$verdict">} with the children. */
    private void select(TagElement... children) {
        select(attributes("input", INPUT, "rule", RULE, "receiver", "$verdict"), children);
    }

    private void select(Map<String, String> attributes, TagElement... children) {
        select(element("olla-select", attributes, children));
    }

    private void select(TagElement select) {
        SelectTag tag = new SelectTag();
        tag.bind(select, kit.context);
        tag.process(select, "action");
    }

    private void aChatModel() {
        assertEquals(Constants.ModelStatus.OK_STREAMING.toString(), kit.configure(), "precondition: a chat model");
    }

    private void aDecisionModel() {
        kit.capabilities = List.of("decision");
        assertEquals(Constants.ModelStatus.DECISION_ONLY.toString(), kit.configure(), "precondition: a decision model");
    }

    /** A decision model's answer to the select's own question. */
    private static String choiceOf(String value) {
        return "\"main question\":{\"type\":\"choice\",\"choice\":\"" + value + "\",\"confidence\":0.9}";
    }

    // ─── the chat route: what the answer writes ─────────────────────────────

    @Test
    void theChosenOptionsValueGoesIntoTheReceiver() {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"worthy\"}";

        select(WORTHY, UNWORTHY);

        assertEquals("worthy", kit.symbols.get("$verdict"));
    }

    @Test
    void aFlagIsWrittenAsTrueOrFalse() {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"worthy\",\"food\":true}";

        select(WORTHY, UNWORTHY, FOOD);

        assertEquals(true, kit.symbols.get("$food"));
    }

    @Test
    void aWholeNumberAssessmentIsWrittenAsAWholeNumber() {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"worthy\",\"generous\":4}";

        select(WORTHY, UNWORTHY, GENEROUS);

        assertEquals(4L, kit.symbols.get("$generous"));
    }

    @Test
    void aFloatAssessmentIsWrittenAsANumber() {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"worthy\",\"sure\":0.75}";

        select(WORTHY, UNWORTHY, SURE);

        assertEquals(0.75, kit.symbols.get("$sure"));
    }

    @Test
    void aOneOfAssessmentIsWrittenAsItsValue() {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"worthy\",\"mood\":\"calm\"}";

        select(WORTHY, UNWORTHY, MOOD);

        assertEquals("calm", kit.symbols.get("$mood"));
    }

    @Test
    void theChoiceTheFlagsAndTheAssessmentsAreWrittenTogether() {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"unworthy\",\"food\":false,\"generous\":1,\"mood\":\"greedy\"}";

        select(WORTHY, UNWORTHY, FOOD, GENEROUS, MOOD);

        assertEquals(Map.of("$verdict", "unworthy", "$food", false, "$generous", 1L, "$mood", "greedy"), kit.symbols);
    }

    // ─── the chat route: an answer that can't be used writes nothing ────────

    @Test
    void aCategoryThatIsNoOptionWritesNothing() {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"saintly\"}";

        select(WORTHY, UNWORTHY);

        assertEquals(Map.of(), kit.symbols);
    }

    @Test
    void anAnswerThatIsNotJsonWritesNothing() {
        aChatModel();
        kit.chatAnswer = "I think they are worthy.";

        select(WORTHY, UNWORTHY);

        assertEquals(Map.of(), kit.symbols);
    }

    @Test
    void anAnswerWithAKeyNobodyAskedForWritesNothing() {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"worthy\",\"why\":\"they share\"}";

        select(WORTHY, UNWORTHY);

        assertEquals(Map.of(), kit.symbols);
    }

    @Test
    void aFlagThatIsNotTrueOrFalseWritesNothingNotEvenTheChoice() {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"worthy\",\"food\":\"yes\"}";

        select(WORTHY, UNWORTHY, FOOD);

        assertEquals(Map.of(), kit.symbols);
    }

    @Test
    void anAssessmentOutsideItsRangeWritesNothing() {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"worthy\",\"generous\":9}";

        select(WORTHY, UNWORTHY, GENEROUS);

        assertEquals(Map.of(), kit.symbols);
    }

    @Test
    void aWholeNumberAssessmentAnsweredWithAFractionWritesNothing() {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"worthy\",\"generous\":3.5}";

        select(WORTHY, UNWORTHY, GENEROUS);

        assertEquals(Map.of(), kit.symbols);
    }

    @Test
    void aOneOfAssessmentAnsweredWithAnotherValueWritesNothing() {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"worthy\",\"mood\":\"joyful\"}";

        select(WORTHY, UNWORTHY, MOOD);

        assertEquals(Map.of(), kit.symbols);
    }

    @Test
    void aFailingServerWritesNothingAndTheStoryGoesOn() {
        aChatModel();
        kit.chatStatus = 500;

        select(WORTHY, UNWORTHY);

        assertEquals(Map.of(), kit.symbols);
    }

    // ─── the chat route: what the model is asked ────────────────────────────

    @Test
    void theModelReadsTheRuleInTheSystemMessage() throws IOException {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"worthy\"}";

        select(WORTHY, UNWORTHY);

        String system = kit.lastChat().at("/messages/0/content").asText();
        assertTrue(system.contains(RULE), system);
    }

    @Test
    void theRuleMayBeAChild() throws IOException {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"worthy\"}";

        select(attributes("input", INPUT, "receiver", "$verdict"),
                element("olla-rule", Map.of(), "Judge the answer's kindness."), WORTHY, UNWORTHY);

        String system = kit.lastChat().at("/messages/0/content").asText();
        assertTrue(system.contains("Judge the answer's kindness."), system);
    }

    @Test
    void theModelReadsWhenEachOptionFits() throws IOException {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"worthy\"}";

        select(WORTHY, UNWORTHY);

        String system = kit.lastChat().at("/messages/0/content").asText();
        assertAll(() -> assertTrue(system.contains("they think of others' happiness"), system),
                () -> assertTrue(system.contains("they want things only for themselves"), system));
    }

    @Test
    void theModelIsToldWhichOptionToChooseWhenNoneFits() throws IOException {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"unsure\"}";

        select(WORTHY, UNWORTHY, UNSURE);

        String system = kit.lastChat().at("/messages/0/content").asText();
        assertTrue(system.contains("If none fits, choose: unsure."), system);
    }

    @Test
    void theInputGoesIntoTheUserMessage() throws IOException {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"worthy\"}";

        select(WORTHY, UNWORTHY);

        String user = kit.lastChat().at("/messages/1/content").asText();
        assertTrue(user.contains(INPUT), user);
    }

    @Test
    void theInputIsNotPartOfTheSystemMessage() throws IOException {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"worthy\"}";

        select(WORTHY, UNWORTHY);

        String system = kit.lastChat().at("/messages/0/content").asText();
        assertFalse(system.contains(INPUT), system);
    }

    @Test
    void theAnswersSchemaOffersOnlyTheOptionsValues() throws IOException {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"worthy\"}";

        select(WORTHY, UNWORTHY, UNSURE);

        JsonNode offered = kit.lastChat().at("/format/properties/category/enum");
        assertEquals(List.of("worthy", "unworthy", "unsure"), JSON.convertValue(offered, List.class), kit.chatBodies.getFirst());
    }

    @Test
    void theAnswersSchemaRequiresEveryKey() throws IOException {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"worthy\",\"food\":true,\"mood\":\"calm\"}";

        select(WORTHY, UNWORTHY, FOOD, MOOD);

        JsonNode required = kit.lastChat().at("/format/required");
        assertEquals(List.of("category", "food", "mood"), JSON.convertValue(required, List.class), kit.chatBodies.getFirst());
    }

    // ─── time and debug info ────────────────────────────────────────────────

    @Test
    void theTimeReceiverGetsTheCallsTimeInMilliseconds() {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"worthy\"}";

        select(attributes("input", INPUT, "rule", RULE, "receiver", "$verdict", "time-receiver", "$ms"), WORTHY, UNWORTHY);

        assertInstanceOf(Long.class, kit.symbols.get("$ms"));
    }

    @Test
    void theTimeReceiverGetsTheTimeOfAnAnswerThatCouldNotBeUsed() {
        aChatModel();
        kit.chatAnswer = "not an answer";

        select(attributes("input", INPUT, "rule", RULE, "receiver", "$verdict", "time-receiver", "$ms"), WORTHY, UNWORTHY);

        assertEquals(java.util.Set.of("$ms"), kit.symbols.keySet());
    }

    @Test
    void onADevServerTheDebugReceiverGetsTheRawAnswer() {
        aChatModel();
        kit.devMode = true;
        kit.chatAnswer = "{\"category\":\"saintly\"}";

        select(attributes("input", INPUT, "rule", RULE, "receiver", "$verdict", "debug-info", "yes",
                "debug-receiver", "$debug"), WORTHY, UNWORTHY);

        String debug = String.valueOf(kit.symbols.get("$debug"));
        assertTrue(debug.contains("{\"category\":\"saintly\"}"), debug);
    }

    @Test
    void offADevServerTheDebugReceiverGetsNothing() {
        aChatModel();
        kit.chatAnswer = "{\"category\":\"worthy\"}";

        select(attributes("input", INPUT, "rule", RULE, "receiver", "$verdict", "debug-info", "yes",
                "debug-receiver", "$debug"), WORTHY, UNWORTHY);

        assertFalse(kit.symbols.containsKey("$debug"));
    }

    // ─── the decision route ─────────────────────────────────────────────────

    @Test
    void aDecisionModelsChoiceGoesIntoTheReceiver() {
        aDecisionModel();
        kit.decisionAnswers = "{" + choiceOf("unworthy") + "}";

        select(WORTHY, UNWORTHY);

        assertEquals("unworthy", kit.symbols.get("$verdict"));
    }

    @Test
    void aModelThatCanChatAndDecideIsAskedToDecide() {
        kit.capabilities = List.of("completion", "decision");
        assertEquals(Constants.ModelStatus.OK_STREAMING_AND_DECISION.toString(), kit.configure(), "precondition: both");
        kit.decisionAnswers = "{" + choiceOf("worthy") + "}";

        select(WORTHY, UNWORTHY);

        assertAll(() -> assertEquals(1, kit.decisionBodies.size(), "decision requests"),
                () -> assertEquals(0, kit.chatBodies.size(), "chats"));
    }

    @Test
    void aDecisionModelGetsTheRuleAsTheQuestion() throws IOException {
        aDecisionModel();
        kit.decisionAnswers = "{" + choiceOf("worthy") + "}";

        select(WORTHY, UNWORTHY);

        assertEquals(RULE, kit.lastDecision().at("/questions/main question/instructions").asText(), kit.decisionBodies.getFirst());
    }

    @Test
    void aDecisionModelGetsTheOptionsWithWhenEachFits() throws IOException {
        aDecisionModel();
        kit.decisionAnswers = "{" + choiceOf("worthy") + "}";

        select(WORTHY, UNWORTHY);

        JsonNode criteria = kit.lastDecision().at("/questions/main question/criteria");
        assertEquals(Map.of("worthy", "they think of others' happiness", "unworthy", "they want things only for themselves"),
                JSON.convertValue(criteria, Map.class), kit.decisionBodies.getFirst());
    }

    @Test
    void aDecisionModelGetsTheInputAsItStands() throws IOException {
        aDecisionModel();
        kit.decisionAnswers = "{" + choiceOf("worthy") + "}";

        select(WORTHY, UNWORTHY);

        assertEquals(INPUT, kit.lastDecision().at("/state").asText(), kit.decisionBodies.getFirst());
    }

    @Test
    void aDecisionModelIsToldWhichOptionIsTheDefault() throws IOException {
        aDecisionModel();
        kit.decisionAnswers = "{" + choiceOf("unsure") + "}";

        select(WORTHY, UNWORTHY, UNSURE);

        String unsure = kit.lastDecision().at("/questions/main question/criteria/unsure").asText();
        assertTrue(unsure.startsWith("you can't tell") && unsure.toLowerCase().contains("default"), unsure);
    }

    @Test
    void anOptionWithDefaultOneIsTheDefault() throws IOException {
        aDecisionModel();
        kit.decisionAnswers = "{" + choiceOf("unsure") + "}";

        select(WORTHY, UNWORTHY, element("olla-option", attributes("value", "unsure", "when", "you can't tell", "default", "1")));

        String unsure = kit.lastDecision().at("/questions/main question/criteria/unsure").asText();
        assertTrue(unsure.toLowerCase().contains("default"), unsure);
    }

    @Test
    void aDecisionModelsFlagIsTrueFromHalfProbability() {
        aDecisionModel();
        kit.decisionAnswers = "{" + choiceOf("worthy") + ",\"food\":{\"type\":\"noul\",\"noul\":0.5}}";

        select(WORTHY, UNWORTHY, FOOD);

        assertEquals(true, kit.symbols.get("$food"));
    }

    @Test
    void aDecisionModelsFlagIsFalseBelowHalfProbability() {
        aDecisionModel();
        kit.decisionAnswers = "{" + choiceOf("worthy") + ",\"food\":{\"type\":\"noul\",\"noul\":0.49}}";

        select(WORTHY, UNWORTHY, FOOD);

        assertEquals(false, kit.symbols.get("$food"));
    }

    @Test
    void aDecisionModelGetsAWholeNumberRangeAsAScaleOfItsNumbers() throws IOException {
        aDecisionModel();
        kit.decisionAnswers = "{" + choiceOf("worthy") + ",\"generous\":{\"type\":\"score\",\"score\":2.0}}";

        select(WORTHY, UNWORTHY, GENEROUS);

        JsonNode levels = kit.lastDecision().at("/questions/generous/criteria");
        assertEquals(List.of("1", "2", "3", "4", "5"), JSON.convertValue(levels, List.class), kit.decisionBodies.getFirst());
    }

    @Test
    void aDecisionModelsScaleAnswerIsWrittenAsANumberOfTheRange() {
        aDecisionModel();
        kit.decisionAnswers = "{" + choiceOf("worthy") + ",\"generous\":{\"type\":\"score\",\"score\":3.0}}";

        select(WORTHY, UNWORTHY, GENEROUS);

        assertEquals(4L, kit.symbols.get("$generous"));                 // level 3 of 1, 2, 3, 4, 5
    }

    @Test
    void aDecisionModelsScaleAnswerBetweenTwoLevelsIsBetweenTheirNumbers() {
        aDecisionModel();
        kit.decisionAnswers = "{" + choiceOf("worthy") + ",\"sure\":{\"type\":\"score\",\"score\":1.5}}";

        select(WORTHY, UNWORTHY, SURE);

        assertEquals(0.375, kit.symbols.get("$sure"));                  // between 0.25 and 0.5
    }

    @Test
    void aDecisionModelGetsAOneOfAssessmentAsAChoice() throws IOException {
        aDecisionModel();
        kit.decisionAnswers = "{" + choiceOf("worthy") + ",\"mood\":{\"type\":\"choice\",\"choice\":\"calm\"}}";

        select(WORTHY, UNWORTHY, MOOD);

        assertEquals("choice", kit.lastDecision().at("/questions/mood/type").asText(), kit.decisionBodies.getFirst());
    }

    @Test
    void aDecisionModelsOneOfAnswerIsWrittenAsItsValue() {
        aDecisionModel();
        kit.decisionAnswers = "{" + choiceOf("worthy") + ",\"mood\":{\"type\":\"choice\",\"choice\":\"angry\"}}";

        select(WORTHY, UNWORTHY, MOOD);

        assertEquals("angry", kit.symbols.get("$mood"));
    }

    @Test
    void aDecisionModelsChoiceThatIsNoOptionStopsTheStory() {
        aDecisionModel();
        kit.decisionAnswers = "{" + choiceOf("saintly") + "}";

        assertThrows(TagException.class, () -> select(WORTHY, UNWORTHY));
    }

    @Test
    void aDecisionModelsChoiceThatIsNoOptionWritesNothing() {
        aDecisionModel();
        kit.decisionAnswers = "{" + choiceOf("saintly") + "}";

        assertThrows(TagException.class, () -> select(WORTHY, UNWORTHY));

        assertEquals(Map.of(), kit.symbols);
    }

    @Test
    void aDecisionModelThatFailsStopsTheStory() {
        aDecisionModel();
        kit.decisionStatus = 500;

        assertThrows(TagException.class, () -> select(WORTHY, UNWORTHY));
    }

    @Test
    void aDecisionModelThatLeavesAQuestionOutStopsTheStory() {
        aDecisionModel();
        kit.decisionAnswers = "{" + choiceOf("worthy") + "}";           // no answer to the flag

        assertThrows(TagException.class, () -> select(WORTHY, UNWORTHY, FOOD));
    }

    @Test
    void aDecisionModelThatFailsWritesItsTime() {
        aDecisionModel();
        kit.decisionStatus = 500;

        assertThrows(TagException.class, () -> select(
                attributes("input", INPUT, "rule", RULE, "receiver", "$verdict", "time-receiver", "$ms"), WORTHY, UNWORTHY));

        assertInstanceOf(Long.class, kit.symbols.get("$ms"));
    }

    @Test
    void aSingleOptionIsRefusedForADecisionModel() {
        aDecisionModel();

        assertThrows(TagException.class, () -> select(WORTHY));
    }

    // ─── a model that can't decide ──────────────────────────────────────────

    @Test
    void aModelThatWasNeverConfiguredIsRefused() {
        assertThrows(BadTagAttributeException.class, () -> select(
                attributes("input", INPUT, "rule", RULE, "receiver", "$verdict", "model-id", "ghost"), WORTHY, UNWORTHY));
    }

    @Test
    void withoutADefaultModelTheTagIsRefused() {
        assertThrows(TagException.class, () -> select(WORTHY, UNWORTHY));
    }

    @Test
    void aModelMissingOnItsServerStopsTheStory() {
        assertEquals(Constants.ModelStatus.NOT_FOUND.toString(), kit.configure("absent", Map.of()), "precondition: no such model");

        assertThrows(TagException.class, () -> select(WORTHY, UNWORTHY));
    }

    @Test
    void aModelMissingOnItsServerIsNotAsked() {
        assertEquals(Constants.ModelStatus.NOT_FOUND.toString(), kit.configure("absent", Map.of()), "precondition: no such model");

        assertThrows(TagException.class, () -> select(WORTHY, UNWORTHY));

        assertEquals(0, kit.chatBodies.size() + kit.decisionBodies.size());
    }

    // ─── the author's mistakes, refused before the model is asked ───────────

    @Test
    void aSelectWithoutReceiverIsRefused() {
        aChatModel();

        assertThrows(MissingTagAttributeException.class, () -> select(attributes("input", INPUT, "rule", RULE), WORTHY, UNWORTHY));
    }

    @Test
    void aSelectWithoutOptionsIsRefused() {
        aChatModel();

        assertThrows(TagException.class, () -> select(FOOD));
    }

    @Test
    void aSelectWithoutARuleIsRefused() {
        aChatModel();

        assertThrows(TagException.class, () -> select(attributes("input", INPUT, "receiver", "$verdict"), WORTHY, UNWORTHY));
    }

    @Test
    void aRuleGivenTwiceIsRefused() {
        aChatModel();

        assertThrows(TagException.class, () -> select(element("olla-rule", Map.of(), "Judge the answer's kindness."),
                WORTHY, UNWORTHY));
    }

    @Test
    void twoOptionsWithTheSameValueAreRefused() {
        aChatModel();

        assertThrows(BadTagAttributeException.class, () -> select(WORTHY, option("worthy", "they are kind")));
    }

    @Test
    void twoDefaultOptionsAreRefused() {
        aChatModel();

        assertThrows(BadTagAttributeException.class, () -> select(WORTHY, UNSURE, defaultOption("dodging", "they dodge")));
    }

    @Test
    void aChildTheTagDoesNotTakeIsRefused() {
        aChatModel();

        assertThrows(TagException.class, () -> select(WORTHY, UNWORTHY,
                element("olla-optoin", attributes("value", "unsure", "when", "you can't tell"))));
    }

    @Test
    void aFlagWithoutReceiverIsRefused() {
        aChatModel();

        assertThrows(TagException.class, () -> select(WORTHY, UNWORTHY,
                element("olla-flag", attributes("name", "food", "when", "the answer is about food or drink"))));
    }

    @Test
    void aFlagNamedCategoryIsRefused() {
        aChatModel();

        assertThrows(BadTagAttributeException.class, () -> select(WORTHY, UNWORTHY, flag("category", "it is about food", "$food")));
    }

    @Test
    void aFlagAndAnAssessmentWithTheSameNameAreRefused() {
        aChatModel();

        assertThrows(BadTagAttributeException.class, () -> select(WORTHY, UNWORTHY, flag("mood", "they are moody", "$moody"), MOOD));
    }

    @Test
    void anAssessmentWithoutARangeOrValuesIsRefused() {
        aChatModel();

        assertThrows(TagException.class, () -> select(WORTHY, UNWORTHY,
                assess("name", "generous", "ask", "how generous is the answer?", "receiver", "$generous")));
    }

    @Test
    void anAssessmentWhoseMaxIsBelowItsMinIsRefused() {
        aChatModel();

        assertThrows(BadTagAttributeException.class, () -> select(WORTHY, UNWORTHY,
                assess("name", "generous", "ask", "how generous is the answer?", "min", "5", "max", "1", "receiver", "$generous")));
    }

    @Test
    void aWholeNumberAssessmentWithAFractionAsItsMinIsRefused() {
        aChatModel();

        assertThrows(BadTagAttributeException.class, () -> select(WORTHY, UNWORTHY,
                assess("name", "generous", "ask", "how generous is the answer?", "min", "0.5", "max", "5", "receiver", "$generous")));
    }

    @Test
    void anAssessmentOfAnUnknownTypeIsRefused() {
        aChatModel();

        assertThrows(BadTagAttributeException.class, () -> select(WORTHY, UNWORTHY,
                assess("name", "generous", "ask", "how generous is the answer?", "type", "percent", "min", "1", "max", "5",
                        "receiver", "$generous")));
    }

    @Test
    void aOneOfAssessmentWithASingleValueIsRefused() {
        aChatModel();

        assertThrows(BadTagAttributeException.class, () -> select(WORTHY, UNWORTHY,
                assess("name", "mood", "ask", "which mood?", "one-of", "calm", "receiver", "$mood")));
    }

    @Test
    void aRefusedTagAsksNothing() {
        aChatModel();

        assertThrows(BadTagAttributeException.class, () -> select(WORTHY, option("worthy", "they are kind")));

        assertEquals(0, kit.chatBodies.size());
    }
}

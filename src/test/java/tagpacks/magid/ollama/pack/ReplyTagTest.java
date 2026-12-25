package tagpacks.magid.ollama.pack;

import com.fasterxml.jackson.databind.JsonNode;
import com.zarterstein.magid.api.streams.TagStream;
import com.zarterstein.magid.api.tags.BadTagAttributeException;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagException;
import com.zarterstein.magid.api.tags.TagProcessorResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tagpacks.magid.ollama.pack.utilities.Utilities;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static tagpacks.magid.ollama.pack.TagTestKit.element;

/**
 * {@link ReplyTag}: the model's answer is the reply's text, or is narrated in an action; what the model is asked (the
 * request, the guideline, the persona and the temperature); the {@code fallback} when the model can't answer; and a reply streamed to
 * a client that takes streamed texts. The Ollama server is a local fake ({@link TagTestKit}).
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (agentic implementation)
 */
class ReplyTagTest {

    private static final String REQUEST = "What is behind the green door?";
    private static final String FALLBACK = "The butler says nothing.";

    private TagTestKit kit;

    @BeforeEach
    void setUp() throws IOException {
        kit = new TagTestKit();
        kit.chatAnswer = "The wine cellar, madam.";
    }

    @AfterEach
    void tearDown() {
        kit.stop();
    }

    private static Map<String, String> attributes(String... namesAndValues) {
        Map<String, String> attributes = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            attributes.put(namesAndValues[i], namesAndValues[i + 1]);
        }
        return attributes;
    }

    /** Runs {@code <olla-reply request="…" fallback="…">} in a description. @return the reply's text */
    private String reply() {
        return reply(attributes("request", REQUEST, "fallback", FALLBACK));
    }

    /** Runs an {@code <olla-reply>} in a description. @return the reply's text */
    private String reply(Map<String, String> attributes) {
        TagElement reply = element("olla-reply", attributes);
        ReplyTag tag = new ReplyTag();
        tag.bind(reply, kit.context);
        return tag.process(reply, "description").get(TagProcessorResult.TEXT);
    }

    /** {@code <olla-persona id="butler" rule="…">}. */
    private void theButler() {
        TagElement persona = element("olla-persona", attributes("id", "butler", "rule", "You are a butler."));
        PersonaTag tag = new PersonaTag();
        tag.bind(persona, kit.context);
        tag.process(persona, "action");
    }

    private void aChatModel() {
        assertEquals(Constants.ModelStatus.OK_STREAMING.toString(), kit.configure(), "precondition: a chat model");
    }

    // ─── the answer ─────────────────────────────────────────────────────────

    @Test
    void theModelsAnswerIsTheReplysText() {
        aChatModel();

        assertEquals("The wine cellar, madam.", reply());
    }

    @Test
    void inAnActionTheAnswerIsNarrated() {
        aChatModel();
        TagElement reply = element("olla-reply", attributes("request", REQUEST, "fallback", FALLBACK));
        ReplyTag tag = new ReplyTag();
        tag.bind(reply, kit.context);

        tag.execute();

        assertEquals(List.of("The wine cellar, madam."), kit.narrated);
    }

    @Test
    void aModelWithAnIdIsAskedByItsId() {
        assertEquals(Constants.ModelStatus.OK_STREAMING.toString(), kit.configure("m", Map.of("id", "clerk")),
                "precondition: a chat model");

        assertEquals("The wine cellar, madam.", reply(attributes("request", REQUEST, "model-id", "clerk")));
    }

    // ─── what the model is asked ────────────────────────────────────────────

    @Test
    void theRequestIsTheUserMessage() throws IOException {
        aChatModel();

        reply();

        JsonNode messages = kit.lastChat().at("/messages");
        assertEquals(REQUEST, messages.get(messages.size() - 1).path("content").asText(), kit.chatBodies.getFirst());
    }

    @Test
    void withoutAGuidelineAndAPersonaThereIsNoSystemMessage() throws IOException {
        aChatModel();

        reply();

        assertEquals(1, kit.lastChat().at("/messages").size(), kit.chatBodies.getFirst());
    }

    @Test
    void thePersonasRuleIsTheSystemMessage() throws IOException {
        aChatModel();
        theButler();

        reply(attributes("request", REQUEST, "persona", "butler"));

        assertEquals("You are a butler.", kit.lastChat().at("/messages/0/content").asText(), kit.chatBodies.getFirst());
    }

    @Test
    void theModelsGuidelineIsTheSystemMessage() throws IOException {
        kit.configure("m", Map.of("guideline", "Answer in one sentence."));

        reply();

        assertEquals("Answer in one sentence.", kit.lastChat().at("/messages/0/content").asText(), kit.chatBodies.getFirst());
    }

    @Test
    void theGuidelineComesBeforeThePersonasRule() throws IOException {
        kit.configure("m", Map.of("guideline", "Answer in one sentence."));
        theButler();

        reply(attributes("request", REQUEST, "persona", "butler"));

        assertEquals("Answer in one sentence.; You are a butler.", kit.lastChat().at("/messages/0/content").asText(),
                kit.chatBodies.getFirst());
    }

    @Test
    void aPersonaNobodyDefinedIsLeftOut() throws IOException {
        aChatModel();

        reply(attributes("request", REQUEST, "persona", "gardener"));

        assertEquals(1, kit.lastChat().at("/messages").size(), kit.chatBodies.getFirst());
    }

    // ─── the temperature ────────────────────────────────────────────────────

    @Test
    void withoutATemperatureTheModelKeepsItsOwn() throws IOException {
        aChatModel();

        reply();

        assertTrue(kit.lastChat().at("/options/temperature").isMissingNode(), kit.chatBodies.getFirst());
    }

    @Test
    void theModelsTemperatureGoesWithTheRequest() throws IOException {
        kit.configure("m", Map.of("temperature", "0.3"));

        reply();

        assertEquals(0.3, kit.lastChat().at("/options/temperature").asDouble(), kit.chatBodies.getFirst());
    }

    @Test
    void theRepliesTemperatureReplacesTheModels() throws IOException {
        kit.configure("m", Map.of("temperature", "0.3"));

        reply(attributes("request", REQUEST, "temperature", "1.2"));

        assertEquals(1.2, kit.lastChat().at("/options/temperature").asDouble(), kit.chatBodies.getFirst());
    }

    @Test
    void aTemperatureOfZeroIsSent() throws IOException {
        aChatModel();

        reply(attributes("request", REQUEST, "temperature", "0"));

        assertEquals("0.0", kit.lastChat().at("/options/temperature").asText(), kit.chatBodies.getFirst());
    }

    @Test
    void aReplyWithATemperatureStillAsksItsModel() throws IOException {
        aChatModel();

        reply(attributes("request", REQUEST, "temperature", "1.2"));

        assertEquals("m", kit.lastChat().path("model").asText(), kit.chatBodies.getFirst());
    }

    @Test
    void aRepliesTemperatureThatIsNoNumberLeavesTheModels() throws IOException {
        kit.configure("m", Map.of("temperature", "0.3"));

        reply(attributes("request", REQUEST, "temperature", "warm"));

        assertEquals(0.3, kit.lastChat().at("/options/temperature").asDouble(), kit.chatBodies.getFirst());
    }

    @Test
    void aModelsTemperatureThatIsNoNumberGivesTheOneTheModelWasShippedWith() throws IOException {
        kit.parameters = "top_k 40\ntemperature 0.6\nnum_ctx 4096";
        kit.configure("m", Map.of("temperature", "warm"));

        reply();

        assertEquals(0.6, kit.lastChat().at("/options/temperature").asDouble(), kit.chatBodies.getFirst());
    }

    @Test
    void aModelsTemperatureThatIsNoNumberGivesOllamasDefaultIfTheModelShipsNone() throws IOException {
        kit.configure("m", Map.of("temperature", "warm"));

        reply();

        assertEquals(0.8, kit.lastChat().at("/options/temperature").asDouble(), kit.chatBodies.getFirst());
    }

    @Test
    void aNegativeTemperatureSetsNone() throws IOException {
        aChatModel();

        reply(attributes("request", REQUEST, "temperature", "-1"));

        assertTrue(kit.lastChat().at("/options/temperature").isMissingNode(), kit.chatBodies.getFirst());
    }

    @Test
    void aStreamedReplyCarriesItsTemperature() throws IOException, InterruptedException {
        aChatModel();
        kit.stream = new TagTestKit.RecordingStream();

        reply(attributes("request", REQUEST, "temperature", "1.2"));

        assertTrue(kit.stream.awaitEnd(), "the stream ends");
        assertEquals(1.2, kit.lastChat().at("/options/temperature").asDouble(), kit.chatBodies.getFirst());
    }

    @Test
    void aStreamedReplyCarriesTheModelsTemperature() throws IOException, InterruptedException {
        kit.configure("m", Map.of("temperature", "0.3"));
        kit.stream = new TagTestKit.RecordingStream();

        reply();

        assertTrue(kit.stream.awaitEnd(), "the stream ends");
        assertEquals(0.3, kit.lastChat().at("/options/temperature").asDouble(), kit.chatBodies.getFirst());
    }

    // ─── the fallback ───────────────────────────────────────────────────────

    @Test
    void anEmptyAnswerShowsTheFallback() {
        aChatModel();
        kit.chatAnswer = "";

        assertEquals(FALLBACK, reply());
    }

    @Test
    void anAnswerThatWasCutOffShowsTheFallback() {
        aChatModel();
        kit.doneReason = "length";

        assertEquals(FALLBACK, reply());
    }

    @Test
    void aFailingServerShowsTheFallback() {
        aChatModel();
        kit.chatStatus = 500;

        assertEquals(FALLBACK, reply());
    }

    @Test
    void withoutAFallbackAFailedReplyShowsNothing() {
        aChatModel();
        kit.chatStatus = 500;

        assertEquals("", reply(attributes("request", REQUEST)));
    }

    @Test
    void aModelMissingOnItsServerShowsTheFallback() {
        assertEquals(Constants.ModelStatus.NOT_FOUND.toString(), kit.configure("absent", Map.of()), "precondition: no such model");

        assertEquals(FALLBACK, reply());
    }

    @Test
    void aModelMissingOnItsServerIsNotAsked() {
        assertEquals(Constants.ModelStatus.NOT_FOUND.toString(), kit.configure("absent", Map.of()), "precondition: no such model");

        reply();

        assertEquals(0, kit.chatBodies.size());
    }

    @Test
    void aModelThatCanOnlyDecideShowsTheFallback() {
        kit.capabilities = List.of("decision");
        assertEquals(Constants.ModelStatus.DECISION_ONLY.toString(), kit.configure(), "precondition: a decision model");

        assertEquals(FALLBACK, reply());
    }

    @Test
    void aModelTheServerNoLongerHasShowsTheFallback() {
        aChatModel();
        kit.chatStatus = 404;

        assertEquals(FALLBACK, reply());
    }

    @Test
    void aModelTheServerNoLongerHasIsRememberedAsNotFound() {
        aChatModel();
        kit.chatStatus = 404;

        reply();

        assertEquals(Constants.ModelStatus.NOT_FOUND.toString(), Utilities.getModelAttribute(kit.context, "", Constants.STATUS_ATTR));
    }

    // ─── a model nobody configured ──────────────────────────────────────────

    @Test
    void aModelIdNobodyConfiguredIsRefused() {
        assertThrows(BadTagAttributeException.class, () -> reply(attributes("request", REQUEST, "model-id", "ghost")));
    }

    @Test
    void withoutADefaultModelTheReplyIsRefused() {
        assertThrows(TagException.class, this::reply);
    }

    // ─── a streamed reply ───────────────────────────────────────────────────

    @Test
    void aClientThatTakesStreamedTextsGetsTheStreamsPlaceholder() throws InterruptedException {
        aChatModel();
        kit.stream = new TagTestKit.RecordingStream();

        String text = reply();

        assertTrue(kit.stream.awaitEnd(), "the stream ends");
        assertEquals(TagStream.placeholderOf("s1"), text);
    }

    @Test
    void aStreamedReplyArrivesPieceByPiece() throws InterruptedException {
        aChatModel();
        kit.stream = new TagTestKit.RecordingStream();
        kit.tokens = List.of("The wine ", "cellar, ", "madam.");

        reply();

        assertTrue(kit.stream.awaitEnd(), "the stream ends");
        assertEquals(List.of("The wine ", "cellar, ", "madam."), kit.stream.appended);
    }

    @Test
    void aStreamedReplyEndsWithItsWholeText() throws InterruptedException {
        aChatModel();
        kit.stream = new TagTestKit.RecordingStream();
        kit.tokens = List.of("The wine ", "cellar, ", "madam.");

        reply();

        assertTrue(kit.stream.awaitEnd(), "the stream ends");
        assertEquals("The wine cellar, madam.", kit.stream.doneWith);
    }

    @Test
    void aStreamedReplyShowsItsWarmUpFirst() throws InterruptedException {
        aChatModel();
        kit.stream = new TagTestKit.RecordingStream();

        reply(attributes("request", REQUEST, "warm-up", "The butler thinks…"));

        assertTrue(kit.stream.awaitEnd(), "the stream ends");
        assertEquals("The butler thinks…", kit.stream.warmUp);
    }

    @Test
    void aStreamedReplyAsksTheModelForAStream() throws IOException, InterruptedException {
        aChatModel();
        kit.stream = new TagTestKit.RecordingStream();

        reply();

        assertTrue(kit.stream.awaitEnd(), "the stream ends");
        assertTrue(kit.lastChat().path("stream").asBoolean(), kit.chatBodies.getFirst());
    }

    @Test
    void aStreamedReplyThatFailsEndsWithTheFallback() throws InterruptedException {
        aChatModel();
        kit.stream = new TagTestKit.RecordingStream();
        kit.chatStatus = 500;

        reply();

        assertTrue(kit.stream.awaitEnd(), "the stream ends");
        assertEquals(FALLBACK, kit.stream.failedWith);
    }

    @Test
    void aModelThatCanAlsoDecideStreamsItsReply() throws InterruptedException {
        kit.capabilities = List.of("completion", "decision");
        assertEquals(Constants.ModelStatus.OK_STREAMING_AND_DECISION.toString(), kit.configure(), "precondition: both");
        kit.stream = new TagTestKit.RecordingStream();

        String text = reply();

        assertEquals(TagStream.placeholderOf("s1"), text);
        assertTrue(kit.stream.awaitEnd(), "the stream ends");
    }

    @Test
    void streamNoWaitsForTheWholeAnswer() {
        aChatModel();
        kit.stream = new TagTestKit.RecordingStream();

        assertEquals("The wine cellar, madam.", reply(attributes("request", REQUEST, "stream", "no")));
    }

    @Test
    void streamFalseWaitsForTheWholeAnswer() {
        aChatModel();
        kit.stream = new TagTestKit.RecordingStream();

        assertEquals("The wine cellar, madam.", reply(attributes("request", REQUEST, "stream", "false")));
    }

    @Test
    void streamNoLeavesTheStreamUntouched() {
        aChatModel();
        kit.stream = new TagTestKit.RecordingStream();

        reply(attributes("request", REQUEST, "stream", "no"));

        assertTrue(kit.stream.isOpen() && kit.stream.appended.isEmpty() && kit.stream.warmUp == null);
    }

    @Test
    void aClientThatTakesNoStreamedTextsGetsTheWholeAnswer() {
        aChatModel();

        assertEquals("The wine cellar, madam.", reply());
    }

    @Test
    void aClientThatTakesNoStreamedTextsIsAnsweredWithoutAStream() throws IOException {
        aChatModel();

        reply();

        assertFalse(kit.lastChat().path("stream").asBoolean(), kit.chatBodies.getFirst());
    }
}

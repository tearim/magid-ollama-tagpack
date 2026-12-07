package tagpacks.magid.ollama.pack;

import com.zarterstein.magid.api.access.AccessLevel;
import com.zarterstein.magid.api.access.Caller;
import com.zarterstein.magid.api.access.CallerStash;
import com.zarterstein.magid.api.packs.PluginPropsInterface;
import com.zarterstein.magid.api.tags.BadTagAttributeException;
import com.zarterstein.magid.api.tags.StoryObjectStash;
import com.zarterstein.magid.api.tags.TagContext;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagException;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.model.ollama.OllamaStreamingChatModel;
import org.junit.jupiter.api.Test;
import tagpacks.magid.ollama.pack.utilities.Utilities;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link Utilities}: where {@code <olla-config>} keeps a model, and how {@code <olla-reply>} finds it again. No model is
 * ever asked anything: building an {@link OllamaChatModel} doesn't connect.
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (agentic implementation)
 */
class UtilitiesTest {

    /** Objects in a map: both the session's stash and the caller's. */
    private static final class MapStash implements StoryObjectStash, CallerStash {
        final Map<String, Object> objects = new HashMap<>();

        @Override public Object get(String key) { return objects.get(key); }
        @Override public boolean has(String key) { return objects.containsKey(key); }
        @Override public void put(String key, Object value) { if (value == null) objects.remove(key); else objects.put(key, value); }
        @Override public Object computeIfAbsent(String key, Supplier<?> factory) { return objects.computeIfAbsent(key, k -> factory.get()); }
        @Override public void remove(String key) { objects.remove(key); }
        @Override public Set<String> keys() { return Set.copyOf(objects.keySet()); }
        @Override public void clear() { objects.clear(); }
        @Override public String storyId() { return "test/test.xml"; }
        @Override public String packId() { return "magid-ollama-pack"; }
        @Override public CallerStash at(String packId) { return this; }
        @Override public CallerStash at(String storyId, String packId) { return this; }
    }

    private final MapStash story = new MapStash();
    private final MapStash callers = new MapStash();
    /** The pack's settings, as {@code TagContext.pluginProps()} gives them. */
    private final Map<String, String> settings = new HashMap<>();
    private final TagContext context = context();

    private TagContext context() {
        Caller caller = new Caller() {
            @Override public AccessLevel level() { return AccessLevel.USER; }
            @Override public String pseudonymousId() { return "test-id"; }
            @Override public Optional<Locale> locale() { return Optional.empty(); }
            @Override public boolean inGroup(String group) { return false; }
            @Override public CallerStash stash() { return callers; }
        };
        return (TagContext) Proxy.newProxyInstance(UtilitiesTest.class.getClassLoader(), new Class<?>[]{TagContext.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "stash" -> story;
                    case "caller" -> caller;
                    case "pluginProps" -> (PluginPropsInterface) (key, fallback) -> settings.getOrDefault(key, fallback);
                    default -> null;
                });
    }

    /** An element named {@code olla-select} with the given attributes; nothing else is asked of it. */
    private static TagElement element(Map<String, String> attributes) {
        return (TagElement) Proxy.newProxyInstance(UtilitiesTest.class.getClassLoader(), new Class<?>[]{TagElement.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "name" -> "olla-select";
                    case "hasAttribute" -> attributes.containsKey((String) args[0]);
                    case "attribute" -> attributes.getOrDefault((String) args[0], "");
                    default -> null;
                });
    }

    private static OllamaChatModel model(String name) {
        return OllamaChatModel.builder().baseUrl("http://localhost:11434").modelName(name).build();
    }

    // ─── stash-in ───────────────────────────────────────────────────────────

    @Test
    void anEmptyStashInMeansTheStory() {
        assertEquals(Constants.STORY_STASH, Utilities.stashPrefix(""));
    }

    @Test
    void storyMeansTheStory() {
        assertEquals(Constants.STORY_STASH, Utilities.stashPrefix("story"));
    }

    @Test
    void callerMeansTheCaller() {
        assertEquals(Constants.CALLER_STASH, Utilities.stashPrefix("caller"));
    }

    @Test
    void theColonAndTheCaseDoNotMatter() {
        assertEquals(Constants.CALLER_STASH, Utilities.stashPrefix(" Caller: "));
    }

    @Test
    void anythingElseIsNoPlace() {
        assertNull(Utilities.stashPrefix("server"));
    }

    // ─── finding a model ────────────────────────────────────────────────────

    @Test
    void aModelInTheStoryIsFoundByItsId() {
        OllamaChatModel gpt = model("gpt");
        Utilities.putModel(context, Constants.STORY_STASH, "gpt", gpt);

        assertSame(gpt, Utilities.getModel(context, "gpt"));
    }

    @Test
    void aModelOfTheCallerIsFoundByItsId() {
        OllamaChatModel gpt = model("gpt");
        Utilities.putModel(context, Constants.CALLER_STASH, "gpt", gpt);

        assertSame(gpt, Utilities.getModel(context, "gpt"));
    }

    @Test
    void theDefaultModelIsFoundWithoutAnId() {
        OllamaChatModel model = model("llama3");
        Utilities.putModel(context, Constants.STORY_STASH, "", model);

        assertSame(model, Utilities.getModel(context, ""));
    }

    @Test
    void theDefaultModelIsFoundWithANullId() {
        OllamaChatModel model = model("llama3");
        Utilities.putModel(context, Constants.STORY_STASH, "", model);

        assertSame(model, Utilities.getModel(context, null));
    }

    @Test
    void theStorysModelComesBeforeTheCallersOfTheSameId() {
        OllamaChatModel storys = model("story-gpt");
        Utilities.putModel(context, Constants.CALLER_STASH, "gpt", model("caller-gpt"));
        Utilities.putModel(context, Constants.STORY_STASH, "gpt", storys);

        assertSame(storys, Utilities.getModel(context, "gpt"));
    }

    @Test
    void theCallerPrefixPicksTheCallersModel() {
        OllamaChatModel callers = model("caller-gpt");
        Utilities.putModel(context, Constants.STORY_STASH, "gpt", model("story-gpt"));
        Utilities.putModel(context, Constants.CALLER_STASH, "gpt", callers);

        assertSame(callers, Utilities.getModel(context, "caller:gpt"));
    }

    @Test
    void theStoryPrefixDoesNotFallBackToTheCaller() {
        Utilities.putModel(context, Constants.CALLER_STASH, "gpt", model("caller-gpt"));

        assertNull(Utilities.getModel(context, "story:gpt"));
    }

    @Test
    void anUnknownIdHasNoModel() {
        assertNull(Utilities.getModel(context, "gpt"));
    }

    @Test
    void anotherObjectUnderTheKeyIsNoModel() {
        story.put(Utilities.modelKey("gpt"), "not a model");

        assertNull(Utilities.getModel(context, "gpt"));
    }

    // ─── the pack's defaults for <olla-config> ──────────────────────────────

    @Test
    void withoutTheSettingTheRetriesAreTheBuiltInDefault() {
        assertEquals(Constants.DEFAULT_QUERY_MAX_RETRIES, Utilities.defaultMaxRetries(context));
    }

    @Test
    void theRetriesSettingIsRead() {
        settings.put(Constants.CFGK_QUERY_MAX_RETRIES, "1");

        assertEquals(1, Utilities.defaultMaxRetries(context));
    }

    @Test
    void aRetriesSettingThatIsNotAWholeNumberTakesTheBuiltInDefault() {
        settings.put(Constants.CFGK_QUERY_MAX_RETRIES, "");

        assertEquals(Constants.DEFAULT_QUERY_MAX_RETRIES, Utilities.defaultMaxRetries(context));
    }

    @Test
    void withoutTheSettingTheTimeoutIsTheBuiltInDefault() {
        assertEquals(Constants.DEFAULT_QUERY_TIMEOUT_MS, Utilities.defaultTimeout(context));
    }

    @Test
    void theTimeoutSettingIsRead() {
        settings.put(Constants.CFGK_QUERY_TIMEOUT, "2000");

        assertEquals(2000, Utilities.defaultTimeout(context));
    }

    @Test
    void aTimeoutSettingThatIsNotAWholeNumberTakesTheBuiltInDefault() {
        settings.put(Constants.CFGK_QUERY_TIMEOUT, "soon");

        assertEquals(Constants.DEFAULT_QUERY_TIMEOUT_MS, Utilities.defaultTimeout(context));
    }

    @Test
    void aTimeoutSettingThatIsNotPositiveTakesTheBuiltInDefault() {
        settings.put(Constants.CFGK_QUERY_TIMEOUT, "0");

        assertEquals(Constants.DEFAULT_QUERY_TIMEOUT_MS, Utilities.defaultTimeout(context));
    }

    // ─── settings ───────────────────────────────────────────────────────────

    @Test
    void aSettingIsKeptInTheSessionsStash() {
        Utilities.putModelAttribute(context, "gpt", "guideline", "no markdown");

        assertEquals("no markdown", story.get(Utilities.settingKey("gpt", "guideline")));
    }

    @Test
    void aSettingOfAModelInTheCallersStashIsNotKeptThere() {
        Utilities.putModel(context, Constants.CALLER_STASH, "gpt", model("gpt"));
        Utilities.putModelAttribute(context, "gpt", "guideline", "no markdown");

        assertFalse(callers.has(Utilities.settingKey("gpt", "guideline")));
    }

    @Test
    void aSettingOfAModelInTheSessionsStashIsRead() {
        Utilities.putModel(context, Constants.STORY_STASH, "gpt", model("gpt"));
        Utilities.putModelAttribute(context, "gpt", "guideline", "no markdown");

        assertEquals("no markdown", Utilities.getModelAttribute(context, "gpt", "guideline"));
    }

    @Test
    void aSettingOfAModelInTheCallersStashIsRead() {
        Utilities.putModel(context, Constants.CALLER_STASH, "gpt", model("gpt"));
        Utilities.putModelAttribute(context, "gpt", "guideline", "no markdown");

        assertEquals("no markdown", Utilities.getModelAttribute(context, "gpt", "guideline"));
    }

    @Test
    void aSettingIsReadWithoutAModel() {
        Utilities.putModelAttribute(context, "gpt", Constants.STATUS_ATTR, Constants.ModelStatus.NOT_FOUND.toString());

        assertEquals("NOT_FOUND", Utilities.getModelAttribute(context, "gpt", Constants.STATUS_ATTR));
    }

    @Test
    void aPrefixedIdReadsTheSettingOfItsShortId() {
        Utilities.putModelAttribute(context, "gpt", "guideline", "no markdown");

        assertEquals("no markdown", Utilities.getModelAttribute(context, "story:gpt", "guideline"));
    }

    @Test
    void aSettingIsKeptUnderTheShortId() {
        Utilities.putModelAttribute(context, "caller:gpt", "guideline", "no markdown");

        assertEquals("no markdown", story.get(Utilities.settingKey("gpt", "guideline")));
    }

    @Test
    void theDefaultModelsSettingIsReadWithoutAnId() {
        Utilities.putModelAttribute(context, "", "guideline", "no markdown");

        assertEquals("no markdown", Utilities.getModelAttribute(context, null, "guideline"));
    }

    @Test
    void aMissingSettingIsEmpty() {
        Utilities.putModel(context, Constants.STORY_STASH, "gpt", model("gpt"));

        assertEquals("", Utilities.getModelAttribute(context, "gpt", "guideline"));
    }

    @Test
    void aSettingOfAnUnknownModelIsEmpty() {
        assertEquals("", Utilities.getModelAttribute(context, "gpt", "guideline"));
    }

    // ─── a configured model's status ────────────────────────────────────────

    @Test
    void aConfiguredModelsStatusIsRead() {
        Utilities.putModelAttribute(context, "gpt", Constants.STATUS_ATTR, Constants.ModelStatus.NOT_FOUND.name());

        assertEquals(Constants.ModelStatus.NOT_FOUND,
                Utilities.requireModelStatus(context, element(Map.of("model-id", "gpt")), "gpt"));
    }

    @Test
    void anUnconfiguredModelIdIsABadAttribute() {
        TagElement element = element(Map.of("model-id", "gpt"));

        assertThrows(BadTagAttributeException.class, () -> Utilities.requireModelStatus(context, element, "gpt"));
    }

    @Test
    void noDefaultModelIsATagError() {
        TagException e = assertThrows(TagException.class,
                () -> Utilities.requireModelStatus(context, element(Map.of()), ""));

        assertFalse(e instanceof BadTagAttributeException, "no model-id, so not an attribute's error");
    }

    @Test
    void theErrorForAModelIdNamesIt() {
        TagException e = Utilities.noModelConfigured(element(Map.of("model-id", "gpt")), "gpt");

        assertTrue(e.getMessage().contains("<olla-config id=\"gpt\""), e.getMessage());
    }

    // ─── ids ────────────────────────────────────────────────────────────────

    @Test
    void aPrefixedIdHasAPrefix() {
        assertTrue(Utilities.hasStashPrefix("caller:gpt"));
    }

    @Test
    void aPlainIdHasNoPrefix() {
        assertFalse(Utilities.hasStashPrefix("gpt"));
    }

    @Test
    void theShortIdDropsThePrefix() {
        assertEquals("gpt", Utilities.shortId("story:gpt"));
    }

    // ─── the streaming twin ─────────────────────────────────────────────────

    private static StreamingChatModel streamingModel(String name) {
        return OllamaStreamingChatModel.builder().baseUrl("http://localhost:11434").modelName(name).build();
    }

    @Test
    void theStreamingTwinIsFoundByTheModelsId() {
        StreamingChatModel twin = streamingModel("gpt");
        Utilities.putModel(context, Constants.STORY_STASH, "gpt", model("gpt"));
        Utilities.putStreamingModel(context, Constants.STORY_STASH, "gpt", twin);

        assertSame(twin, Utilities.getStreamingModel(context, "gpt"));
    }

    @Test
    void theStreamingTwinLeavesTheModelInPlace() {
        OllamaChatModel gpt = model("gpt");
        Utilities.putModel(context, Constants.STORY_STASH, "gpt", gpt);
        Utilities.putStreamingModel(context, Constants.STORY_STASH, "gpt", streamingModel("gpt"));

        assertSame(gpt, Utilities.getModel(context, "gpt"));
    }

    @Test
    void theCallersStreamingTwinIsFound() {
        StreamingChatModel twin = streamingModel("gpt");
        Utilities.putModel(context, Constants.CALLER_STASH, "gpt", model("gpt"));
        Utilities.putStreamingModel(context, Constants.CALLER_STASH, "gpt", twin);

        assertSame(twin, Utilities.getStreamingModel(context, "gpt"));
    }

    @Test
    void theDefaultModelsStreamingTwinIsFoundWithoutAnId() {
        StreamingChatModel twin = streamingModel("gpt");
        Utilities.putModel(context, Constants.STORY_STASH, "", model("gpt"));
        Utilities.putStreamingModel(context, Constants.STORY_STASH, "", twin);

        assertSame(twin, Utilities.getStreamingModel(context, null));
    }

    @Test
    void aModelWithoutATwinHasNoStreamingModel() {
        Utilities.putModel(context, Constants.STORY_STASH, "gpt", model("gpt"));

        assertNull(Utilities.getStreamingModel(context, "gpt"));
    }

    @Test
    void theStreamingTwinIsKeptBesideTheModel() {
        assertEquals("magid-ollama-pack/model/gpt:streaming", Utilities.streamingKey("gpt"));
    }

    // ─── durations ──────────────────────────────────────────────────────────

    @Test
    void secondsAreRead() {
        assertEquals(Duration.ofSeconds(2), Utilities.parseDuration("2s"));
    }

    @Test
    void fractionsOfSecondsAreRead() {
        assertEquals(Duration.ofMillis(1500), Utilities.parseDuration("1.5s"));
    }

    @Test
    void millisecondsAreRead() {
        assertEquals(Duration.ofMillis(500), Utilities.parseDuration("500ms"));
    }

    @Test
    void minutesAreRead() {
        assertEquals(Duration.ofMinutes(1), Utilities.parseDuration("1m"));
    }

    @Test
    void fractionsOfMinutesAreRead() {
        assertEquals(Duration.ofSeconds(30), Utilities.parseDuration("0.5m"));
    }

    @Test
    void aBareNumberIsMilliseconds() {
        assertEquals(Duration.ofMillis(1500), Utilities.parseDuration("1500"));
    }

    @Test
    void isoDurationsAreRead() {
        assertEquals(Duration.ofSeconds(90), Utilities.parseDuration("PT1M30S"));
    }

    @Test
    void isoDurationsAreReadInLowerCase() {
        assertEquals(Duration.ofSeconds(2), Utilities.parseDuration("pt2s"));
    }

    @Test
    void caseAndSpacesDontMatter() {
        assertEquals(Duration.ofSeconds(2), Utilities.parseDuration(" 2 S "));
    }

    @Test
    void aWordIsNoDuration() {
        assertThrows(NumberFormatException.class, () -> Utilities.parseDuration("soon"));
    }

    @Test
    void hoursAreNoDuration() {
        assertThrows(NumberFormatException.class, () -> Utilities.parseDuration("2h"));
    }

    @Test
    void anEmptyTextIsNoDuration() {
        assertThrows(NumberFormatException.class, () -> Utilities.parseDuration(""));
    }

    @Test
    void aBrokenIsoDurationIsNoDuration() {
        assertThrows(DateTimeParseException.class, () -> Utilities.parseDuration("PTsoon"));
    }

    // ─── the models a server has ────────────────────────────────────────────

    private static final String URL = "http://localhost:11434";

    @Test
    void aListedModelIsInstalled() {
        story.put(Utilities.modelsListKey(URL), List.of("llama3:latest", "llama3"));

        assertTrue(Utilities.isModelInstalled(context, URL, "llama3"));
    }

    @Test
    void anUnlistedModelIsNotInstalled() {
        story.put(Utilities.modelsListKey(URL), List.of("llama3:latest", "llama3"));

        assertFalse(Utilities.isModelInstalled(context, URL, "mistral"));
    }

    @Test
    void aServersNameCanBeConfigured() {
        assertTrue(Utilities.namesToConfigure(List.of("mistral:7b")).contains("mistral:7b"));
    }

    @Test
    void aLatestModelCanBeConfiguredWithoutItsTag() {
        assertTrue(Utilities.namesToConfigure(List.of("llama3:latest")).contains("llama3"));
    }

    @Test
    void aLatestModelCanBeConfiguredWithItsTag() {
        assertTrue(Utilities.namesToConfigure(List.of("llama3:latest")).contains("llama3:latest"));
    }

    @Test
    void anotherTagIsNotConfiguredWithoutIt() {
        assertFalse(Utilities.namesToConfigure(List.of("llama3:8b")).contains("llama3"));
    }

    @Test
    void aNameWithoutATagIsKept() {
        assertEquals(List.of("hf.co/model"), Utilities.namesToConfigure(List.of("hf.co/model")));
    }

    @Test
    void theModelsListIsKeptPerServer() {
        assertEquals("models-list-http://localhost:11434", Utilities.modelsListKey(URL));
    }

    @Test
    void anotherServersListIsNotRead() {
        story.put(Utilities.modelsListKey("http://elsewhere:11434"), List.of("llama3"));
        story.put(Utilities.modelsListKey(URL), List.of());

        assertFalse(Utilities.isModelInstalled(context, URL, "llama3"));
    }
}

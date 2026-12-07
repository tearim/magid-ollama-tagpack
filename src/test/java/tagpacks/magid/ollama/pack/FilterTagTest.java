package tagpacks.magid.ollama.pack;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.model.decision.request.ChoiceQuestion;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.zarterstein.magid.api.access.AccessLevel;
import com.zarterstein.magid.api.access.Caller;
import com.zarterstein.magid.api.access.CallerStash;
import com.zarterstein.magid.api.expressions.EvaluatorInterface;
import com.zarterstein.magid.api.packs.PluginPropsInterface;
import com.zarterstein.magid.api.packs.PluginResources;
import com.zarterstein.magid.api.som.ChoiceInterface;
import com.zarterstein.magid.api.som.SceneInterface;
import com.zarterstein.magid.api.som.StoryObjectModel;
import com.zarterstein.magid.api.symbols.SymbolPinax;
import com.zarterstein.magid.api.tags.BadTagAttributeException;
import com.zarterstein.magid.api.tags.StoryObjectStash;
import com.zarterstein.magid.api.tags.TagContext;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagException;
import com.zarterstein.magid.api.tags.TagNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tagpacks.magid.ollama.pack.utilities.Utilities;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link FilterTag} on the chat route: what the model's answer to each choice's question (show, hide or neither) does
 * to the choices (LLM-TAGPACK-DESIGN §5.2), the author's mistakes it refuses before asking, and the one-of question a
 * decision model gets. The Ollama server is a local fake
 * ({@link HttpServer}) with one chat model; it answers every chat with {@link #answer} and records the requests' bodies.
 * The story has two scenes, {@code hall} (the current one) and {@code cellar}, with fake choices that record whether
 * they are hidden.
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (agentic implementation)
 */
class FilterTagTest {

    private static final ObjectMapper JSON = new ObjectMapper();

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

    /** A choice that knows whether it is hidden. */
    private static final class FakeChoice implements ChoiceInterface {
        final String trigger;
        boolean hidden;

        FakeChoice(String trigger, boolean hidden) { this.trigger = trigger; this.hidden = hidden; }

        @Override public String getTrigger() { return trigger; }
        @Override public String getActionId() { return trigger; }
        @Override public boolean isHidden() { return hidden; }
        @Override public void hide() { hidden = true; }
        @Override public void show() { hidden = false; }
        @Override public void remove() { throw new UnsupportedOperationException("the filter never removes a choice"); }
    }

    /** No expressions: every text is taken as it stands. */
    private static final EvaluatorInterface PLAIN_TEXT = new EvaluatorInterface() {
        @Override public boolean isEnabled() { return false; }
        @Override public boolean hasExpressions(String text) { return false; }
        @Override public String evaluate(String text) { return text; }
        @Override public Object run(String script) { return script; }
    };

    private final MapStash story = new MapStash();
    private final Map<String, Object> symbols = new HashMap<>();
    /** scene → trigger → choice */
    private final Map<String, Map<String, FakeChoice>> scenes = new LinkedHashMap<>();
    private final List<String> chatBodies = new CopyOnWriteArrayList<>();
    /** What the model answers, as the JSON object it writes. */
    private String answer = "{}";
    private HttpServer server;
    private TagContext context;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::serve);
        server.start();
        scenes.put("hall", new LinkedHashMap<>());
        scenes.put("cellar", new LinkedHashMap<>());
        context = context();
        configureTheModel();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private void serve(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String body = switch (path) {
            case "/api/tags" -> "{\"models\":[{\"name\":\"m:latest\",\"model\":\"m:latest\"}]}";
            case "/api/show" -> "{\"capabilities\":[\"completion\"]}";
            case "/api/chat" -> {
                chatBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                yield JSON.writeValueAsString(Map.of("model", "m", "done", true, "prompt_eval_count", 1, "eval_count", 1,
                        "message", Map.of("role", "assistant", "content", answer)));
            }
            default -> "{}";
        };
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private TagContext context() {
        MapStash callers = new MapStash();
        Caller caller = new Caller() {
            @Override public AccessLevel level() { return AccessLevel.USER; }
            @Override public String pseudonymousId() { return "test-id"; }
            @Override public Optional<Locale> locale() { return Optional.empty(); }
            @Override public boolean inGroup(String group) { return false; }
            @Override public CallerStash stash() { return callers; }
        };
        SymbolPinax pinax = (SymbolPinax) Proxy.newProxyInstance(FilterTagTest.class.getClassLoader(), new Class<?>[]{SymbolPinax.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "set" -> { symbols.put((String) args[0], args[1]); yield null; }
                    case "has" -> symbols.containsKey((String) args[0]);
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        StoryObjectModel som = (StoryObjectModel) Proxy.newProxyInstance(FilterTagTest.class.getClassLoader(), new Class<?>[]{StoryObjectModel.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "currentSceneId" -> "hall";
                    case "sceneIds" -> List.copyOf(scenes.keySet());
                    case "scene" -> Optional.ofNullable(scenes.get((String) args[0])).map(FilterTagTest::scene);
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return (TagContext) Proxy.newProxyInstance(FilterTagTest.class.getClassLoader(), new Class<?>[]{TagContext.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "stash" -> story;
                    case "caller" -> caller;
                    case "pluginProps" -> PluginPropsInterface.NONE;
                    case "pluginResources" -> PluginResources.NONE;
                    case "isDevMode", "isEnabled", "hasProcessingType" -> false;
                    case "evaluator" -> PLAIN_TEXT;
                    case "symbols" -> pinax;
                    case "som" -> som;
                    default -> null;
                });
    }

    private static SceneInterface scene(Map<String, FakeChoice> choices) {
        return (SceneInterface) Proxy.newProxyInstance(FilterTagTest.class.getClassLoader(), new Class<?>[]{SceneInterface.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "choice" -> Optional.<ChoiceInterface>ofNullable(choices.get((String) args[0]));
                    case "choices" -> List.<ChoiceInterface>copyOf(choices.values());
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static TagElement element(String name, Map<String, String> attributes, List<TagElement> children) {
        String localName = name.substring("olla-".length());
        return (TagElement) Proxy.newProxyInstance(FilterTagTest.class.getClassLoader(), new Class<?>[]{TagElement.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "name" -> name;
                    case "localName" -> localName;
                    case "hasAttribute" -> attributes.containsKey((String) args[0]);
                    case "attribute" -> attributes.getOrDefault((String) args[0], "");
                    case "attributeNames" -> attributes.keySet();
                    case "text" -> "";
                    case "children" -> new ArrayList<TagNode>(children);
                    default -> null;
                });
    }

    private static TagElement forChoice(Map<String, String> attributes) {
        return element("olla-for-choice", attributes, List.of());
    }

    private static TagElement flag(String name, String when, String receiver) {
        return element("olla-flag", Map.of("name", name, "when", when, "receiver", receiver), List.of());
    }

    /** {@code <olla-config>} for the fake server's model, as the default model. */
    private void configureTheModel() {
        TagElement config = element("olla-config", Map.of("url", "http://127.0.0.1:" + server.getAddress().getPort(),
                "model", "m"), List.of());
        ConfigTag tag = new ConfigTag();
        tag.bind(config, context);
        tag.process(config, "");
        assertEquals(Constants.ModelStatus.OK_STREAMING.toString(),
                Utilities.getModelAttribute(context, "", Constants.STATUS_ATTR), "precondition: a chat model");
    }

    private FakeChoice choice(String scene, String trigger, boolean hidden) {
        FakeChoice choice = new FakeChoice(trigger, hidden);
        scenes.get(scene).put(trigger, choice);
        return choice;
    }

    /** Runs {@code <olla-filter input="…" rule="…">} with the children. */
    private void filter(TagElement... children) {
        TagElement filter = element("olla-filter", Map.of("input", "I want to send money", "rule", "triage a bank's support request"),
                List.of(children));
        FilterTag tag = new FilterTag();
        tag.bind(filter, context);
        tag.process(filter, "action");
    }

    /** An {@code <olla-for-choice>} of {@code wire} with both rules. */
    private static final Map<String, String> BOTH = Map.of("target", "wire", "show-when", "they want to send money", "hide-when", "the payee may be sanctioned");

    // ─── what an answer does to a choice ─────────────────────────────────────

    @Test
    void theAnswerShowShowsTheChoice() {
        FakeChoice wire = choice("hall", "wire", true);
        answer = "{\"c1\":\"show\"}";

        filter(forChoice(Map.of("target", "wire", "show-when", "they want to send money")));

        assertFalse(wire.isHidden());
    }

    @Test
    void theAnswerHideHidesTheChoice() {
        FakeChoice wire = choice("hall", "wire", false);
        answer = "{\"c1\":\"hide\"}";

        filter(forChoice(Map.of("target", "wire", "hide-when", "the payee may be sanctioned")));

        assertTrue(wire.isHidden());
    }

    @Test
    void aChoiceWithBothRulesIsOneQuestionAndHideHidesIt() {
        FakeChoice wire = choice("hall", "wire", false);
        answer = "{\"c1\":\"hide\"}";

        filter(forChoice(BOTH));

        assertTrue(wire.isHidden());
    }

    @Test
    void aChoiceWithBothRulesIsOneQuestionAndShowShowsIt() {
        FakeChoice wire = choice("hall", "wire", true);
        answer = "{\"c1\":\"show\"}";

        filter(forChoice(BOTH));

        assertFalse(wire.isHidden());
    }

    @Test
    void theAnswerNeitherLeavesAHiddenChoiceHidden() {
        FakeChoice wire = choice("hall", "wire", true);
        answer = "{\"c1\":\"neither\"}";

        filter(forChoice(BOTH));

        assertTrue(wire.isHidden());
    }

    @Test
    void theAnswerNeitherLeavesAShownChoiceShown() {
        FakeChoice wire = choice("hall", "wire", false);
        answer = "{\"c1\":\"neither\"}";

        filter(forChoice(BOTH));

        assertFalse(wire.isHidden());
    }

    @Test
    void anAnswerTheChoiceDoesNotOfferChangesNothing() {
        FakeChoice wire = choice("hall", "wire", true);
        answer = "{\"c1\":\"hide\"}";                                    // no hide-when: "hide" is not offered

        filter(forChoice(Map.of("target", "wire", "show-when", "they want to send money")));

        assertTrue(wire.isHidden());
    }

    @Test
    void aTrueOrFalseAnswerChangesNothing() {
        FakeChoice wire = choice("hall", "wire", true);
        answer = "{\"c1\":true}";

        filter(forChoice(Map.of("target", "wire", "show-when", "they want to send money")));

        assertTrue(wire.isHidden());
    }

    @Test
    void aChoiceOfAnotherSceneIsNamedKeyAtScene() {
        FakeChoice vault = choice("cellar", "vault", true);
        answer = "{\"c1\":\"show\"}";

        filter(forChoice(Map.of("target", "vault@cellar", "show-when", "they want to send money")));

        assertFalse(vault.isHidden());
    }

    @Test
    void theSameQuestionIsAskedOnceForEveryChoiceThatUsesIt() {
        FakeChoice wire = choice("hall", "wire", true);
        FakeChoice cheque = choice("hall", "cheque", true);
        answer = "{\"c1\":\"show\"}";                                    // one key: the question is asked once

        filter(forChoice(Map.of("target", "wire", "show-when", "they want to send money")),
                forChoice(Map.of("target", "cheque", "show-when", "they want to send money")));

        assertAll(() -> assertFalse(wire.isHidden()), () -> assertFalse(cheque.isHidden()));
    }

    @Test
    void aFlagIsWrittenWithTheChoices() {
        FakeChoice wire = choice("hall", "wire", true);
        answer = "{\"c1\":\"show\",\"urgent\":true}";

        filter(forChoice(Map.of("target", "wire", "show-when", "they want to send money")),
                flag("urgent", "they are in a hurry", "triage.urgent"));

        assertAll(() -> assertFalse(wire.isHidden()), () -> assertEquals(true, symbols.get("triage.urgent")));
    }

    // ─── a receiver gets the whole filter's counts ──────────────────────────

    @Test
    void aReceiverGetsTheFiltersOpenedClosedAndUnchangedCountsPerSceneGroup() {
        choice("hall", "wire", true);
        choice("hall", "login", true);
        choice("hall", "cheque", false);
        choice("cellar", "vault", false);
        answer = "{\"c1\":\"show\",\"c2\":\"neither\",\"c3\":\"neither\",\"c4\":\"hide\"}";

        filter(forChoice(Map.of("target", "wire", "show-when", "they want to send money", "receiver", "$doors")),
                forChoice(Map.of("target", "login", "show-when", "they can't sign in")),
                forChoice(Map.of("target", "cheque", "show-when", "they mention a cheque")),
                forChoice(Map.of("target", "vault@cellar", "hide-when", "they want to send money")));

        // hall: wire opened, login and cheque unchanged; cellar: vault closed
        assertEquals("1,0,2;;0,1,0", symbols.get("$doors"));
    }

    @Test
    void aChoiceWithBothRulesAnsweredHideCountsAsClosed() {
        choice("hall", "wire", false);
        answer = "{\"c1\":\"hide\"}";

        filter(forChoice(Map.of("target", "wire", "show-when", "they want to send money",
                "hide-when", "the payee may be sanctioned", "receiver", "$doors")));

        assertEquals("0,1,0;;0,0,0", symbols.get("$doors"));
    }

    @Test
    void everyReceiverOfAFilterGetsTheSameCounts() {
        choice("hall", "wire", true);
        choice("hall", "login", true);
        answer = "{\"c1\":\"show\",\"c2\":\"neither\"}";

        filter(forChoice(Map.of("target", "wire", "show-when", "they want to send money", "receiver", "$a")),
                forChoice(Map.of("target", "login", "show-when", "they can't sign in", "receiver", "$b")));

        assertAll(() -> assertEquals("1,0,1;;0,0,0", symbols.get("$a")),
                () -> assertEquals("1,0,1;;0,0,0", symbols.get("$b")));
    }

    @Test
    void anUnusableAnswerWritesNoCounts() {
        choice("hall", "wire", true);
        answer = "not json";

        filter(forChoice(Map.of("target", "wire", "show-when", "they want to send money", "receiver", "$doors")));

        assertFalse(symbols.containsKey("$doors"), "symbols: " + symbols);
    }

    // ─── an unusable answer changes nothing ─────────────────────────────────

    @Test
    void anAnswerThatIsNotJsonChangesNothing() {
        FakeChoice wire = choice("hall", "wire", true);
        answer = "sure, show it";

        filter(forChoice(Map.of("target", "wire", "show-when", "they want to send money")),
                flag("urgent", "they are in a hurry", "triage.urgent"));

        assertAll(() -> assertTrue(wire.isHidden()), () -> assertTrue(symbols.isEmpty(), "symbols: " + symbols));
    }

    @Test
    void anAnswerWithAnInvalidValueChangesNothing() {
        FakeChoice wire = choice("hall", "wire", true);
        answer = "{\"c1\":\"show\",\"urgent\":\"maybe\"}";

        filter(forChoice(Map.of("target", "wire", "show-when", "they want to send money")),
                flag("urgent", "they are in a hurry", "triage.urgent"));

        assertAll(() -> assertTrue(wire.isHidden()), () -> assertTrue(symbols.isEmpty(), "symbols: " + symbols));
    }

    // ─── what the model sees ────────────────────────────────────────────────

    @Test
    void theModelNeverSeesAChoicesKeyOrScene() {
        choice("cellar", "secret-vault", true);
        answer = "{\"c1\":\"show\"}";

        filter(forChoice(Map.of("target", "secret-vault@cellar", "show-when", "they want to send money")));

        assertAll(() -> assertEquals(1, chatBodies.size(), "precondition: the model was asked"),
                () -> assertFalse(chatBodies.getFirst().contains("secret-vault"), chatBodies.getFirst()),
                () -> assertFalse(chatBodies.getFirst().contains("cellar"), chatBodies.getFirst()));
    }

    @Test
    void theModelSeesTheRulesTexts() {
        choice("hall", "wire", true);
        answer = "{\"c1\":\"neither\"}";

        filter(forChoice(BOTH));

        assertAll(() -> assertTrue(chatBodies.getFirst().contains("they want to send money"), chatBodies.getFirst()),
                () -> assertTrue(chatBodies.getFirst().contains("the payee may be sanctioned"), chatBodies.getFirst()));
    }

    @Test
    void theAnswersSchemaOffersOnlyTheAnswersOfTheChoicesRules() throws IOException {
        choice("hall", "wire", true);
        answer = "{\"c1\":\"neither\"}";

        filter(forChoice(Map.of("target", "wire", "show-when", "they want to send money")));

        JsonNode offered = JSON.readTree(chatBodies.getFirst()).at("/format/properties/c1/enum");
        assertEquals(List.of("show", "neither"), JSON.convertValue(offered, List.class), chatBodies.getFirst());
    }

    // ─── the decision route's question ──────────────────────────────────────

    @Test
    void aDecisionModelGetsOneOneOfQuestionWithTheRuleAsItsText() {
        ChoiceQuestion question = new FilterTag.ShowOrHide("they want to send money", "the payee may be sanctioned")
                .asChoiceQuestion("triage a bank's support request");

        Map<String, String> options = new LinkedHashMap<>();
        options.put("show", "they want to send money");
        options.put("hide", "the payee may be sanctioned");
        options.put("neither", FilterTag.NEITHER_WHEN);
        assertAll(() -> assertEquals("triage a bank's support request", question.text()),
                () -> assertEquals(options, question.options()),
                () -> assertEquals(List.copyOf(options.keySet()), List.copyOf(question.options().keySet()), "the options' order"));
    }

    @Test
    void aDecisionModelIsNotOfferedHideWithoutAHideRule() {
        ChoiceQuestion question = new FilterTag.ShowOrHide("they want to send money", null)
                .asChoiceQuestion("triage a bank's support request");

        assertEquals(List.of("show", "neither"), List.copyOf(question.options().keySet()));
    }

    // ─── the author's mistakes, refused before the model is asked ───────────

    @Test
    void aTargetThatNamesNoChoiceIsRefused() {
        assertThrows(BadTagAttributeException.class,
                () -> filter(forChoice(Map.of("target", "nowhere", "show-when", "they want to send money"))));
        assertTrue(chatBodies.isEmpty());
    }

    @Test
    void aTargetInASceneThatDoesNotExistIsRefused() {
        assertThrows(BadTagAttributeException.class,
                () -> filter(forChoice(Map.of("target", "wire@attic", "show-when", "they want to send money"))));
    }

    @Test
    void aForChoiceWithoutTargetIsRefused() {
        assertThrows(BadTagAttributeException.class,
                () -> filter(forChoice(Map.of("show-when", "they want to send money"))));
    }

    @Test
    void aForChoiceWithoutShowWhenOrHideWhenIsRefused() {
        choice("hall", "wire", true);

        assertThrows(BadTagAttributeException.class, () -> filter(forChoice(Map.of("target", "wire"))));
    }

    @Test
    void aFilterWithoutForChoiceIsRefused() {
        assertThrows(TagException.class, () -> filter(flag("urgent", "they are in a hurry", "triage.urgent")));
    }

    @Test
    void aFlagNamedLikeAQuestionsKeyIsRefused() {
        choice("hall", "wire", true);

        assertThrows(TagException.class, () -> filter(forChoice(Map.of("target", "wire", "show-when", "they want to send money")),
                flag("c1", "they are in a hurry", "triage.urgent")));
        assertTrue(chatBodies.isEmpty());
    }
}

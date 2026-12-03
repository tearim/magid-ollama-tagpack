package tagpacks.magid.ollama.pack;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.zarterstein.magid.api.access.AccessLevel;
import com.zarterstein.magid.api.access.Caller;
import com.zarterstein.magid.api.access.CallerStash;
import com.zarterstein.magid.api.expressions.EvaluatorInterface;
import com.zarterstein.magid.api.packs.PluginPropsInterface;
import com.zarterstein.magid.api.tags.StoryObjectStash;
import com.zarterstein.magid.api.tags.TagContext;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagException;
import dev.langchain4j.model.ollama.OllamaChatModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The {@code api-key} of {@code <olla-config>} ({@link ConfigTag}), read by {@link Utilities#checkAndSetApiKey}: the
 * attribute names a key in the pack's settings (the environment variable
 * {@code MAGID_PLUGIN_MAGID__OLLAMA__PACK_<NAME>}, a {@code -D} property or the pack's settings file), and the key goes
 * to the Ollama server as {@code Authorization: Bearer <key>}. A name that isn't set is taken for a key pasted into the
 * story: the tag refuses it loudly, unless the risk attribute says {@code tRuEeE!} on a dev server.
 * <p>
 * The Ollama server is a local fake ({@link HttpServer}) that records the {@code Authorization} header of every request;
 * it has one model, {@code m}, that can chat. Only a chat needs the key: ollama.com answers {@code /api/tags} and
 * {@code /api/show} without one and {@code /api/chat} with 401 (checked 2026-12-03), so the tests ask nothing of the
 * headers of the first two.
 * </p>
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (agentic implementation)
 */
class ApiKeyTest {

    private static final String RISK = "i-know-that-i-might-leak-api-key-publicly-and-i-am-willing-to-take-the-risk";
    private static final String MODEL = "m";
    /** Not an attribute: which tag {@link #element} is ({@code config} without it). */
    private static final String LOCAL_NAME = " local-name";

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

    /** One request to the fake server: its path and its {@code Authorization} header ({@code null} without one). */
    private record Seen(String path, String authorization) {
    }

    /** No expressions: every text is taken as it stands. */
    private static final EvaluatorInterface PLAIN_TEXT = new EvaluatorInterface() {
        @Override public boolean isEnabled() { return false; }
        @Override public boolean hasExpressions(String text) { return false; }
        @Override public String evaluate(String text) { return text; }
        @Override public Object run(String script) { return script; }
    };

    private final List<Seen> seen = new CopyOnWriteArrayList<>();
    private final MapStash story = new MapStash();
    private final Map<String, String> settings = new HashMap<>();
    private HttpServer server;
    private String url;

    @BeforeEach
    void startTheFakeOllama() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::answer);
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopTheFakeOllama() {
        server.stop(0);
    }

    private void answer(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        seen.add(new Seen(path, exchange.getRequestHeaders().getFirst("Authorization")));
        String body = switch (path) {
            case "/api/tags" -> "{\"models\":[{\"name\":\"" + MODEL + ":latest\",\"model\":\"" + MODEL + ":latest\"}]}";
            case "/api/show" -> "{\"capabilities\":[\"completion\"]}";
            case "/api/chat" -> "{\"model\":\"" + MODEL + "\",\"message\":{\"role\":\"assistant\",\"content\":\"ok\"},"
                    + "\"done\":true,\"prompt_eval_count\":1,\"eval_count\":1}";
            default -> "{}";
        };
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private TagContext context(boolean devMode) {
        MapStash callers = new MapStash();
        Caller caller = new Caller() {
            @Override public AccessLevel level() { return AccessLevel.USER; }
            @Override public String pseudonymousId() { return "test-id"; }
            @Override public Optional<Locale> locale() { return Optional.empty(); }
            @Override public boolean inGroup(String group) { return false; }
            @Override public CallerStash stash() { return callers; }
        };
        PluginPropsInterface props = (key, defaultValue) -> settings.getOrDefault(key, defaultValue);
        return (TagContext) Proxy.newProxyInstance(ApiKeyTest.class.getClassLoader(), new Class<?>[]{TagContext.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "stash" -> story;
                    case "caller" -> caller;
                    case "pluginProps" -> props;
                    case "isDevMode" -> devMode;
                    case "hasProcessingType" -> false;
                    case "evaluator" -> PLAIN_TEXT;
                    default -> null;
                });
    }

    private static TagElement element(Map<String, String> attributes) {
        return (TagElement) Proxy.newProxyInstance(ApiKeyTest.class.getClassLoader(), new Class<?>[]{TagElement.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "name" -> "olla-" + attributes.getOrDefault(LOCAL_NAME, "config");
                    case "localName" -> attributes.getOrDefault(LOCAL_NAME, "config");
                    case "hasAttribute" -> attributes.containsKey((String) args[0]);
                    case "attribute" -> attributes.getOrDefault((String) args[0], "");
                    case "attributeNames" -> attributes.keySet();
                    case "isTrue" -> "true".equalsIgnoreCase(attributes.get((String) args[0]));
                    default -> null;
                });
    }

    /** Runs {@code <olla-config url model id=… + extra>}. */
    private void configure(boolean devMode, Map<String, String> extra) {
        Map<String, String> attributes = new HashMap<>(Map.of("url", url, "model", MODEL, "id", "cloud"));
        attributes.putAll(extra);
        TagElement element = element(attributes);
        ConfigTag tag = new ConfigTag();
        tag.bind(element, context(devMode));
        tag.process(element, "");
    }

    /** Runs {@code <olla-reset-model-info for-url + extra>}. */
    private void resetModelInfo(boolean devMode, Map<String, String> extra) {
        Map<String, String> attributes = new HashMap<>(Map.of(LOCAL_NAME, "reset-model-info", "for-url", url));
        attributes.putAll(extra);
        TagElement element = element(attributes);
        ResetModelInfoTag tag = new ResetModelInfoTag();
        tag.bind(element, context(devMode));
        tag.process(element, "");
    }

    /** Asks the configured model once, so that it talks to the server. */
    private void chatOnce() {
        OllamaChatModel model = Utilities.getModel(context(false), "cloud");
        assertNotNull(model, "precondition: the fake server's model was configured");
        model.chat("hello");
    }

    private List<String> authorizationsOf(String path) {
        return seen.stream().filter(s -> s.path().equals(path)).map(Seen::authorization).toList();
    }

    // ─── a key named in the pack's settings ─────────────────────────────────

    @Test
    void theNamedKeyGoesToTheModelAsABearerToken() {
        settings.put("OLLAMA_CLOUD", "secret-123");
        configure(false, Map.of("api-key", "OLLAMA_CLOUD"));

        chatOnce();

        assertEquals(List.of("Bearer secret-123"), authorizationsOf("/api/chat"));
    }

    @Test
    void withoutAnApiKeyNoAuthorizationIsSent() {
        configure(false, Map.of());

        chatOnce();

        assertAll(seen.stream().map(s -> () -> assertNull(s.authorization(), s.path() + " got an Authorization header")));
    }

    // ─── a name that isn't set: a key pasted into the story ────────────────

    @Test
    void aNameThatIsNotSetStopsTheStoryWithTheLeakageWarning() {
        TagException e = assertThrows(TagException.class, () -> configure(false, Map.of("api-key", "sk-pasted-key")));

        assertTrue(e.getMessage().contains("POSSIBLE API KEY LEAKAGE"), e.getMessage());
    }

    @Test
    void theRefusalDoesNotRepeatThePastedKey() {
        TagException e = assertThrows(TagException.class, () -> configure(false, Map.of("api-key", "sk-pasted-key")));

        assertFalse(e.getMessage().contains("sk-pasted-key"), "the message goes to logs and pages: " + e.getMessage());
    }

    @Test
    void aRefusedKeyIsNeverSentToTheServer() {
        assertThrows(TagException.class, () -> configure(false, Map.of("api-key", "sk-pasted-key")));

        assertTrue(seen.isEmpty(), "requests: " + seen);
    }

    // ─── the risk attribute ─────────────────────────────────────────────────

    @Test
    void onADevServerTheRiskAttributeLetsAPastedKeyThrough() {
        configure(true, Map.of("api-key", "sk-pasted-key", RISK, "tRuEeE!"));

        chatOnce();

        assertEquals(List.of("Bearer sk-pasted-key"), authorizationsOf("/api/chat"));
    }

    @Test
    void outsideADevServerTheRiskAttributeIsRefused() {
        assertThrows(TagException.class, () -> configure(false, Map.of("api-key", "sk-pasted-key", RISK, "tRuEeE!")));
    }

    @Test
    void theRiskAttributeNeedsItsExactValue() {
        assertThrows(TagException.class, () -> configure(true, Map.of("api-key", "sk-pasted-key", RISK, "true")));
    }

    @Test
    void aNamedKeyWinsOverTheRiskAttribute() {
        settings.put("OLLAMA_CLOUD", "secret-123");
        configure(false, Map.of("api-key", "OLLAMA_CLOUD", RISK, "tRuEeE!"));

        chatOnce();

        assertEquals(List.of("Bearer secret-123"), authorizationsOf("/api/chat"));
    }

    // ─── <olla-reset-model-info>: no key needed, the list is public ─────────

    @Test
    void resettingWithoutAnApiKeyAsksTheServerForItsModelsAgain() {
        resetModelInfo(false, Map.of());

        assertEquals(1, authorizationsOf("/api/tags").size(), "requests: " + seen);
    }

    // ─── checkAndSetApiKey ──────────────────────────────────────────────────

    @Test
    void aNamedKeyGivesTheAuthorizationHeader() {
        settings.put("OLLAMA_CLOUD", "secret-123");

        assertEquals(Map.of("Authorization", "Bearer secret-123"),
                Utilities.checkAndSetApiKey(context(false), element(Map.of("api-key", "OLLAMA_CLOUD"))));
    }
}

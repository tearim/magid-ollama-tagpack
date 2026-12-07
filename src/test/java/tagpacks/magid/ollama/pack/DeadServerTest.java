package tagpacks.magid.ollama.pack;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.zarterstein.magid.api.access.AccessLevel;
import com.zarterstein.magid.api.access.Caller;
import com.zarterstein.magid.api.access.CallerStash;
import com.zarterstein.magid.api.expressions.EvaluatorInterface;
import com.zarterstein.magid.api.packs.PluginPropsInterface;
import com.zarterstein.magid.api.symbols.SymbolPinax;
import com.zarterstein.magid.api.tags.StoryObjectStash;
import com.zarterstein.magid.api.tags.TagContext;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tagpacks.magid.ollama.pack.utilities.Utilities;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * An Ollama server that doesn't answer, as {@code <olla-config>} and {@code <olla-reset-model-info>} meet it through
 * {@link ServerWideConfig}: after {@code per-url-attempts} failed polls it isn't asked again during the wait, and its
 * models are {@code NOT_FOUND} at once; a refresh asks anyway and finds it again. And what a story learns of it:
 * {@code required} stops the story for a model it can't use, {@code receiver} gets the model's status. The server is
 * a local fake whose {@code /api/tags} fails (500) until it is told to be up; the test counts its polls.
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (agentic implementation)
 */
class DeadServerTest {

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

    private static final EvaluatorInterface PLAIN_TEXT = new EvaluatorInterface() {
        @Override public boolean isEnabled() { return false; }
        @Override public boolean hasExpressions(String text) { return false; }
        @Override public String evaluate(String text) { return text; }
        @Override public Object run(String script) { return script; }
    };

    private final AtomicInteger polls = new AtomicInteger();
    private final AtomicBoolean up = new AtomicBoolean(false);
    private final Map<String, String> settings = new HashMap<>(Map.of(
            Constants.CFGK_PER_URL_ATTEMPTS, "2",
            Constants.CFGK_WAIT_TILL_REVIVE, "60000"));
    private HttpServer server;
    private String url;
    private TagContext context;
    private final Map<String, Object> symbols = new HashMap<>();

    @BeforeEach
    void startTheFakeOllama() throws IOException {
        ServerWideConfig.forgetServers();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::serve);
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort();
        context = context();
    }

    @AfterEach
    void stopTheFakeOllama() {
        server.stop(0);
    }

    private void serve(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (path.equals("/api/tags")) polls.incrementAndGet();
        boolean ok = up.get();
        String body = !ok ? "{\"error\":\"down\"}" : switch (path) {
            case "/api/tags" -> "{\"models\":[{\"name\":\"m:latest\",\"model\":\"m:latest\"}]}";
            case "/api/show" -> "{\"capabilities\":[\"completion\"]}";
            default -> "{}";
        };
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(ok ? 200 : 500, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private TagContext context() {
        MapStash story = new MapStash();
        MapStash callers = new MapStash();
        Caller caller = new Caller() {
            @Override public AccessLevel level() { return AccessLevel.USER; }
            @Override public String pseudonymousId() { return "test-id"; }
            @Override public Optional<Locale> locale() { return Optional.empty(); }
            @Override public boolean inGroup(String group) { return false; }
            @Override public CallerStash stash() { return callers; }
        };
        PluginPropsInterface props = (key, fallback) -> settings.getOrDefault(key, fallback);
        SymbolPinax pinax = (SymbolPinax) Proxy.newProxyInstance(DeadServerTest.class.getClassLoader(), new Class<?>[]{SymbolPinax.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "set" -> { symbols.put((String) args[0], args[1]); yield null; }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return (TagContext) Proxy.newProxyInstance(DeadServerTest.class.getClassLoader(), new Class<?>[]{TagContext.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "stash" -> story;
                    case "caller" -> caller;
                    case "pluginProps" -> props;
                    case "isDevMode", "hasProcessingType" -> false;
                    // Magid's yes/no rule, as the engine's MagidConfig.testEnabled reads it
                    case "isEnabled" -> args[0] != null && Set.of("yes", "true", "1", "enabled")
                            .contains(((String) args[0]).toLowerCase(Locale.ROOT));
                    case "symbols" -> pinax;
                    case "evaluator" -> PLAIN_TEXT;
                    default -> null;
                });
    }

    private static TagElement element(String name, Map<String, String> attributes) {
        return (TagElement) Proxy.newProxyInstance(DeadServerTest.class.getClassLoader(), new Class<?>[]{TagElement.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "name" -> "olla-" + name;
                    case "localName" -> name;
                    case "hasAttribute" -> attributes.containsKey((String) args[0]);
                    case "attribute" -> attributes.getOrDefault((String) args[0], "");
                    case "attributeNames" -> attributes.keySet();
                    default -> null;
                });
    }

    /** Runs {@code <olla-config url model="m" id>} and gives the configuration's status. */
    private String configure(String id) {
        return configure(id, Map.of());
    }

    /** Runs {@code <olla-config url model="m" id + extra>} and gives the configuration's status. */
    private String configure(String id, Map<String, String> extra) {
        Map<String, String> attributes = new HashMap<>(Map.of("url", url, "model", "m", "id", id));
        attributes.putAll(extra);
        TagElement config = element("config", attributes);
        ConfigTag tag = new ConfigTag();
        tag.bind(config, context);
        tag.process(config, "");
        return Utilities.getModelAttribute(context, id, Constants.STATUS_ATTR);
    }

    private void resetModelInfo() {
        TagElement reset = element("reset-model-info", Map.of("for-url", url));
        ResetModelInfoTag tag = new ResetModelInfoTag();
        tag.bind(reset, context);
        tag.process(reset, "");
    }

    @Test
    void aConfigForAServerThatFailsIsNotFoundAndPollsOnce() {
        assertEquals(Constants.ModelStatus.NOT_FOUND.toString(), configure("a"));
        assertEquals(1, polls.get());
    }

    @Test
    void afterTheAttemptsTheServerIsNotPolledAndItsModelsAreNotFound() {
        configure("a");
        configure("b");                                         // the second failed poll: dead

        assertEquals(Constants.ModelStatus.NOT_FOUND.toString(), configure("c"));
        assertEquals(2, polls.get(), "the third config doesn't poll");
    }

    @Test
    void aRefreshAsksADeadServerAndFindsItAgain() {
        configure("a");
        configure("b");
        up.set(true);

        resetModelInfo();

        assertAll(() -> assertEquals(3, polls.get(), "the refresh polls"),
                () -> assertEquals(Constants.ModelStatus.OK_STREAMING.toString(), configure("c")));
    }

    @Test
    void aServerThatCameBackIsFoundAfterTheWait() {
        settings.put(Constants.CFGK_WAIT_TILL_REVIVE, "0");
        configure("a");
        configure("b");
        up.set(true);

        assertEquals(Constants.ModelStatus.OK_STREAMING.toString(), configure("c"));
    }

    // ─── required and receiver ──────────────────────────────────────────────

    @Test
    void aRequiredModelThatIsNotFoundStopsTheStory() {
        TagException e = assertThrows(TagException.class, () -> configure("a", Map.of("required", "yes")));

        assertTrue(e.getMessage().contains("NOT_FOUND"), e.getMessage());
    }

    @Test
    void aRequiredModelThatIsThereLetsTheStoryGoOn() {
        up.set(true);

        assertEquals(Constants.ModelStatus.OK_STREAMING.toString(), configure("a", Map.of("required", "true")));
    }

    @Test
    void aModelThatIsNotRequiredLetsTheStoryGoOnWhenItIsNotFound() {
        assertEquals(Constants.ModelStatus.NOT_FOUND.toString(), configure("a", Map.of("required", "no")));
    }

    @Test
    void theReceiverGetsNotFound() {
        configure("a", Map.of("receiver", "$clerk-status"));

        assertEquals(Constants.ModelStatus.NOT_FOUND.toString(), symbols.get("$clerk-status"));
    }

    @Test
    void theReceiverGetsTheStatusOfAModelThatIsThere() {
        up.set(true);

        configure("a", Map.of("receiver", "$clerk-status"));

        assertEquals(Constants.ModelStatus.OK_STREAMING.toString(), symbols.get("$clerk-status"));
    }

    @Test
    void aModelOfADeadServerIsNotFoundForTheReceiverToo() {
        configure("a");
        configure("b");

        configure("c", Map.of("receiver", "$clerk-status"));

        assertEquals(Constants.ModelStatus.NOT_FOUND.toString(), symbols.get("$clerk-status"));
    }
}

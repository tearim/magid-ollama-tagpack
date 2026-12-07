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
import tagpacks.magid.ollama.pack.utilities.ApiKey;
import tagpacks.magid.ollama.pack.utilities.Utilities;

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
 * The {@code api-key} of {@code <olla-config>} ({@link ConfigTag}), read by {@link ApiKey#checkAndSetApiKey}: the
 * attribute names a key in the pack's settings (the environment variable
 * {@code MAGID_PLUGIN_MAGID__OLLAMA__PACK_<NAME>}, a {@code -D} property or the pack's settings file), and the key goes
 * to the Ollama server as {@code Authorization: Bearer <key>}. A name that isn't set is taken for a key pasted into the
 * story: the tag refuses it loudly, unless the risk attribute says {@code tRuEeE!} on a dev server.
 * <p>
 * A key is bound to one host: its value is {@code <host>;<key>}, and without a host it is a key for ollama.com. It is
 * given out only for a {@code url} on that host, so the keys here are set for the fake server's host,
 * {@code 127.0.0.1}. A key travels over {@code https} only, except to this machine ({@code localhost},
 * {@code 127.0.0.1}, {@code [::1]}), which is how the fake server may speak {@code http}.
 * </p>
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
    /** Set: the fake server answers a chat with a redirect to this address. */
    private volatile String redirectChatsTo;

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
        if (redirectChatsTo != null && path.equals("/api/chat")) {
            exchange.getResponseHeaders().add("Location", redirectChatsTo);
            exchange.sendResponseHeaders(307, -1);
            exchange.close();
            return;
        }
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
        settings.put("OLLAMA_CLOUD", "127.0.0.1;secret-123");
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
        configure(true, Map.of("api-key", "127.0.0.1;sk-pasted-key", RISK, "tRuEeE!"));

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
        settings.put("OLLAMA_CLOUD", "127.0.0.1;secret-123");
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

    // ─── a key is bound to one host: checkAndSetApiKey ──────────────────────

    /** The headers for {@code <olla-config url api-key="KEY">}, with the setting {@code KEY} = {@code value}. */
    private Map<String, String> headers(String value, String configUrl) {
        settings.put("KEY", value);
        return ApiKey.checkAndSetApiKey(context(false), element(Map.of("api-key", "KEY")), configUrl);
    }

    private TagException refusal(String value, String configUrl) {
        return assertThrows(TagException.class, () -> headers(value, configUrl));
    }

    @Test
    void aKeyGoesToItsOwnHostWithoutTheHostPart() {
        assertEquals(Map.of("Authorization", "Bearer VerySecret123"),
                headers("alice-page.com;VerySecret123", "https://alice-page.com"));
    }

    @Test
    void aKeyWithoutAHostIsAKeyForOllamaCom() {
        assertEquals(Map.of("Authorization", "Bearer VerySecret123"), headers("VerySecret123", "https://ollama.com"));
    }

    @Test
    void aKeyWithoutAHostIsRefusedOnAnotherHost() {
        refusal("VerySecret123", "https://alice-page.com");
    }

    @Test
    void aKeyIsRefusedOnAnotherHostThanItsOwn() {
        refusal("alice-page.com;VerySecret123", "https://bob-page.com");
    }

    @Test
    void aSubDomainIsAnotherHost() {
        refusal("alice-page.com;VerySecret123", "https://api.alice-page.com");
    }

    @Test
    void aHostThatStartsWithTheKeysHostIsAnotherHost() {
        refusal("VerySecret123", "https://ollama.com.evil.net");
    }

    @Test
    void aHostThatEndsWithTheKeysHostIsAnotherHost() {
        refusal("VerySecret123", "https://evil-ollama.com");
    }

    @Test
    void theKeysHostAsTheUrlsUserIsAnotherHost() {
        refusal("VerySecret123", "https://ollama.com@evil.net/");
    }

    @Test
    void theKeysHostInTheUrlsPathIsAnotherHost() {
        refusal("VerySecret123", "https://evil.net/ollama.com");
    }

    @Test
    void hostsAreComparedWithoutRegardToCase() {
        assertEquals(Map.of("Authorization", "Bearer VerySecret123"),
                headers("Alice-Page.com;VerySecret123", "https://ALICE-page.COM/v1"));
    }

    @Test
    void anyPortAndPathOfTheHostIsTheHost() {
        assertEquals(Map.of("Authorization", "Bearer VerySecret123"),
                headers("alice-page.com;VerySecret123", "https://alice-page.com:8443/ollama"));
    }

    @Test
    void aKeyMayContainSemicolons() {
        assertEquals(Map.of("Authorization", "Bearer Very;Secret;123"),
                headers("alice-page.com;Very;Secret;123", "https://alice-page.com"));
    }

    @Test
    void theRefusalNamesTheKeyAndBothHosts() {
        String message = refusal("alice-page.com;VerySecret123", "https://bob-page.com").getMessage();

        assertAll(
                () -> assertTrue(message.contains("`KEY`"), message),
                () -> assertTrue(message.contains("alice-page.com"), message),
                () -> assertTrue(message.contains("bob-page.com"), message));
    }

    @Test
    void theRefusalDoesNotRepeatTheKey() {
        String message = refusal("alice-page.com;VerySecret123", "https://bob-page.com").getMessage();

        assertFalse(message.contains("VerySecret123"), "the message goes to logs and pages: " + message);
    }

    // ─── https only, except to this machine ─────────────────────────────────

    @Test
    void aKeyIsNotSentOverHttpToAnotherMachine() {
        assertTrue(refusal("alice-page.com;VerySecret123", "http://alice-page.com").getMessage().contains("API KEY NOT SENT"));
    }

    @Test
    void aKeyForOllamaComIsNotSentOverHttp() {
        refusal("VerySecret123", "http://ollama.com");
    }

    @Test
    void theHttpRefusalDoesNotRepeatTheKey() {
        String message = refusal("alice-page.com;VerySecret123", "http://alice-page.com").getMessage();

        assertFalse(message.contains("VerySecret123"), "the message goes to logs and pages: " + message);
    }

    @Test
    void aKeyGoesToLocalhostOverHttp() {
        assertEquals(Map.of("Authorization", "Bearer VerySecret123"),
                headers("localhost;VerySecret123", "http://localhost:11434"));
    }

    @Test
    void aKeyGoesToTheLoopbackAddressOverHttp() {
        assertEquals(Map.of("Authorization", "Bearer VerySecret123"),
                headers("127.0.0.1;VerySecret123", "http://127.0.0.1:11434"));
    }

    @Test
    void aKeyGoesToTheIpv6LoopbackAddressOverHttp() {
        assertEquals(Map.of("Authorization", "Bearer VerySecret123"),
                headers("[::1];VerySecret123", "http://[::1]:11434"));
    }

    @Test
    void anotherIpv6AddressIsAnotherMachine() {
        refusal("[2001:db8::1];VerySecret123", "http://[2001:db8::1]:11434");
    }

    @Test
    void aHostThatStartsWithLocalhostIsAnotherMachine() {
        refusal("localhost.evil.net;VerySecret123", "http://localhost.evil.net");
    }

    @Test
    void theSchemeIsReadWithoutRegardToCase() {
        assertEquals(Map.of("Authorization", "Bearer VerySecret123"),
                headers("alice-page.com;VerySecret123", "HTTPS://alice-page.com"));
    }

    // ─── a malformed setting or url ─────────────────────────────────────────

    @Test
    void anEmptyHostIsMisconfigured() {
        assertTrue(refusal(";VerySecret123", "https://ollama.com").getMessage().contains("API KEY MISCONFIGURED"));
    }

    @Test
    void anEmptyKeyIsMisconfigured() {
        assertTrue(refusal("alice-page.com;", "https://alice-page.com").getMessage().contains("API KEY MISCONFIGURED"));
    }

    @Test
    void aHostWithASchemeIsMisconfigured() {
        assertTrue(refusal("https://alice-page.com;VerySecret123", "https://alice-page.com").getMessage()
                .contains("API KEY MISCONFIGURED"));
    }

    @Test
    void aHostWithAPortIsMisconfigured() {
        assertTrue(refusal("alice-page.com:443;VerySecret123", "https://alice-page.com").getMessage()
                .contains("API KEY MISCONFIGURED"));
    }

    @Test
    void aHostWithAPathIsMisconfigured() {
        assertTrue(refusal("alice-page.com/v1;VerySecret123", "https://alice-page.com").getMessage()
                .contains("API KEY MISCONFIGURED"));
    }

    @Test
    void theMisconfigurationMessageDoesNotRepeatTheValue() {
        String message = refusal("https://alice-page.com;VerySecret123", "https://alice-page.com").getMessage();

        assertFalse(message.contains("VerySecret123"), "the message goes to logs and pages: " + message);
    }

    @Test
    void aUrlWithoutASchemeIsRefused() {
        refusal("VerySecret123", "ollama.com");
    }

    @Test
    void aUrlThatIsNoHttpAddressIsRefused() {
        refusal("VerySecret123", "file:///ollama.com");
    }

    @Test
    void anApiKeysTextDoesNotShowTheKey() {
        assertFalse(new ApiKey.ApiKeyRecord("alice-page.com", "VerySecret123").toString().contains("VerySecret123"));
    }

    // ─── nothing leaves the server ──────────────────────────────────────────

    @Test
    void aKeyForAnotherHostIsNeverSentToTheServer() {
        settings.put("OLLAMA_CLOUD", "secret-123");   // no host: a key for ollama.com, and the url is the fake server's

        assertThrows(TagException.class, () -> configure(false, Map.of("api-key", "OLLAMA_CLOUD")));

        assertTrue(seen.isEmpty(), "requests: " + seen);
    }

    @Test
    void aKeyWrittenIntoTheStoryIsBoundToItsHostToo() {
        assertThrows(TagException.class, () -> configure(true, Map.of("api-key", "sk-pasted-key", RISK, "tRuEeE!")));
    }

    @Test
    void aRedirectToAnotherServerDoesNotCarryTheKey() throws IOException {
        List<Seen> elsewhere = new CopyOnWriteArrayList<>();
        HttpServer other = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        other.createContext("/", exchange -> {
            elsewhere.add(new Seen(exchange.getRequestURI().getPath(), exchange.getRequestHeaders().getFirst("Authorization")));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        other.start();
        try {
            redirectChatsTo = "http://localhost:" + other.getAddress().getPort() + "/api/chat";
            settings.put("OLLAMA_CLOUD", "127.0.0.1;secret-123");
            configure(false, Map.of("api-key", "OLLAMA_CLOUD"));

            try {
                chatOnce();
            } catch (RuntimeException expected) {
                // a redirect is no answer: the chat fails
            }

            // asked once, or once more per retry: a redirect is a failed request
            assertEquals(List.of("Bearer secret-123"), authorizationsOf("/api/chat").stream().distinct().toList(),
                    "precondition: the chat was asked, with the key");
            assertTrue(elsewhere.stream().allMatch(request -> request.authorization() == null), "the other server got: " + elsewhere);
        } finally {
            other.stop(0);
        }
    }
}

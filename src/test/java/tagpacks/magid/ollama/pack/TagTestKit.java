package tagpacks.magid.ollama.pack;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.zarterstein.magid.api.access.AccessLevel;
import com.zarterstein.magid.api.access.Caller;
import com.zarterstein.magid.api.access.CallerStash;
import com.zarterstein.magid.api.expressions.EvaluatorInterface;
import com.zarterstein.magid.api.packs.PluginPropsInterface;
import com.zarterstein.magid.api.packs.PluginResources;
import com.zarterstein.magid.api.som.StoryObjectModel;
import com.zarterstein.magid.api.streams.TagStream;
import com.zarterstein.magid.api.streams.TagStreams;
import com.zarterstein.magid.api.symbols.SymbolPinax;
import com.zarterstein.magid.api.tags.StoryObjectStash;
import com.zarterstein.magid.api.tags.TagContext;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagNode;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * What a tag's test needs around the tag: a fake Ollama server and a story to run in.
 * <p>
 * The server ({@link HttpServer}, on a free local port) has one model, {@code m}, with the {@link #capabilities} the
 * test gives it. It answers a chat with {@link #chatAnswer} (word by word, {@link #tokens}, when the request asks for
 * a stream) and a decision request with {@link #decisionAnswers}, and records the requests' bodies. The story is a
 * {@link TagContext} whose symbols, narrated texts and stream the test can read.
 * </p>
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (agentic implementation)
 */
final class TagTestKit {

    static final ObjectMapper JSON = new ObjectMapper();

    /** Objects in a map: both the session's stash and the caller's. */
    static final class MapStash implements StoryObjectStash, CallerStash {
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

    /** An open stream that records what it is given, and lets a test wait for its end. */
    static final class RecordingStream implements TagStream {
        final List<String> appended = new CopyOnWriteArrayList<>();
        volatile String warmUp;
        volatile String doneWith;
        volatile String failedWith;
        private final CountDownLatch ended = new CountDownLatch(1);

        @Override public String id() { return "s1"; }
        @Override public boolean isOpen() { return ended.getCount() > 0; }
        @Override public boolean isCancelled() { return false; }
        @Override public void warmUp(String text) { warmUp = text; }
        @Override public void append(String text) { appended.add(text); }
        @Override public void done(String wholeText) { doneWith = wholeText; ended.countDown(); }
        @Override public void fail(String fallback) { failedWith = fallback; ended.countDown(); }

        /** Waits until the stream is done or failed. @return {@code false} if it is still open after five seconds */
        boolean awaitEnd() throws InterruptedException {
            return ended.await(5, TimeUnit.SECONDS);
        }
    }

    /** No expressions: every text is taken as it stands. */
    private static final EvaluatorInterface PLAIN_TEXT = new EvaluatorInterface() {
        @Override public boolean isEnabled() { return false; }
        @Override public boolean hasExpressions(String text) { return false; }
        @Override public String evaluate(String text) { return text; }
        @Override public Object run(String script) { return script; }
    };

    // ─── the fake server ─────────────────────────────────────────────────────

    /** What the server says the model {@code m} can do. */
    List<String> capabilities = List.of("completion");
    /** The model's parameters as its card lists them, one {@code name value} per line. */
    String parameters = "";
    /** The text of the model's chat answer. */
    String chatAnswer = "{}";
    /** A streamed chat answer's pieces; empty for {@link #chatAnswer} in one piece. */
    List<String> tokens = List.of();
    /** Why the model's chat answer ended: {@code stop}, or {@code length} for one that was cut off. */
    String doneReason = "stop";
    /** The HTTP status of a chat; not 200 for a failing server. */
    int chatStatus = 200;
    /** The answers of a decision request, as the JSON object under {@code answers}. */
    String decisionAnswers = "{}";
    /** The HTTP status of a decision request. */
    int decisionStatus = 200;
    /** The bodies of the chat and the decision requests the server got. */
    final List<String> chatBodies = new CopyOnWriteArrayList<>();
    final List<String> decisionBodies = new CopyOnWriteArrayList<>();

    // ─── the story ───────────────────────────────────────────────────────────

    final MapStash story = new MapStash();
    final Map<String, Object> symbols = new HashMap<>();
    /** The texts tags narrated. */
    final List<String> narrated = new ArrayList<>();
    /** Whether the Magid server is a dev server. */
    boolean devMode = false;
    /** The stream a tag gets when it opens one; {@code null} for a client that takes no streamed texts. */
    RecordingStream stream = null;
    final TagContext context;

    private final HttpServer server;

    TagTestKit() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::serve);
        server.start();
        context = context();
    }

    void stop() {
        server.stop(0);
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void serve(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        int status = 200;
        String contentType = "application/json";
        String body;
        switch (path) {
            case "/api/tags" -> body = "{\"models\":[{\"name\":\"m:latest\",\"model\":\"m:latest\"}]}";
            case "/api/show" -> body = JSON.writeValueAsString(Map.of("capabilities", capabilities, "parameters", parameters));
            case "/api/chat" -> {
                chatBodies.add(requestBody);
                status = chatStatus;
                if (status != 200) {
                    body = "{\"error\":\"the fake server fails\"}";
                } else if (JSON.readTree(requestBody).path("stream").asBoolean(false)) {
                    contentType = "application/x-ndjson";
                    body = streamedAnswer();
                } else {
                    body = JSON.writeValueAsString(Map.of("model", "m", "done", true, "done_reason", doneReason,
                            "prompt_eval_count", 1, "eval_count", 1,
                            "message", Map.of("role", "assistant", "content", chatAnswer)));
                }
            }
            case "/v1/systemone" -> {
                decisionBodies.add(requestBody);
                status = decisionStatus;
                body = status != 200 ? "{\"error\":\"the fake server fails\"}"
                        : "{\"model\":\"m\",\"answers\":" + decisionAnswers + ",\"usage\":{\"input_tokens\":1,\"output_tokens\":0}}";
            }
            default -> body = "{}";
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /** The chat answer as Ollama streams it: a line per piece, then the closing line. */
    private String streamedAnswer() throws IOException {
        StringBuilder lines = new StringBuilder();
        for (String token : tokens.isEmpty() ? List.of(chatAnswer) : tokens) {
            lines.append(JSON.writeValueAsString(Map.of("model", "m", "done", false,
                    "message", Map.of("role", "assistant", "content", token)))).append('\n');
        }
        lines.append(JSON.writeValueAsString(Map.of("model", "m", "done", true, "done_reason", doneReason,
                "prompt_eval_count", 1, "eval_count", 1,
                "message", Map.of("role", "assistant", "content", "")))).append('\n');
        return lines.toString();
    }

    /** The last chat request's body. */
    JsonNode lastChat() throws IOException {
        return JSON.readTree(chatBodies.get(chatBodies.size() - 1));
    }

    /** The last decision request's body. */
    JsonNode lastDecision() throws IOException {
        return JSON.readTree(decisionBodies.get(decisionBodies.size() - 1));
    }

    // ─── the story's context ─────────────────────────────────────────────────

    private TagContext context() {
        MapStash callers = new MapStash();
        Caller caller = new Caller() {
            @Override public AccessLevel level() { return AccessLevel.USER; }
            @Override public String pseudonymousId() { return "test-id"; }
            @Override public Optional<Locale> locale() { return Optional.empty(); }
            @Override public boolean inGroup(String group) { return false; }
            @Override public CallerStash stash() { return callers; }
        };
        ClassLoader loader = TagTestKit.class.getClassLoader();
        SymbolPinax pinax = (SymbolPinax) Proxy.newProxyInstance(loader, new Class<?>[]{SymbolPinax.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "set" -> { symbols.put((String) args[0], args[1]); yield null; }
                    case "has" -> symbols.containsKey((String) args[0]);
                    case "get" -> symbols.get((String) args[0]);
                    case "getString" -> symbols.containsKey((String) args[0]) ? String.valueOf(symbols.get((String) args[0]))
                            : args.length > 1 ? args[1] : "";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        StoryObjectModel som = (StoryObjectModel) Proxy.newProxyInstance(loader, new Class<?>[]{StoryObjectModel.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "narrate" -> { narrated.add(String.valueOf(args[0])); yield null; }
                    case "currentSceneId" -> "hall";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return (TagContext) Proxy.newProxyInstance(loader, new Class<?>[]{TagContext.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "stash" -> story;
                    case "caller" -> caller;
                    case "pluginProps" -> PluginPropsInterface.NONE;
                    case "pluginResources" -> PluginResources.NONE;
                    case "isDevMode" -> devMode;
                    case "isEnabled" -> args[0] != null && java.util.Set.of("yes", "true", "1", "enabled")
                            .contains(((String) args[0]).strip().toLowerCase(java.util.Locale.ROOT));
                    case "hasProcessingType" -> false;
                    case "evaluator" -> PLAIN_TEXT;
                    case "symbols" -> pinax;
                    case "som" -> som;
                    case "streams" -> stream == null ? TagStreams.NONE : (TagStreams) () -> stream;
                    case "blockName" -> "action";
                    default -> null;
                });
    }

    // ─── elements and tags ───────────────────────────────────────────────────

    /** An element without text. */
    static TagElement element(String name, Map<String, String> attributes, TagElement... children) {
        return element(name, attributes, "", children);
    }

    /**
     * An element as the engine hands it to a tag.
     *
     * @param name       its full name, e.g. {@code olla-select}
     * @param attributes its attributes
     * @param text       its text
     * @param children   its child elements
     */
    static TagElement element(String name, Map<String, String> attributes, String text, TagElement... children) {
        String localName = name.substring(name.indexOf('-') + 1);
        List<TagNode> nodes = new ArrayList<>(List.of(children));
        return (TagElement) Proxy.newProxyInstance(TagTestKit.class.getClassLoader(), new Class<?>[]{TagElement.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "name" -> name;
                    case "localName" -> localName;
                    case "hasAttribute" -> attributes.containsKey((String) args[0]);
                    case "attribute" -> attributes.getOrDefault((String) args[0], "");
                    case "attributeNames" -> attributes.keySet();
                    case "text" -> text;
                    case "children" -> new ArrayList<>(nodes);
                    case "toString" -> "<" + name + ">";
                    default -> null;
                });
    }

    /**
     * Runs {@code <olla-cfg>} for the fake server, without retries (a failing server fails at once).
     *
     * @param model      the model's name on the server: {@code m} is there, any other name is not
     * @param attributes more attributes: {@code id}, {@code guideline}, …
     * @return the model's status, as the tag left it
     */
    String configure(String model, Map<String, String> attributes) {
        Map<String, String> all = new LinkedHashMap<>(attributes);
        all.put("url", url());
        all.put("model", model);
        all.put("max-retries", "0");
        TagElement config = element("olla-cfg", all);
        CfgTag tag = new CfgTag();
        tag.bind(config, context);
        tag.process(config, "action");
        return Utilities.getModelAttribute(context, all.getOrDefault("id", ""), Constants.STATUS_ATTR);
    }

    /** {@link #configure(String, Map)} for the model {@code m} as the default model. */
    String configure() {
        return configure("m", Map.of());
    }
}

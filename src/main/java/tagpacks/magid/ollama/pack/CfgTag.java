package tagpacks.magid.ollama.pack;

import com.zarterstein.magid.api.tags.*;
import dev.langchain4j.model.ollama.*;
import tagpacks.magid.ollama.pack.utilities.ApiKey;
import tagpacks.magid.ollama.pack.utilities.Utilities;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.zarterstein.magid.api.tags.AttributeRequired.YES;
import static com.zarterstein.magid.api.tags.AttributeType.DECIMAL;
import static com.zarterstein.magid.api.tags.AttributeType.DURATION;
import static com.zarterstein.magid.api.tags.AttributeType.INTEGER;
import static com.zarterstein.magid.api.tags.AttributeType.ONE_OF;
import static com.zarterstein.magid.api.tags.AttributeType.SWITCH;
import static com.zarterstein.magid.api.tags.AttributeType.URL;
import static com.zarterstein.magid.api.tags.AttributeUse.DEFINES;
import static com.zarterstein.magid.api.tags.AttributeUse.WRITES;

/**
 * {@code <olla-cfg url="…" model="…" [id="…"] [guideline="…"] [stash-in="story|caller"] [timeout="…"]
 * [max-retries="…"] [temperature="…"] [api-key="…"] [required="yes|no"] [receiver="…"]/>}: configures an Ollama model (a chat model and its streaming twin, a decision
 * model, or both, as the server says the model can) and keeps it where the other tags find it ({@link Utilities}).
 * <ul>
 *   <li>{@code url}: the Ollama server, e.g. {@code http://localhost:11434} (required);</li>
 *   <li>{@code model}: the model's name, e.g. {@code llama3} (required);</li>
 *   <li>{@code id}: a name for this configuration, which {@code <olla-reply model-id="…">} picks; without it, the
 *   default model;</li>
 *   <li>{@code guideline}: what every request to this model is told first, before the persona (e.g. "do not use
 *   markdown");</li>
 *   <li>{@code stash-in}: {@code story} (the default: the session's stash, gone when the session ends or the story
 *   reloads) or {@code caller} (the caller's stash: it follows the user from session to session);</li>
 *   <li>{@code timeout}: how long a request to the model may take, e.g. {@code 2s}, {@code 500ms}, {@code 1m}, a bare
 *   number of milliseconds or ISO-8601 ({@code PT2S}; {@link Utilities#parseDuration}); without it, the pack's
 *   setting {@value Constants#CFGK_QUERY_TIMEOUT} ({@link Utilities#defaultTimeout}; the pack ships 2000 ms), else
 *   15 s; a value in none of these forms is logged and that default used. Both
 *   models get it. A reply that runs out of time shows its {@code fallback}: a streamed one ends as failed, an
 *   unstreamed one prints the fallback in place of the answer. For a streamed reply the limit
 *   may cover only the wait for the model's first words, not the whole answer; the server's
 *   {@code magid.streams.timeout} still ends any stream that stays open too long. Keep it generous: the first
 *   request after a pause loads the model, which can take seconds by itself.</li>
 *   <li>{@code max-retries}: how often a failed request is sent again, a whole number; without it, the pack's setting
 *   {@value Constants#CFGK_QUERY_MAX_RETRIES} ({@code MAGID_PLUGIN_MAGID__OLLAMA__PACK_QUERY__MAX__RETRIES};
 *   {@link Utilities#defaultMaxRetries}), else 2; a value that isn't a whole number is ignored. It is the only retry in the pack: the value goes to
 *   langchain4j's {@code maxRetries} of the chat model and the decision model, which send a request up to
 *   {@code max-retries + 1} times, waiting about 0.5 s, then 0.75 s, and so on (±20 %) between attempts.
 *   <b>The streaming twin doesn't get it</b> ({@code OllamaStreamingChatModel} has no {@code maxRetries}), so a
 *   streamed {@code <olla-reply>} is never sent again and shows its {@code fallback} on the first failure.
 *   langchain4j retries every failure but the ones it takes for final: a request the server refused (401, 403, 404,
 *   another 4xx) or a server name that doesn't resolve fails at once; no answer (a refused connection, a timeout), a
 *   server error (5xx) and 429 are tried again. An answer that arrived is never asked again, however unusable
 *   (invalid JSON, outside the schema; the pack checks it after langchain4j returns): the tag treats it as any other
 *   miss. Each attempt has the whole {@code timeout}, so a model that doesn't answer keeps the story waiting up to
 *   {@code (max-retries + 1) × timeout}, plus the waits.</li>
 *   <li>{@code temperature}: how freely the model words its replies, a number from 0 up: 0 gives the most likely
 *   answer every time, higher values more varied ones (Ollama's own default is 0.8). Without it, the model keeps its own
 *   temperature: its Modelfile's, else Ollama's. A value that isn't such a number is logged, and the model gets the
 *   temperature it was shipped with ({@link #getTemperature}). It is for
 *   {@code <olla-reply>}, which may set its own for one reply; the decision tags always ask at temperature 0;</li>
 *   <li>{@code api-key}: the <b>name</b> of the key a hosted Ollama needs, never the key itself; see "API keys"
 *   below;</li>
 *   <li>{@code required}: on (Magid's yes/no rule: {@code yes}, {@code true}, …) for a story that can't run without
 *   this model: if the model is {@link Constants.ModelStatus#NOT_FOUND} or
 *   {@link Constants.ModelStatus#GENERIC_ERROR}, the tag stops the story and says why. Off (the default), the story
 *   goes on and its replies show their fallbacks;</li>
 *   <li>{@code receiver}: a symbol that gets the model's status, a {@link Constants.ModelStatus} name ({@code OK},
 *   {@code OK_STREAMING}, {@code DECISION_ONLY}, {@code OK_STREAMING_AND_DECISION}, {@code NOT_FOUND},
 *   {@code GENERIC_ERROR}), so the story can act on it, e.g.
 *   {@code <if really="$({clerk-status} == 'NOT_FOUND')">}.</li>
 * </ul>
 * <p>
 * <b>Is the model there?</b> The tag first asks the server which models it has (once per server and session;
 * {@code <olla-reset-model-info>} asks again: {@link Utilities#determineAvailableModels}). If the server has the
 * model, the tag builds it and its streaming twin (the same server and model, which {@code <olla-reply>} streams with when the client takes streamed texts) and sets
 * the status {@link Constants.ModelStatus#OK_STREAMING}. If not, or if the server can't be reached, it builds nothing
 * and sets {@link Constants.ModelStatus#NOT_FOUND}: the story goes on, and every {@code <olla-reply>} to this model
 * shows its {@code fallback}. A model id that no {@code <olla-cfg>} ever set up is the author's error instead:
 * {@code <olla-reply>} stops the story for it.
 * A server that failed {@code per-url-attempts} polls in a row isn't asked again until {@code wait-till-revive-url-ms}
 * has passed: its models are {@code NOT_FOUND} at once, so a story whose Ollama is down doesn't wait for every tag
 * ({@link ServerWideConfig}, {@link Utilities#determineOllamaUrl}; {@code <olla-reset-model-info>} always asks).
 * </p>
 * <p>
 * The status and the guideline are kept in the session's stash whatever {@code stash-in} says ({@link Utilities}).
 * The models are built when the tag runs: a model kept in the caller's stash keeps its timeout until an
 * {@code <olla-cfg>} with the same id runs again; in a new session it needs that run anyway, for its status.
 * </p>
 * An action tag ({@code <on-entry>}, an action): in a description it is skipped, as it prints nothing.
 *
 * <h2>API keys</h2>
 * <p>
 * A local Ollama ({@code http://localhost:11434}) needs no key: leave {@code api-key} out. A hosted one (Ollama's cloud,
 * {@code https://ollama.com}, or an Ollama behind a gateway that checks a bearer token) needs one for every chat and
 * decision. A story is text that is served, copied, committed and shared, so it never holds the key: {@code api-key}
 * names a key, and the server looks the name up in the pack's settings when the tag runs
 * ({@link ApiKey#checkAndSetApiKey}).
 * </p>
 * <p>
 * <b>Where the server finds the key.</b> In the pack's settings ({@code TagContext.pluginProps()}), under the key
 * {@code magid.plugin.magid-ollama-pack.<name>}, in Magid's usual order:
 * </p>
 * <ol>
 *   <li>a system property: {@code -Dmagid.plugin.magid-ollama-pack.ollama-cloud=…};</li>
 *   <li>the environment variable named after that key (upper case, {@code -} becomes {@code __}, {@code .} becomes
 *   {@code _}): for the name {@code ollama-cloud}, {@code MAGID_PLUGIN_MAGID__OLLAMA__PACK_OLLAMA__CLOUD}. This is
 *   the place for a key: the server's environment, e.g. a git-ignored {@code .env} that {@code magid start} and
 *   Magid's dev Docker setup pass to the server, or a secret your host injects;</li>
 *   <li>the pack's settings files, all named {@code magid-ollama-pack.properties}: the operator's, next to the pack in
 *   the server's plugin directory; on a dev server, a dev entry's; then the pack's own defaults inside its jar. Fine
 *   for settings such as {@code max-retries}, wrong for a key (see below).</li>
 * </ol>
 * <p>
 * Because every name is looked up under the pack's own prefix, a story can only ever reach
 * {@code MAGID_PLUGIN_MAGID__OLLAMA__PACK_*} variables: {@code api-key="AWS_SECRET_ACCESS_KEY"} looks for
 * {@code MAGID_PLUGIN_MAGID__OLLAMA__PACK_AWS_SECRET_ACCESS_KEY}, never for the server's own secrets.
 * </p>
 * <p>
 * <b>A key belongs to one host.</b> The value is {@code <host>;<key>}: {@code alice-page.com;0123abcd...}. It is split
 * at the first {@code ;} (a host can't contain one, a key may). A value without {@code ;} is a key for
 * {@code ollama.com}. The key is given out only when this tag's {@code url} is on that host; otherwise the tag stops
 * with "API KEY NOT SENT" and nothing is sent, so a story can't send the server's key to a server of its author's.
 * </p>
 * <ul>
 *   <li>The host is a bare host name or IP address: no {@code https://}, no port, no path. One key has one host;
 *   another server gets another key.</li>
 *   <li>Hosts are compared whole, without regard to case: {@code api.alice-page.com}, {@code alice-page.com.evil.net}
 *   and {@code https://alice-page.com@evil.net/} are other hosts. Any port and path of the host are the host.</li>
 *   <li>An empty host, an empty key or a host that is more than a host stops the tag with "API KEY MISCONFIGURED";
 *   so does a {@code url} that is no http(s) address. No message repeats the value.</li>
 *   <li><b>{@code https} only.</b> A {@code url} with {@code http://} and an {@code api-key} stops the tag with "API KEY
 *   NOT SENT": over http anyone on the way could read the key. The exception is this machine itself,
 *   {@code http://localhost}, {@code http://127.0.0.1} and {@code http://[::1]} (a local Ollama or gateway that wants
 *   a key; an IPv6 address is written in brackets, in the {@code url} and as the key's host: {@code [::1];<key>}).</li>
 * </ul>
 * <p><b>Example.</b> The keys in the server's environment, here through its {@code .env}:</p>
 * <pre>{@code
 * # .env next to the server: git-ignored, never committed
 * MAGID_PLUGIN_MAGID__OLLAMA__PACK_OLLAMA__CLOUD=0123abcd...                  # no host: for ollama.com
 * MAGID_PLUGIN_MAGID__OLLAMA__PACK_ALICE__KEY=alice-page.com;4567efgh...      # for alice-page.com only
 * }</pre>
 * <p>and in the story, a hosted model for the replies beside a local one for the decisions:</p>
 * <pre>{@code
 * <olla-cfg url="https://ollama.com" model="gpt-oss:20b" id="clerk" api-key="ollama-cloud" timeout="30s"/>
 * <olla-cfg url="http://localhost:11434" model="qwen3.5:4b" id="judge"/>
 * }</pre>
 * <p>
 * Several {@code <olla-cfg>}s, and several stories, may use the same name; a second hosted account is a second name
 * ({@code api-key="team-b"} → {@code MAGID_PLUGIN_MAGID__OLLAMA__PACK_TEAM__B}).
 * </p>
 * <p>
 * <b>What is sent.</b> {@code Authorization: Bearer <key>} with every request of that configuration's models: the
 * chat model, its streaming twin and the decision model. The questions which models the server has and what they can
 * do go without it ({@code /api/tags}, {@code /api/show}: ollama.com answers them without a key; checked 2026-12-03).
 * </p>
 * <p>
 * <b>When it goes wrong.</b> A name that the settings don't have stops the story with "POSSIBLE API KEY LEAKAGE!": a
 * name that resolves to nothing is most likely a key pasted into the story. The message never repeats the attribute's
 * value, and nothing is sent. A key the server rejects (401, 403) is not retried (langchain4j takes a refusal for
 * final, whatever {@code max-retries} says): the request fails, and {@code <olla-reply>} shows its {@code fallback}.
 * </p>
 * <p>
 * <b>A key in the story, for a quick local test only.</b> On a dev server ({@code magid.dev}) a key may stand in the
 * attribute itself if the tag also says
 * {@code i-know-that-i-might-leak-api-key-publicly-and-i-am-willing-to-take-the-risk="tRuEeE!"}, spelled exactly so.
 * Every run logs a loud warning; anywhere else the tag refuses. Treat such a key as public: revoke it when the test is
 * done. A named key wins over it (with a warning to delete the attribute).
 * </p>
 * <p><b>Do</b></p>
 * <ul>
 *   <li>keep keys in the server's environment, a git-ignored {@code .env}, or your host's secret store;</li>
 *   <li>give each key a name that says whose it is ({@code ollama-cloud}, {@code team-b}) and reuse that name;</li>
 *   <li>use a separate key per server (dev, staging, live), with a spending limit at the provider;</li>
 *   <li>revoke a key at once if it ever appeared in a story, a log, a commit or a chat.</li>
 * </ul>
 * <p><b>Don't</b></p>
 * <ul>
 *   <li>paste a key into a story, a reference ({@code ^…}) or a symbol: a symbol can be printed, and stories are
 *   served to players and copied by authors;</li>
 *   <li>put a key into a file that is committed or shipped: the server's {@code magid.properties}, a
 *   {@code magid-ollama-pack.properties} in a repository, or the pack's own defaults, which anyone with the jar can
 *   read;</li>
 *   <li>commit a story that carries the risk attribute, or use it on a server that others can reach.</li>
 * </ul>
 * <p>
 * <b>Limits.</b> The guard protects keys from stories, not from code: any tagpack is Java the server trusts, and can
 * read the environment. A story can still spend a key at the key's own host: an author who may write stories on your
 * server can name your key in a story of theirs (set a spending limit).
 * </p>
 *
 * @author Mark-Marion Gondelman (Creator)
 * @author JavaDocs: Claude Code (Model: claude-opus-5-5)
 * @author Refactoring: Claude Code (agentic refactoring)
 */
@MagidXmlTag(target = "cfg", types = {SemanticType.DYNAMIC_GENERATOR})
@MagidAttribute(name = "url", required = YES, type = URL, description = "The Ollama server, e.g. http://localhost:11434")
@MagidAttribute(name = "model", required = YES, description = "The model's name on that server, e.g. llama3")
@MagidAttribute(name = "id", refersTo = "model", use = DEFINES,
                description = "The name other tags use for this model; without it, the default model")
@MagidAttribute(name = "guideline", description = "What every request to this model is told first")
@MagidAttribute(name = "stash-in", type = ONE_OF, values = {"story", "caller"}, defaultValue = "story",
                description = "Keep the model for this story, or for the player from session to session")
@MagidAttribute(name = "timeout", type = DURATION,
                description = "How long a request may take, e.g. 2s, 500ms or 1m; without it, the pack's setting")
@MagidAttribute(name = "max-retries", type = INTEGER,
                description = "How often a failed request is sent again; without it, the pack's setting")
@MagidAttribute(name = "temperature", type = DECIMAL,
                description = "How freely the model words its replies, from 0 up; without it, the model's own")
@MagidAttribute(name = "api-key", refersTo = StoryNames.SETTING,
                description = "The name of the server's setting that holds the key, never the key itself")
@MagidAttribute(name = "required", type = SWITCH, defaultValue = "no",
                description = "Stop the story if the model can't be used")
@MagidAttribute(name = "receiver", refersTo = StoryNames.SYMBOL, use = WRITES, evaluated = false,
                description = "A symbol that gets the model's status, e.g. OK or NOT_FOUND")
public class CfgTag extends MagidTag {
    private static final Logger logger = Logger.getLogger(CfgTag.class.getName());
    /**
     * Checks that the server has the model; if it does, builds the model and keeps it where {@code stash-in} says.
     * Keeps its status and guideline in the session's stash either way.
     *
     * @return no text
     * @throws MissingTagAttributeException if {@code model} or {@code url} is missing
     * @throws BadTagAttributeException     if {@code stash-in} is neither {@code story} nor {@code caller}, or {@code id}
     *                                      starts with a place ({@code caller:}, {@code story:})
     */
    @Override
    public Map<String, String> process(TagElement element, String context) {

        Map<String, String> apiKeyMap = new HashMap<>();
        String url = getAttributeAsString("url");
        if ( element.hasAttribute("api-key")) {
            apiKeyMap = ApiKey.checkAndSetApiKey(tagContext, element, url);
        }
        if ( !element.hasAttribute("model")) {
            throw new MissingTagAttributeException(element, "model", "the model's name, e.g. llama3");
        }
        if ( !element.hasAttribute("url")) {
            throw new MissingTagAttributeException(element, "url", "the Ollama server, e.g. http://localhost:11434");
        }
        int maxRetries = Utilities.defaultMaxRetries(tagContext);
        if ( element.hasAttribute("max-retries") ) {
            try  {
                maxRetries = Integer.parseInt(getAttributeAsString("max-retries"));
            } catch (NumberFormatException _) {}
        }

        String where = Utilities.stashPrefix(getAttributeAsString("stash-in"));
        if ( where == null ) {
            throw new BadTagAttributeException(element, "stash-in", "if it is set, it must be `story` (the default) or `caller`");
        }
        String modelMagidId = getAttributeAsString("id");
        if ( Utilities.hasStashPrefix(modelMagidId) ) {
            throw new BadTagAttributeException(element, "id", "say where the model lives with `stash-in`, not in its id");
        }
        Duration timeoutDuration = Duration.ofMillis(Utilities.defaultTimeout(tagContext));
        String timeout = getAttributeAsString("timeout");
        if ( !timeout.isEmpty() ) {
            try {
                timeoutDuration = Utilities.parseDuration(timeout);
            } catch (NumberFormatException | DateTimeParseException _ ) {
                logger.warning("Using default duration: `" + timeout + "` is not a correct way to set up timeout duration");
            }
        }
        // null: the model answers at its own temperature (its Modelfile's, else Ollama's)
        String temperatureStr = getAttributeAsString(Constants.TEMPERATURE_ATTR);
        Double temperature = Utilities.parseTemperature(temperatureStr);
        boolean faultyTemperatureAttribute = temperature == null && !temperatureStr.isBlank();
        String model = getAttributeAsString("model");
        boolean decisionOnly = true;
        // a server taken for dead isn't asked: its models are NOT_FOUND at once (isModelInstalled asks for the list)
        if ( Utilities.determineOllamaUrl(tagContext, url) && Utilities.isModelInstalled(tagContext, url, model) ) {
            OllamaModelCard card = Utilities.getModelCard(tagContext, url, model);
            List<String> capabilities = card == null ? null : card.getCapabilities();
            if ( faultyTemperatureAttribute && card != null ) {
                double defaultModelTemp = getTemperature(card);
                logger.warning("Temperature must be a floating point number, '"+temperatureStr+"' was given // using default temperature: " + defaultModelTemp +".\n" );
                temperature = defaultModelTemp;
            }
            if ( capabilities == null || capabilities.isEmpty() ) {
                Utilities.putModelAttribute(tagContext, modelMagidId, Constants.STATUS_ATTR, Constants.ModelStatus.GENERIC_ERROR.toString());
            } else {
                boolean usableToPack = false;
                if (capabilities.contains("completion")) {
                    usableToPack = true;
                    Utilities.putModel(tagContext, where, modelMagidId, OllamaChatModel.builder()
                            .customHeaders(apiKeyMap)
                            .modelName(model)
                            .baseUrl(url)
                            .timeout(timeoutDuration)
                            .maxRetries(maxRetries)
                            .temperature(temperature)
                            .build());
                    Utilities.putModelAttribute(tagContext, modelMagidId, Constants.STATUS_ATTR, Constants.ModelStatus.OK.toString());
                    Utilities.putModelName(tagContext, modelMagidId, model);
                    Utilities.putStreamingModel(tagContext, where, modelMagidId, OllamaStreamingChatModel.builder()
                            .customHeaders(apiKeyMap)
                            .modelName(model)
                            .baseUrl(url)
                            .timeout(timeoutDuration)
                            .temperature(temperature)
                            .build());
                    Utilities.putModelAttribute(tagContext, modelMagidId, Constants.STATUS_ATTR, Constants.ModelStatus.OK_STREAMING.toString());
                    decisionOnly = false;
                }
                if (capabilities.contains("decision")) {
                    usableToPack = true;
                    Utilities.putDecisionModel(tagContext, where, modelMagidId, OllamaDecisionModel.builder()
                            .customHeaders(apiKeyMap)
                            .modelName(model)
                            .baseUrl(url)
                            .timeout(timeoutDuration)
                            .maxRetries(maxRetries)
                            .build());
                    if (decisionOnly) {
                        Utilities.putModelName(tagContext, modelMagidId, model);
                        Utilities.putModelAttribute(tagContext, modelMagidId, Constants.STATUS_ATTR, Constants.ModelStatus.DECISION_ONLY.toString());
                    } else {
                        Utilities.putModelAttribute(tagContext, modelMagidId, Constants.STATUS_ATTR, Constants.ModelStatus.OK_STREAMING_AND_DECISION.toString());
                    }
                }
                if ( !usableToPack ) {
                    Utilities.putModelAttribute(tagContext, modelMagidId, Constants.STATUS_ATTR, Constants.ModelStatus.GENERIC_ERROR.toString());
                }
            }
        } else {
            Utilities.putModelAttribute(tagContext,  modelMagidId, Constants.STATUS_ATTR, Constants.ModelStatus.NOT_FOUND.toString());
        }

        // required: a story that can't run without this model stops here, with the reason; otherwise the story may
        // learn the model's status through receiver and decide itself
        String status = Utilities.getModelAttribute(tagContext, modelMagidId, Constants.STATUS_ATTR);
        boolean usable = !Constants.ModelStatus.NOT_FOUND.toString().equals(status)
                && !Constants.ModelStatus.GENERIC_ERROR.toString().equals(status);
        if ( !usable && tagContext.isEnabled(getAttributeAsString("required").strip()) ) {
            throw new TagException("`" + element.name() + "`: the story requires model `" + model + "` at `" + url
                    + "`, and it is " + status + ". Make sure that Ollama runs at that url and has the model ("
                    + "`ollama list`), then start the story again.", element);
        }
        if ( element.hasAttribute("receiver") ) {
            tagContext.symbols().set(element.attribute("receiver"), status);
        }

        Utilities.putModelAttribute(tagContext,  modelMagidId, Constants.GUIDELINE_ATTR, getAttributeAsString(Constants.GUIDELINE_ATTR));


        return TagProcessorResult.emptyMapWithTextField();
    }


    private static final Pattern TEMP_PATTERN =
            Pattern.compile("(?m)^\\s*temperature\\s+([0-9]*\\.?[0-9]+)\\s*$");

    public static double getTemperature(OllamaModelCard card) {
        String parameters = card.getParameters();
        if (parameters == null || parameters.isBlank()) {
            return Constants.DEFAULT_CHAT_TEMPERATURE;
        }

        Matcher matcher = TEMP_PATTERN.matcher(parameters);
        try {
            if (matcher.find()) {
                return Double.parseDouble(matcher.group(1));
            }
        } catch (NumberFormatException _) {
            //
        }

        return Constants.DEFAULT_CHAT_TEMPERATURE;
    }

    @Override
    public boolean newLine() {
        return false;
    }

    @Override
    public boolean zeroLength() {
        return false;
    }
}

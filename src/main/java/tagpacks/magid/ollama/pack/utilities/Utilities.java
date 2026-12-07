package tagpacks.magid.ollama.pack.utilities;

import com.zarterstein.magid.api.tags.*;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.ollama.*;
import dev.langchain4j.model.output.Response;
import tagpacks.magid.ollama.pack.Constants;
import tagpacks.magid.ollama.pack.ServerWideConfig;

import java.time.Duration;
import java.util.*;
import java.util.logging.Logger;

/**
 * A utility class: static functions the pack's tags share.
 * <p>
 * They do the following:
 * </p>
 * <ul>
 *   <li>store and find models: {@link #putModel}, {@link #getModel}, and the same for a model's streaming and
 *   decision variants;</li>
 *   <li>store and read a model's settings, such as its status: {@link #putModelAttribute},
 *   {@link #getModelAttribute}, {@link #requireModelStatus};</li>
 *   <li>ask an Ollama server what it has: {@link #isModelInstalled}, {@link #getModelCard};</li>
 *   <li>read the pack's defaults and an author's values: {@link #defaultTimeout}, {@link #defaultMaxRetries},
 *   {@link #parseDuration}, {@link #parseTemperature}.</li>
 * </ul>
 * <p>
 * <b>Important:</b> this is how {@code <olla-config>} stores a model and how every other tag finds it again. A model
 * lives in the session's stash ({@code stash-in="story"}, the default) or in the caller's
 * ({@code stash-in="caller"}); its settings always live in the session's. See the README, "Where models live".
 * </p>
 *
 * @author Mark-Marion Gondelman (Creator)
 * @author JavaDocs: Claude Code (Model: claude-opus-5-5)
 * @author Refactoring: Claude Code (agentic refactoring)
 */
public final class Utilities {
    /** The tag Ollama reads into a model name without one. */
    static final String LATEST_TAG = ":latest";
    private static final Logger logger = Logger.getLogger(Utilities.class.getName());

    private Utilities() {}

    /**
     * The retries of an {@code <olla-config>} without a {@code max-retries}: the pack's setting
     * {@value Constants#CFGK_QUERY_MAX_RETRIES}.
     *
     * @param ctx the tag's context (the pack's settings)
     * @return the setting; {@value Constants#DEFAULT_QUERY_MAX_RETRIES} if it isn't set or isn't a whole number
     */
    public static int defaultMaxRetries(TagContext ctx) {
        String candidate = ctx.pluginProps().get(Constants.CFGK_QUERY_MAX_RETRIES);
        int result = Constants.DEFAULT_QUERY_MAX_RETRIES;
        try  {
            result =  Integer.parseInt(candidate);
        } catch (NumberFormatException _) {}
        return result;
    }

    /**
     * The timeout of an {@code <olla-config>} without a readable {@code timeout}: the pack's setting
     * {@value Constants#CFGK_QUERY_TIMEOUT}, how long one request to a model may take.
     *
     * @param ctx the tag's context (the pack's settings)
     * @return the setting in milliseconds; {@value Constants#DEFAULT_QUERY_TIMEOUT_MS} if it isn't set, isn't a whole
     *         number or isn't above 0
     */
    public static long defaultTimeout(TagContext ctx) {
        String candidate = ctx.pluginProps().get(Constants.CFGK_QUERY_TIMEOUT);
        long result = Constants.DEFAULT_QUERY_TIMEOUT_MS;
        try  {
            result =  Long.parseLong(candidate);
        } catch (NumberFormatException _) {}
        return result > 0 ? result : Constants.DEFAULT_QUERY_TIMEOUT_MS;
    }
    // ─── personas ───────────────────────────────────────────────────────────

    /**
     * The rule of a persona, as {@code <olla-persona>} defined it.
     *
     * @param ctx          the tag's context
     * @param personaRefId the persona's id, e.g. {@code butler}
     * @return the rule, read from the reference {@code ^ai-persona/<id>}; {@code ""} if it isn't defined
     */
    public static String getPersonaRule(TagContext ctx, String personaRefId) {
        return ctx.symbols().getString(Constants.PERSONA_PREFIX + personaRefId);
    }

    /**
     * Whether the Ollama server at {@code url} is worth asking now. It isn't after {@code per-url-attempts} failed polls
     * in a row, until {@code wait-till-revive-url-ms} have passed ({@link ServerWideConfig#shouldPoll}); this is kept for
     * the whole Magid server, so one dead Ollama doesn't make every session wait. A server nobody asked yet is worth
     * asking.
     *
     * @param ctx the tag's context (the pack's settings)
     * @param url the Ollama server, as in {@code <olla-config url="…">}
     * @return {@code false} if the server is taken for dead: don't poll it, take its models as not found
     */
    public static boolean determineOllamaUrl(TagContext ctx, String url) {
        return new ServerWideConfig(ctx.pluginProps()).shouldPoll(url);
    }


    // ─── where a model lives ────────────────────────────────────────────────

    /**
     * Reads a {@code stash-in} attribute.
     *
     * @param stashIn {@code story} (or empty) or {@code caller}, with or without the colon, in any case
     * @return {@link Constants#STORY_STASH} or {@link Constants#CALLER_STASH}; {@code null} for anything else
     */
    public static String stashPrefix(String stashIn) {
        String value = stashIn == null ? "" : stashIn.strip().toLowerCase(Locale.ROOT);
        if (value.endsWith(":")) value = value.substring(0, value.length() - 1);
        return switch (value) {
            case "", "story" -> Constants.STORY_STASH;
            case "caller" -> Constants.CALLER_STASH;
            default -> null;
        };
    }

    /**
     * Whether a model id names its place: {@code caller:gpt}, {@code story:gpt}.
     *
     * @param modelId a model id; may be {@code null}
     * @return whether it starts with {@link Constants#CALLER_STASH} or {@link Constants#STORY_STASH}
     */
    public static boolean hasStashPrefix(String modelId) {
        return modelId != null
                && (modelId.startsWith(Constants.CALLER_STASH) || modelId.startsWith(Constants.STORY_STASH));
    }

    /**
     * The stash a prefix names.
     *
     * @param ctx    the tag's context
     * @param prefix {@link Constants#CALLER_STASH} or {@link Constants#STORY_STASH} ({@link #stashPrefix})
     * @return the caller's stash for the former, the session's for anything else
     */
    private static ObjectStash stashFor(TagContext ctx, String prefix) {
        return Constants.CALLER_STASH.equals(prefix) ? ctx.caller().stash() : ctx.stash();
    }

    /**
     * The stash a model is in.
     *
     * @param ctx     the tag's context
     * @param modelId a model id, with or without a prefix
     * @return the stash the prefix names; without a prefix, the session's if it has the model (chat or decision), else
     *         the caller's if it has it; {@code null} if neither has it
     */
    private static ObjectStash stashOf(TagContext ctx, String modelId) {
        if (modelId != null && modelId.startsWith(Constants.CALLER_STASH)) return ctx.caller().stash();
        if (modelId != null && modelId.startsWith(Constants.STORY_STASH)) return ctx.stash();
        String key = modelKey(modelId);
        if (ctx.stash().getIfClass(key, OllamaChatModel.class) != null) return ctx.stash();
        String decision = decisionKey(modelId);
        if (ctx.stash().getIfClass(decision, OllamaDecisionModel.class) != null) return ctx.stash();
        ObjectStash caller = ctx.caller().stash();
        if( caller.getIfClass(key, OllamaChatModel.class) != null ) {
            return caller;
        }
        return caller.getIfClass(decision, OllamaDecisionModel.class) != null ? caller : null;
    }

    // ─── storing ────────────────────────────────────────────────────────────

    /**
     * Keeps a chat model.
     *
     * @param ctx     the tag's context
     * @param prefix  where: {@link Constants#STORY_STASH} or {@link Constants#CALLER_STASH}
     * @param modelId the model's id, without a prefix; {@code null} or empty for the default model
     * @param model   the model
     */
    public static void putModel(TagContext ctx, String prefix, String modelId, OllamaChatModel model) {
        stashFor(ctx, prefix).put(modelKey(modelId), model);
    }

    /**
     * Keeps a model's decision model (for the decision tags), next to the model.
     *
     * @param ctx     the tag's context
     * @param prefix  where: the model's place
     * @param modelId the model's id, without a prefix; {@code null} or empty for the default model
     * @param model   the decision model
     */
    public static void putDecisionModel(TagContext ctx, String prefix, String modelId, OllamaDecisionModel model) {
        stashFor(ctx, prefix).put(decisionKey(modelId), model);
    }

    /**
     * Keeps a model's streaming twin (the same server and model, for {@code <olla-reply>} to stream with), next to the
     * model.
     *
     * @param ctx     the tag's context
     * @param prefix  where: the model's place
     * @param modelId the model's id, without a prefix; {@code null} or empty for the default model
     * @param model   the streaming model
     */
    public static void putStreamingModel(TagContext ctx, String prefix, String modelId, StreamingChatModel model) {
        stashFor(ctx, prefix).put(streamingKey(modelId), model);
    }

    /**
     * Keeps a setting of a model. Always in the session's stash, wherever the model is: the caller's stash follows the
     * user into other stories, and what one story finds out about a model mustn't change another.
     *
     * @param ctx       the tag's context
     * @param modelId   the model's id; a prefix is dropped; {@code null} or empty for the default model
     * @param attribute the setting, e.g. {@link Constants#STATUS_ATTR}, {@link Constants#GUIDELINE_ATTR}
     * @param value     its value
     */
    public static void putModelAttribute(TagContext ctx, String modelId, String attribute, String value) {
        ObjectStash stash = ctx.stash();
        if (stash == null) return;
        stash.put(settingKey(shortId(modelId), attribute), value);
    }

    /**
     * Keeps the name a model has on its server, as a setting of the model ({@link Constants#MODEL_NAME}).
     *
     * @param ctx       the tag's context
     * @param modelId   the model's id; a prefix is dropped; {@code null} or empty for the default model
     * @param modelName the name, e.g. {@code qwen2.5:3b}
     */
    public static void putModelName(TagContext ctx, String modelId, String modelName) {
        ObjectStash stash = ctx.stash();
        if (stash == null) return;
        stash.put(settingKey(shortId(modelId), Constants.MODEL_NAME), modelName);
    }

    // ─── finding ────────────────────────────────────────────────────────────

    /**
     * Finds a chat model.
     *
     * @param ctx     the tag's context
     * @param modelId a model id: {@code gpt}, {@code caller:gpt}, {@code story:gpt}; {@code null} or empty for the
     *                default model
     * @return the model; {@code null} if there is none
     */
    public static OllamaChatModel getModel(TagContext ctx, String modelId) {
        ObjectStash stash = stashOf(ctx, modelId);
        return stash == null ? null : stash.getIfClass(modelKey(shortId(modelId)), OllamaChatModel.class);
    }

    /**
     * Finds a model's streaming twin.
     *
     * @param ctx     the tag's context
     * @param modelId a model id, as for {@link #getModel}
     * @return the twin, read from where the model is; {@code null} if there is none
     */
    public static StreamingChatModel getStreamingModel(TagContext ctx, String modelId) {
        ObjectStash stash = stashOf(ctx, modelId);
        return stash == null ? null : stash.getIfClass(streamingKey(shortId(modelId)), StreamingChatModel.class);
    }

    /**
     * Finds a model's decision model.
     *
     * @param ctx     the tag's context
     * @param modelId a model id, as for {@link #getModel}
     * @return the decision model, read from where the model is; {@code null} if there is none (no such model, or one
     *         without Ollama's {@code decision} capability)
     */
    public static OllamaDecisionModel getDecisionModel(TagContext ctx, String modelId) {
        ObjectStash stash = stashOf(ctx, modelId);
        return stash == null ? null : stash.getIfClass(decisionKey(shortId(modelId)), OllamaDecisionModel.class);
    }

    /**
     * Reads a setting of a model.
     *
     * @param ctx       the tag's context
     * @param modelId   a model id, as for {@link #getModel}; a prefix doesn't matter
     * @param attribute the setting, e.g. {@link Constants#GUIDELINE_ATTR}
     * @return the setting, from the session's stash, whether or not the model is there; {@code ""} if it isn't set (no
     *         {@code <olla-config>} with this id has run in this session)
     */
    public static String getModelAttribute(TagContext ctx, String modelId, String attribute) {
        ObjectStash stash = ctx.stash();
        if (stash == null) return "";
        String value = stash.getIfClass(settingKey(shortId(modelId), attribute), String.class);
        return value == null ? "" : value;
    }

    /**
     * Reads the name a model has on its server.
     *
     * @param ctx     the tag's context
     * @param modelId a model id, as for {@link #getModel}
     * @return the name, e.g. {@code qwen2.5:3b}, as {@code <olla-config>} kept it; {@code ""} if it isn't set
     */
    public static String getModelName(TagContext ctx, String modelId) {
        ObjectStash stash = ctx.stash();
        if (stash == null) return "";
        String value = stash.getIfClass(settingKey(shortId(modelId), Constants.MODEL_NAME), String.class);
        return value == null ? "" : value;
    }

    /**
     * The status of a configured model ({@link Constants#STATUS_ATTR}), for a tag about to ask it.
     *
     * @param ctx     the tag's context
     * @param element the tag's element, for the error
     * @param modelId a model id, as for {@link #getModel}
     * @return the model's status, as {@code <olla-config>} left it
     * @throws TagException if no model is configured with this id ({@link #noModelConfigured})
     */
    public static Constants.ModelStatus requireModelStatus(TagContext ctx, TagElement element, String modelId) {
        try {
            return Constants.ModelStatus.valueOf(getModelAttribute(ctx, modelId, Constants.STATUS_ATTR));
        } catch (IllegalArgumentException e) {
            throw noModelConfigured(element, modelId);
        }
    }

    /**
     * The error for a tag whose model isn't configured: no status, or no model where {@code <olla-config>} keeps it
     * (e.g. a model in the caller's stash, configured in another session).
     *
     * @param element the tag's element
     * @param modelId the tag's {@code model-id}; empty for the default model
     * @return a {@link BadTagAttributeException} on {@code model-id} if the tag has one; a {@link TagException}
     *         otherwise
     */
    public static TagException noModelConfigured(TagElement element, String modelId) {
        return element.hasAttribute("model-id")
                ? new BadTagAttributeException(element, "model-id",
                        "no model is configured with this id; configure it with <olla-config id=\"" + modelId + "\" …>")
                : new TagException("`" + element.name() + "`: no model is configured. Configure one with `<olla-config>`.",
                        element);
    }

    // ─── the models a server has ────────────────────────────────────────────

    /**
     * Asks an Ollama server which models it has and keeps their names ({@link #namesToConfigure}) in the session's
     * stash, under {@link #modelsListKey}. Asks once per server and session: a model pulled later is seen only with
     * {@code forceRefresh} ({@code <olla-reset-model-info>}).
     * <ul>
     *   <li>A server taken for dead ({@link #determineOllamaUrl}) isn't asked, unless {@code forceRefresh}.</li>
     *   <li>If the server doesn't answer, the error goes to the log and no list is kept (one kept before stays).</li>
     *   <li>The poll isn't retried; its outcome is reported to {@link ServerWideConfig}, which counts the failures.</li>
     * </ul>
     *
     * @param ctx          the tag's context
     * @param url          the Ollama server, as in {@code <olla-config url="…">}
     * @param forceRefresh ask even if a list is kept already, or the server is taken for dead
     */
    public static void determineAvailableModels(TagContext ctx, String url, boolean forceRefresh) {
        if ( ctx.stash().getIfClass(modelsListKey(url), List.class) != null && !forceRefresh) {
            return;
        }
        ServerWideConfig servers = new ServerWideConfig(ctx.pluginProps());
        if ( !forceRefresh && !servers.shouldPoll(url) ) {
            return;
        }
        try {
            Response<List<OllamaModel>> models = OllamaModels
                    .builder()
                    .baseUrl(url)
                    .maxRetries(0)
                    .build().availableModels();
            List<String> serverNames = new ArrayList<>();
            for (OllamaModel model : models.content()) {
                serverNames.add(model.getName());
            }
            ctx.stash().put(modelsListKey(url), namesToConfigure(serverNames));
            servers.reportAlive(url);
        } catch ( Exception e ) {
            logger.severe("Ollama service polling at `" + url + "` returned a mistake: " + e.getMessage());
            servers.reportFailed(url);
        }
    }

    /**
     * Asks an Ollama server for a model's card: what the model can do (its capabilities, e.g. {@code completion},
     * {@code tools}, {@code decision}) and how it is set up. {@code <olla-config>} decides by the capabilities which
     * models to build. Asks on every call; nothing is kept.
     *
     * @param ctx     the tag's context
     * @param url     the Ollama server
     * @param modelId the model's name on the server ({@code <olla-config model="…">}), not the story's id of the
     *                configuration
     * @return the card as the server gives it; {@code null} if the server doesn't have the model
     *         ({@link #isModelInstalled}) or didn't answer (the reason goes to the log)
     */
    public static OllamaModelCard getModelCard(TagContext ctx, String url, String modelId) {
        if ( !isModelInstalled(ctx, url, modelId) ) {
            return null;
        }
        try {
            return OllamaModels.builder().baseUrl(url).build().modelCard(modelId).content();
        } catch ( Exception e ) {
            // without this line, a server that stopped answering looks like a model that can do nothing
            logger.warning("Ollama at `" + url + "` didn't say what model `" + modelId + "` can do: " + e.getMessage() + "\n");
            return null;
        }
    }

    /**
     * The names a model can be configured by ({@code <olla-config model="…">}): each name as the server lists it, and,
     * for a {@code :latest} one, also the name without its tag, as Ollama reads a name without a tag as
     * {@code :latest}. A model with another tag is only found by its full name: {@code llama3:8b}, not {@code llama3}.
     *
     * @param serverNames the names the server lists, e.g. {@code llama3:latest}, {@code mistral:7b}
     * @return e.g. {@code llama3:latest}, {@code llama3}, {@code mistral:7b}
     */
    public static List<String> namesToConfigure(List<String> serverNames) {
        List<String> names = new ArrayList<>();
        for (String name : serverNames) {
            names.add(name);
            if (name.endsWith(LATEST_TAG)) {
                names.add(name.substring(0, name.length() - LATEST_TAG.length()));
            }
        }
        return names;
    }

    /**
     * {@link #determineAvailableModels(TagContext, String, boolean)} without a refresh: asks the server only if no list
     * of it is kept.
     *
     * @param ctx the tag's context
     * @param url the Ollama server
     */
    public static void determineAvailableModels(TagContext ctx, String url) {
        determineAvailableModels(ctx, url, false);
    }

    /**
     * Whether an Ollama server has a model. Asks the server first if the session has no list of it
     * ({@link #determineAvailableModels}).
     *
     * @param ctx     the tag's context
     * @param url     the Ollama server
     * @param modelId the model's name on the server ({@code <olla-config model="…">}), e.g. {@code llama3} or
     *                {@code llama3:8b}; not the story's id of the configuration
     * @return whether the server's list has it; {@code false} if the server can't be asked
     */
    public static boolean isModelInstalled(TagContext ctx, String url, String modelId) {
        if ( ctx.stash().getIfClass(modelsListKey(url), List.class) == null) {
            determineAvailableModels(ctx, url, false);
        }
        try {
            return ctx.stash().getIfClass(modelsListKey(url), List.class).contains(modelId);
        } catch (Exception _) {
            return false;
        }
    }

    // ─── keys ───────────────────────────────────────────────────────────────

    /**
     * A model id without its place.
     *
     * @param modelId a model id, e.g. {@code caller:gpt}; may be {@code null}
     * @return the id without its prefix, e.g. {@code gpt}; {@code ""} for {@code null}
     */
    public static String shortId(String modelId) {
        if (modelId == null) return "";
        if (modelId.startsWith(Constants.CALLER_STASH)) return modelId.substring(Constants.CALLER_STASH.length());
        if (modelId.startsWith(Constants.STORY_STASH)) return modelId.substring(Constants.STORY_STASH.length());
        return modelId;
    }

    /**
     * The stash key of a model.
     *
     * @param modelId a model's id, without a prefix; {@code null} or empty for the default model
     * @return {@code magid-ollama-pack/model}, or {@code magid-ollama-pack/model/<id>}
     */
    public static String modelKey(String modelId) {
        return modelId == null || modelId.isEmpty() ? Constants.MODEL_PREFIX : Constants.MODEL_PREFIX + "/" + modelId;
    }

    /**
     * The stash key of a model's streaming twin.
     *
     * @param modelId a model's id, without a prefix; {@code null} or empty for the default model
     * @return {@code magid-ollama-pack/model/<id>:streaming}
     */
    public static String streamingKey(String modelId) {
        return settingKey(modelId, Constants.STREAMING);
    }

    /**
     * The stash key of a model's decision model.
     *
     * @param modelId a model's id, without a prefix; {@code null} or empty for the default model
     * @return {@code magid-ollama-pack/model/<id>:decision}
     */
    public static String decisionKey(String modelId) {
        return settingKey(modelId, Constants.DECISION);
    }

    /**
     * The stash key of a model's setting. {@code streaming} and {@code decision} are no names for a setting: under them
     * live the model's streaming twin and its decision model.
     *
     * @param modelId   a model's id, without a prefix; {@code null} or empty for the default model
     * @param attribute the setting, e.g. {@code status}
     * @return {@code magid-ollama-pack/model/<id>:<attribute>}
     */
    public static String settingKey(String modelId, String attribute) {
        return modelKey(modelId) + Constants.MODEL_SETTING_SEPARATOR + attribute;
    }

    /**
     * The session-stash key of the models a server has.
     *
     * @param url the Ollama server
     * @return {@code models-list-<url>}
     */
    public static String modelsListKey(String url) {
        return "models-list-" + url;
    }

    // ─── durations ──────────────────────────────────────────────────────────

    /**
     * Reads a duration as authors write it ({@code <olla-config timeout="…">}).
     * <ul>
     *   <li>{@code 2s}, {@code 1.5s}: seconds, fractions allowed;</li>
     *   <li>{@code 500ms}: milliseconds;</li>
     *   <li>{@code 1m}, {@code 0.5m}: minutes, fractions allowed;</li>
     *   <li>{@code 1500}: a bare number is milliseconds;</li>
     *   <li>{@code PT2S}, {@code PT1M30S}: ISO-8601 ({@link Duration#parse}).</li>
     * </ul>
     * Case and surrounding spaces don't matter ({@code " 2 S "} is two seconds).
     *
     * @param text the value, not {@code null}
     * @return the duration
     * @throws NumberFormatException                   if the text is none of these forms ({@code soon}, {@code 2h},
     *                                                 {@code ""})
     * @throws java.time.format.DateTimeParseException if it starts with {@code PT} but isn't ISO-8601
     */
    public static Duration parseDuration(String text) {
        String t = text.strip().toLowerCase(Locale.ROOT);
        if (t.startsWith("pt")) return Duration.parse(t.toUpperCase(Locale.ROOT));
        if (t.endsWith("ms")) return Duration.ofMillis(Long.parseLong(t.substring(0, t.length() - 2).strip()));
        if (t.endsWith("s"))  return Duration.ofMillis(Math.round(Double.parseDouble(t.substring(0, t.length() - 1).strip()) * 1000));
        if (t.endsWith("m"))  return Duration.ofSeconds(Math.round(Double.parseDouble(t.substring(0, t.length() - 1).strip()) * 60));
        return Duration.ofMillis(Long.parseLong(t));
    }

    // ─── temperature ────────────────────────────────────────────────────────

    /**
     * Reads a temperature as authors write it ({@code <olla-config temperature="…">},
     * {@code <olla-reply temperature="…">}): a number from 0 up, e.g. {@code 0}, {@code 0.4}, {@code 1}.
     *
     * @param text the attribute's value; empty if the attribute is missing
     * @return the temperature; {@code null} if the text is empty or not such a number ({@code warm}, {@code -1},
     *         {@code NaN}): the caller then sets none, and tells the two apart by the text
     */
    public static Double parseTemperature(String text) {
        try {
            double temperature = Double.parseDouble(text.strip());
            return Double.isFinite(temperature) && temperature >= 0 ? temperature : null;
        } catch (NumberFormatException _) {
            return null;
        }
    }

}

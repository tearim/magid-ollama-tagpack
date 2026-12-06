package tagpacks.magid.ollama.pack;

import com.zarterstein.magid.api.tags.*;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.ollama.*;
import dev.langchain4j.model.output.Response;

import java.time.Duration;
import java.util.*;
import java.util.logging.Logger;

/**
 * Where the pack keeps its models and their settings, and how a tag finds them again.
 * <p>
 * {@code <olla-config stash-in="story|caller">} puts a model either in the session's stash ({@code story}, the
 * default: gone when the session ends or the story reloads) or in the caller's ({@code caller}: it follows the user
 * from session to session). A model id may name the place with a prefix ({@code caller:gpt}, {@code story:gpt});
 * without one, the session's stash is searched first, then the caller's. A model lives under its short id:
 * {@code magid-ollama-pack/model/gpt}; the default model (no id) under {@code magid-ollama-pack/model}. The model's
 * streaming twin (the same server and model, for {@code <olla-reply>} to stream with) lives beside it as
 * {@code magid-ollama-pack/model/gpt:streaming}, and its decision model (for the decision tags, when the model has
 * Ollama's {@code decision} capability) as {@code magid-ollama-pack/model/gpt:decision}; so {@code streaming} and
 * {@code decision} are no names for a setting.
 * </p>
 * <p>
 * A model's settings ({@code status}, {@code guideline}) always live in the session's stash, whatever {@code stash-in}
 * says, under the same short id: {@code magid-ollama-pack/model/gpt:guideline}. The caller's stash follows the user
 * into other stories, and what one story finds out about a model (a reset, a missing model) mustn't change another
 * story the same user plays. A setting is there even when there is no model: {@code <olla-config>} keeps the status
 * {@link Constants.ModelStatus#NOT_FOUND} and no model for one Ollama doesn't have. So {@code caller:gpt} and
 * {@code story:gpt} share their settings, and the last {@code <olla-config id="gpt">} to run sets them. A model kept in
 * the caller's stash has no settings in a new session until its {@code <olla-config>} runs there:
 * {@code <olla-reply>} then counts it as not set up.
 * </p>
 * <p>
 * The models a server has ({@link #determineAvailableModels}) are kept in the session's stash, per server, under
 * {@code models-list-<url>}: each session asks each server once, unless {@code <olla-reset-model-info>} asks again.
 * </p>
 * <p>
 * Only one thing is kept for the whole Magid server: whether each Ollama server answers ({@link ServerWideConfig},
 * {@link #determineOllamaUrl}). That is a fact about the server, not about a player or a story, so one failed poll
 * spares every session the wait; it lives in memory and is forgotten on {@code reload-packs} or a restart.
 * </p>
 *
 * @author Mark-Marion Gondelman (Creator)
 * @author JavaDocs: Claude Code (Model: claude-opus-5-5)
 * @author Refactoring: Claude Code (agentic refactoring)
 */
public final class Utilities {
    private static final Logger logger = Logger.getLogger(Utilities.class.getName());
    /** The tag Ollama reads into a model name without one. */
    private static final String LATEST_TAG = ":latest";

    /**
     * The attribute that lets a dev server take a key written into the story itself ({@link #checkAndSetApiKey}). Long
     * on purpose: nobody types it by accident, and it reads as the warning it is.
     */
    private static final String RIDICULOUSLY_LONG_ATTRIBUTE_NAME_SO_IT_IS_DISCOURAGED_TO_BE_USED = "i-know-that-i-might-leak-api-key-publicly-and-i-am-willing-to-take-the-risk";

    private Utilities() {}

    /**
     * The pack's setting {@value Constants#CFGK_QUERY_MAX_RETRIES}
     * ({@code -Dmagid.plugin.magid-ollama-pack.query-max-retries}, the environment variable
     * {@code MAGID_PLUGIN_MAGID__OLLAMA__PACK_QUERY__MAX__RETRIES}, or the pack's settings files, which ship it), used
     * when an {@code <olla-config>} has no {@code max-retries} of its own. The number goes to langchain4j's
     * {@code maxRetries}, the pack's only retry (what it covers: {@link ConfigTag}, {@code max-retries}).
     *
     * @param ctx the tag's context
     * @return the setting as a whole number; {@value Constants#DEFAULT_QUERY_MAX_RETRIES} if it isn't set or isn't a
     *         whole number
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
     * The pack's setting {@value Constants#CFGK_QUERY_TIMEOUT} ({@code -Dmagid.plugin.magid-ollama-pack.query-timeout-ms},
     * the environment variable {@code MAGID_PLUGIN_MAGID__OLLAMA__PACK_QUERY__TIMEOUT__MS}, or the pack's settings
     * files, which ship it), used when an {@code <olla-config>} has no {@code timeout} of its own, or one that can't be
     * read. How long one request to a model may take, in milliseconds (what it covers: {@link ConfigTag},
     * {@code timeout}).
     *
     * @param ctx the tag's context
     * @return the setting in milliseconds; {@value Constants#DEFAULT_QUERY_TIMEOUT_MS} if it isn't set, isn't a whole
     *         number or isn't above 0 (a request needs a positive timeout)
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
     * @param ctx          the tag's context
     * @param personaRefId the persona's id, e.g. {@code butler}
     * @return the persona's rule, read from the reference {@code ^ai-persona/<id>}; {@code ""} if it isn't defined
     */
    public static String getPersonaRule(TagContext ctx, String personaRefId) {
        return ctx.symbols().getString(Constants.PERSONA_PREFIX + personaRefId);
    }

    /**
     * Whether the Ollama server at {@code url} is worth asking now ({@link ServerWideConfig#shouldPoll}): yes unless it
     * failed {@code per-url-attempts} polls in a row and {@code wait-till-revive-url-ms} hasn't passed since. A server
     * nobody asked yet is worth asking.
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
     * @param stashIn the value of {@code stash-in}: {@code story} (or empty) or {@code caller}, with or without the
     *                colon, in any case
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
     * @param modelId a model id, possibly with a prefix
     * @return whether it starts with {@link Constants#CALLER_STASH} or {@link Constants#STORY_STASH}
     */
    public static boolean hasStashPrefix(String modelId) {
        return modelId != null
                && (modelId.startsWith(Constants.CALLER_STASH) || modelId.startsWith(Constants.STORY_STASH));
    }

    /**
     * @param ctx    the tag's context
     * @param prefix {@link Constants#CALLER_STASH} or {@link Constants#STORY_STASH} ({@link #stashPrefix})
     * @return the caller's stash for the former, the session's for anything else
     */
    private static ObjectStash stashFor(TagContext ctx, String prefix) {
        return Constants.CALLER_STASH.equals(prefix) ? ctx.caller().stash() : ctx.stash();
    }

    /**
     * @return the stash the prefix names; without one, the session's if it has the model, else the caller's if it
     *         has it; {@code null} if neither has it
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
     * Keeps a model.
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
     * Keeps a model's decision model, next to the model ({@link #decisionKey}), as the streaming twin is kept.
     *
     * @param ctx     the tag's context
     * @param prefix  where: {@link Constants#STORY_STASH} or {@link Constants#CALLER_STASH}
     * @param modelId the model's id, without a prefix; {@code null} or empty for the default model
     * @param model   the decision model
     */
    public static void putDecisionModel(TagContext ctx, String prefix, String modelId, OllamaDecisionModel model) {
        stashFor(ctx, prefix).put(decisionKey(modelId), model);
    }

    /**
     * Keeps a model's streaming twin, next to the model ({@link #putModel} decides where the model is found).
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
     * Keeps a setting of a model, in the session's stash wherever the model is (the class comment says why).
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

    public static void putModelName(TagContext ctx, String modelId, String modelName) {
        ObjectStash stash = ctx.stash();
        if (stash == null) return;
        stash.put(settingKey(shortId(modelId), Constants.MODEL_NAME), modelName);
    }

    // ─── finding ────────────────────────────────────────────────────────────

    /**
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
     * @param ctx     the tag's context
     * @param modelId a model id, as for {@link #getModel}
     * @return the model's streaming twin, read from where the model is; {@code null} if there is none (no such model,
     *         or one configured before the pack kept twins)
     */
    public static StreamingChatModel getStreamingModel(TagContext ctx, String modelId) {
        ObjectStash stash = stashOf(ctx, modelId);
        return stash == null ? null : stash.getIfClass(streamingKey(shortId(modelId)), StreamingChatModel.class);
    }

    /**
     * @param ctx     the tag's context
     * @param modelId a model id, as for {@link #getModel}
     * @return the model's decision model, read from where the model is; {@code null} if there is none (no such
     *         model, or one without the {@code decision} capability)
     */
    public static OllamaDecisionModel getDecisionModel(TagContext ctx, String modelId) {
        ObjectStash stash = stashOf(ctx, modelId);
        return stash == null ? null : stash.getIfClass(decisionKey(shortId(modelId)), OllamaDecisionModel.class);
    }

    /**
     * @param ctx       the tag's context
     * @param modelId   a model id, as for {@link #getModel}
     * @param attribute the setting, e.g. {@code guideline}
     * @return the setting, read from the session's stash under the id's short form (a prefix doesn't matter), whether
     *         or not the model is there; {@code ""} if it isn't set (no {@code <olla-config>} with this id has run in this session)
     */
    public static String getModelAttribute(TagContext ctx, String modelId, String attribute) {
        ObjectStash stash = ctx.stash();
        if (stash == null) return "";
        String value = stash.getIfClass(settingKey(shortId(modelId), attribute), String.class);
        return value == null ? "" : value;
    }

    /**
     * @param ctx     the tag's context
     * @param modelId a model id, as for {@link #getModel}
     * @return the model's name on its server, e.g. {@code qwen2.5:3b}, as {@code <olla-config>} kept it; {@code ""} if
     *         it isn't set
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
     * Asks an Ollama server which models it has and keeps the names they can be configured by in the session's stash,
     * under {@link #modelsListKey} ({@link #namesToConfigure}). Asks only once per server and session unless
     * {@code forceRefresh} ({@code <olla-reset-model-info>}): a model pulled later is seen only after a refresh. If the
     * server can't be asked (it is down, the url is wrong), the error goes to the log and no list is kept (a list kept
     * before stays). Every poll's outcome goes to {@link ServerWideConfig}, and a server taken for dead isn't polled
     * ({@link #determineOllamaUrl}) unless {@code forceRefresh}: so a refresh can find a server that came back at once.
     * The poll itself isn't retried: the server-wide count of failed polls takes the place of retries.
     *
     * @param ctx          the tag's context
     * @param url          the Ollama server, as in {@code <olla-config url="…">}
     * @param forceRefresh ask even if a list is kept already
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

    public static List<String> determineModelCapabilities(TagContext ctx, String url, String modelId) {
        if ( !isModelInstalled(ctx, url, modelId) ) {
            return List.of();
        }
        try {
            Response<OllamaModelCard> card = OllamaModels.builder().baseUrl(url).build().modelCard(modelId);
            if ( card.content() != null ) {
                return card.content().getCapabilities();
            }

        } catch ( Exception e ) {
            // without this line, a server that stopped answering looks like a model that can do nothing
            logger.warning("Ollama at `" + url + "` didn't say what model `" + modelId + "` can do: " + e.getMessage() + "\n");
        }


        return List.of();

    }

    /**
     * The names a model can be configured by ({@code <olla-config model="…">}): each name as the server lists it, and,
     * for a {@code :latest} one, also the name without its tag, as Ollama reads a name without a tag as
     * {@code :latest}. A model with another tag is only found by its full name: {@code llama3:8b}, not {@code llama3}.
     *
     * @param serverNames the names the server lists, e.g. {@code llama3:latest}, {@code mistral:7b}
     * @return e.g. {@code llama3:latest}, {@code llama3}, {@code mistral:7b}
     */
    static List<String> namesToConfigure(List<String> serverNames) {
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
     * {@link #determineAvailableModels(TagContext, String, boolean)} without a refresh: asks the server only if no
     * list of it is kept.
     *
     * @param ctx the tag's context
     * @param url the Ollama server
     */
    public static void determineAvailableModels(TagContext ctx, String url) {
        determineAvailableModels(ctx, url, false);
    }

    /**
     * @param ctx     the tag's context
     * @param url     the Ollama server
     * @param modelId the model's name on the server ({@code <olla-config model="…">}), e.g. {@code llama3} or
     *                {@code llama3:8b}; not the story's id of the configuration
     * @return whether the server's list ({@link #determineAvailableModels}, asked for first if the session has none)
     *         has it; {@code false} if the server can't be asked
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

    /** @return the id without its prefix; {@code ""} for {@code null} */
    static String shortId(String modelId) {
        if (modelId == null) return "";
        if (modelId.startsWith(Constants.CALLER_STASH)) return modelId.substring(Constants.CALLER_STASH.length());
        if (modelId.startsWith(Constants.STORY_STASH)) return modelId.substring(Constants.STORY_STASH.length());
        return modelId;
    }

    /**
     * @param modelId a model's id, without a prefix; {@code null} or empty for the default model
     * @return the stash key of the model: {@code magid-ollama-pack/model}, or {@code magid-ollama-pack/model/<id>}
     */
    static String modelKey(String modelId) {
        return modelId == null || modelId.isEmpty() ? Constants.MODEL_PREFIX : Constants.MODEL_PREFIX + "/" + modelId;
    }

    /** @return the stash key of a model's streaming twin: {@code magid-ollama-pack/model/<id>:streaming} */
    static String streamingKey(String modelId) {
        return settingKey(modelId, Constants.STREAMING);
    }

    /**
     * @return the stash key of a model's decision model: {@code magid-ollama-pack/model/<id>:decision}; after the
     *         separator, so it can't be another model's key ({@code id="d-decision"})
     */
    static String decisionKey(String modelId) {
        return settingKey(modelId, Constants.DECISION);
    }

    /** @return the stash key of a model's setting: {@code magid-ollama-pack/model/<id>:<attribute>} */
    static String settingKey(String modelId, String attribute) {
        return modelKey(modelId) + Constants.MODEL_SETTING_SEPARATOR + attribute;
    }

    /** @return the session-stash key of the models a server has: {@code models-list-<url>} */
    static String modelsListKey(String url) {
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
    static Duration parseDuration(String text) {
        String t = text.strip().toLowerCase(Locale.ROOT);
        if (t.startsWith("pt")) return Duration.parse(t.toUpperCase(Locale.ROOT));
        if (t.endsWith("ms")) return Duration.ofMillis(Long.parseLong(t.substring(0, t.length() - 2).strip()));
        if (t.endsWith("s"))  return Duration.ofMillis(Math.round(Double.parseDouble(t.substring(0, t.length() - 1).strip()) * 1000));
        if (t.endsWith("m"))  return Duration.ofSeconds(Math.round(Double.parseDouble(t.substring(0, t.length() - 1).strip()) * 60));
        return Duration.ofMillis(Long.parseLong(t));
    }

    /**
     * The headers that carry an {@code <olla-config>}'s API key (how to set keys up: {@link ConfigTag}, "API keys").
     * The {@code api-key} attribute names a key in the pack's settings ({@code TagContext.pluginProps()}: a system
     * property, the environment, the pack's settings files), so the story never holds the key and can reach only the
     * pack's own {@code MAGID_PLUGIN_MAGID__OLLAMA__PACK_*} variables.
     * <ul>
     *   <li>The name is set: the key goes out as {@code Authorization: Bearer <key>}. If the tag also carries the risk
     *   attribute, a warning asks to delete it.</li>
     *   <li>The name isn't set and the tag doesn't carry the risk attribute: the value looks like a key pasted into the
     *   story, and the tag stops with "POSSIBLE API KEY LEAKAGE!". The message never repeats the value.</li>
     *   <li>The name isn't set, the tag carries {@code i-know-that-i-might-leak-api-key-publicly-and-i-am-willing-to-take-the-risk="tRuEeE!"},
     *   and this is a dev server: the attribute's value is taken as the key itself, with a loud warning on every
     *   run. Off a dev server, or with another value, the tag stops.</li>
     * </ul>
     * <p>
     * <b>A key is bound to one host.</b> The value is {@code <host>;<key>} ({@code alice-page.com;VerySecret123}),
     * split at the first {@code ;} (a host can't contain one, a key may); a value without {@code ;} is a key for
     * {@link #DEFAULT_KEY_HOST}. The key is given out only when {@code url}'s host is that host ({@link #hostOf},
     * {@link #isDomainApplicable}): a story can't send the server's key to a server of its author's. Only the key
     * goes out, never the host part. A key written into the story follows the same rule.
     * </p>
     * <p>
     * <b>A key travels over {@code https} only</b> ({@link #mayCarryAKey}): over {@code http} anyone on the way could
     * read it. The exception is this machine itself, {@code localhost}, {@code 127.0.0.1} and {@code [::1]}, where a
     * local Ollama or a gateway speaks {@code http}.
     * </p>
     * Nothing here logs or prints a key.
     *
     * @param ctx     the tag's context: the pack's settings, whether this is a dev server
     * @param element the {@code <olla-config>}, which has an {@code api-key}; {@code null} gives no headers
     * @param url     the {@code <olla-config>}'s {@code url}: where the key would go
     * @return {@code Authorization: Bearer <key>}, to be passed to every model of the configuration
     * @throws TagException for a name that isn't set (unless the risk attribute allows a key in the story), for the
     *                      risk attribute off a dev server or with another value than {@code tRuEeE!}, for a value
     *                      that isn't {@code <host>;<key>} or {@code <key>}, for a {@code url} without a host, for
     *                      a {@code url} on another host than the key's, and for an {@code http} {@code url} to
     *                      another machine
     */
    static Map<String, String> checkAndSetApiKey(TagContext ctx, TagElement element, String url) {
        if ( element == null) return Map.of();
        String candidate = ctx.pluginProps().get(element.attribute("api-key"));
        Map<String, String> result = new HashMap<>();
        // a key written into the story has no name: the attribute is the key, and no message may repeat it
        boolean named = !candidate.isEmpty();
        if ( candidate.isEmpty()) {
            if ( element.hasAttribute(RIDICULOUSLY_LONG_ATTRIBUTE_NAME_SO_IT_IS_DISCOURAGED_TO_BE_USED)) {
                if ( !ctx.isDevMode() ) {
                    throw new TagException("The attribute `" + RIDICULOUSLY_LONG_ATTRIBUTE_NAME_SO_IT_IS_DISCOURAGED_TO_BE_USED+ "` can be used only in DEV MODE", element);
                }
                String value = element.attribute(RIDICULOUSLY_LONG_ATTRIBUTE_NAME_SO_IT_IS_DISCOURAGED_TO_BE_USED);
                if ( !value.equals("tRuEeE!")) {
                    throw new TagException("If you are using `" + RIDICULOUSLY_LONG_ATTRIBUTE_NAME_SO_IT_IS_DISCOURAGED_TO_BE_USED+ "` in DEV MODE, to use it, the value of it must be set to `tRuEeE!`. You must be aware that you might be leaking your API keys.", element);
                }
                candidate = element.attribute("api-key");
                logger.warning("!!! API KEY WRITTEN INTO THE STORY !!! <olla-config> at " + element.name() + " uses the api-key attribute as the key "
                        + "itself, because `" + RIDICULOUSLY_LONG_ATTRIBUTE_NAME_SO_IT_IS_DISCOURAGED_TO_BE_USED + "` says so. Everything that reads the story can read this key: its file on "
                        + "disk, the repository it is committed to, every backup and copy of the bundle, and anyone who can download the "
                        + "story from this server. A key in a story must be treated as public: revoke it at the provider as soon as you're "
                        + "done testing. This is only allowed on a dev server. The safe way: put the key into the environment or the "
                        + ".env next to the server (MAGID_PLUGIN_MAGID__OLLAMA__PACK_<NAME>=<key>) and write api-key=\"<NAME>\" instead.");
            } else {
                throw new TagException("POSSIBLE API KEY LEAKAGE! `api-key` names no key in this pack's settings, so it looks like a key pasted into "
                        + "the story. DIRECT API KEYS MUST NOT BE SUPPLIED IN THE ATTRIBUTE: put the key into the environment or the "
                        + "server's .env as MAGID_PLUGIN_MAGID__OLLAMA__PACK_<NAME>=<key> and write api-key=\"<NAME>\". Only on a dev "
                        + "server, and only for a key you will revoke, can you keep it in the story with "
                        + RIDICULOUSLY_LONG_ATTRIBUTE_NAME_SO_IT_IS_DISCOURAGED_TO_BE_USED + "=\"tRuEeE!\".", element);
            }


        } else {
            if ( element.hasAttribute(RIDICULOUSLY_LONG_ATTRIBUTE_NAME_SO_IT_IS_DISCOURAGED_TO_BE_USED)) {
                logger.warning("You should delete `" + RIDICULOUSLY_LONG_ATTRIBUTE_NAME_SO_IT_IS_DISCOURAGED_TO_BE_USED+ "` attribute from your story. You're using a well-configured API KEY!");
            }
        }
        String keyName = named ? "the key `" + element.attribute("api-key") + "`" : "the key written into the story";
        ApiKey key = parseApiKey(candidate, keyName, element);
        String urlHost = hostOf(url);
        if ( urlHost == null) {
            throw new TagException("`url` must be an http or https address with a host, e.g. https://ollama.com, for " + keyName
                    + " to be sent there. Nothing was sent.", element);
        }
        if ( !isDomainApplicable(key.host(), urlHost)) {
            throw new TagException("API KEY NOT SENT: " + keyName + " is for the host `" + key.host() + "`, and this <olla-config>'s `url` is on `"
                    + urlHost + "`. A key goes only to its own host, so that a story can't send it elsewhere. If `" + urlHost
                    + "` is the right server, set the key for it in the server's environment or .env: "
                    + "MAGID_PLUGIN_MAGID__OLLAMA__PACK_<NAME>=" + urlHost + ";<key> (one host per key; a value without a host is for `"
                    + DEFAULT_KEY_HOST + "` only).", element);
        }
        if ( !mayCarryAKey(url)) {
            throw new TagException("API KEY NOT SENT: this <olla-config>'s `url` is an http address, and over http anyone on the way to `"
                    + urlHost + "` could read " + keyName + ". Write the `url` with https://. Only this machine itself (localhost, "
                    + "127.0.0.1, [::1]) may be reached over http with a key.", element);
        }
        result.put("Authorization", "Bearer " + key.secret());
        return result;
    }

    /** The hosts a key may be sent to over {@code http}: this machine itself. */
    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

    /**
     * Whether a request to {@code url} may carry an API key: over {@code https} always; over {@code http} only to this
     * machine ({@code localhost}, {@code 127.0.0.1}, {@code [::1]}), where nobody listens on the way.
     *
     * @param url an address; one that {@link #hostOf} can't read may carry no key
     */
    static boolean mayCarryAKey(String url) {
        String host = hostOf(url);
        if ( host == null) return false;
        return url.strip().regionMatches(true, 0, "https:", 0, 6) || LOCAL_HOSTS.contains(host);
    }

    /** The host of a key whose setting names none: Ollama's own cloud. */
    static final String DEFAULT_KEY_HOST = "ollama.com";

    /**
     * An API key as the pack's settings hold it: the one host it may be sent to, and the key itself.
     *
     * @param host   the host, in lower case (ASCII form)
     * @param secret the key; never logged
     */
    record ApiKey(String host, String secret) {
        /** The host only: a record's default text would print the key. */
        @Override public String toString() { return "ApiKey[host=" + host + "]"; }
    }

    /**
     * Reads a key's setting: {@code <host>;<key>}, split at the first {@code ;}, or {@code <key>} alone, which is a key
     * for {@link #DEFAULT_KEY_HOST}. The host is a bare host name or IP address: no scheme, port, path or user.
     *
     * @param value   the setting's value
     * @param keyName how messages call this key (its name, never its value)
     * @param element the tag, for the exception
     * @throws TagException for an empty host, an empty key or a host that isn't a bare host; the message tells how to
     *                      set a key and doesn't repeat the value
     */
    static ApiKey parseApiKey(String value, String keyName, TagElement element) {
        int cut = value.indexOf(';');
        String host = cut < 0 ? DEFAULT_KEY_HOST : normalizeHost(value.substring(0, cut));
        String secret = (cut < 0 ? value : value.substring(cut + 1)).strip();
        if ( host == null || secret.isEmpty()) {
            throw new TagException("API KEY MISCONFIGURED: " + keyName + " must be set as <host>;<key>, e.g. "
                    + "MAGID_PLUGIN_MAGID__OLLAMA__PACK_<NAME>=alice-page.com;<key>, or as <key> alone for `" + DEFAULT_KEY_HOST
                    + "`. The host is a bare host name (no https://, no port, no path), and one key has one host. "
                    + "Nothing was sent.", element);
        }
        return new ApiKey(host, secret);
    }

    /**
     * Whether a key for {@code keyHost} may go to {@code urlHost}: only when they are the same host, compared whole and
     * without regard to case. A sub-domain is another host, and so is a name that merely contains the key's host
     * ({@code ollama.com.evil.net}, {@code evil-ollama.com}).
     *
     * @param keyHost the key's host ({@link ApiKey#host})
     * @param urlHost the host the request goes to ({@link #hostOf})
     */
    public static boolean isDomainApplicable(String keyHost, String urlHost) {
        return keyHost != null && urlHost != null && keyHost.equals(urlHost);
    }

    /**
     * The host an {@code http}/{@code https} address leads to, as {@link java.net.URI} reads it (Java's HTTP client reads
     * it the same way), in lower case: {@code https://ollama.com@evil.net/} leads to {@code evil.net}.
     *
     * @return the host, or {@code null} for an address that is malformed, has no host or is not http(s)
     */
    static String hostOf(String url) {
        if ( url == null) return null;
        try {
            java.net.URI uri = new java.net.URI(url.strip());
            String scheme = uri.getScheme();
            if ( scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) return null;
            return normalizeHost(uri.getHost());
        } catch (java.net.URISyntaxException e) {
            return null;
        }
    }

    /**
     * A bare host in its comparable form: lower case, international names in their ASCII form, no trailing dot.
     *
     * @return the host, or {@code null} when {@code host} is empty or is more than a host (a scheme, a port, a path, a
     * user) or not a valid one
     */
    private static String normalizeHost(String host) {
        if ( host == null) return null;
        String h = host.strip();
        if ( h.endsWith(".")) h = h.substring(0, h.length() - 1);
        if ( h.isEmpty()) return null;
        try {
            if ( !h.startsWith("[")) h = java.net.IDN.toASCII(h, java.net.IDN.USE_STD3_ASCII_RULES);
            h = h.toLowerCase(Locale.ROOT);
            // the text must be a host and nothing else: the URI built from it has this host, and no port, user or path
            java.net.URI probe = new java.net.URI("https://" + h);
            if ( probe.getHost() == null || !probe.getHost().equalsIgnoreCase(h) || probe.getPort() != -1
                    || probe.getRawUserInfo() != null || !probe.getRawPath().isEmpty()
                    || probe.getRawQuery() != null || probe.getRawFragment() != null) {
                return null;
            }
            return h;
        } catch (IllegalArgumentException | java.net.URISyntaxException e) {
            return null;
        }
    }
}

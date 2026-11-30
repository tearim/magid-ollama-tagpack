package tagpacks.magid.ollama.pack;

import com.zarterstein.magid.api.tags.*;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.ollama.*;
import dev.langchain4j.model.output.Response;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
 * {@code magid-ollama-pack/model/gpt:streaming}; so {@code streaming} is no name for a setting.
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
 *
 * @author Mark-Marion Gondelman (Creator)
 * @author JavaDocs: Claude Code (Model: claude-opus-5-5)
 * @author Refactoring: Claude Code (agentic refactoring)
 */
public final class Utilities {
    private static final Logger logger = Logger.getLogger(Utilities.class.getName());
    /** The tag Ollama reads into a model name without one. */
    private static final String LATEST_TAG = ":latest";

    private Utilities() {}

    // ─── personas ───────────────────────────────────────────────────────────

    /**
     * @param ctx          the tag's context
     * @param personaRefId the persona's id, e.g. {@code butler}
     * @return the persona's rule, read from the reference {@code ^ai-persona/<id>}; {@code ""} if it isn't defined
     */
    public static String getPersonaRule(TagContext ctx, String personaRefId) {
        return ctx.symbols().getString(Constants.PERSONA_PREFIX + personaRefId);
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
     * before stays), so the next {@code <olla-config>} for that server asks again.
     *
     * @param ctx          the tag's context
     * @param url          the Ollama server, as in {@code <olla-config url="…">}
     * @param forceRefresh ask even if a list is kept already
     */
    public static void determineAvailableModels(TagContext ctx, String url, boolean forceRefresh) {
        if ( ctx.stash().getIfClass(modelsListKey(url), List.class) != null && !forceRefresh) {
            return;
        }
        try {
            Response<List<OllamaModel>> models = OllamaModels.builder().baseUrl(url).build().availableModels();
            List<String> serverNames = new ArrayList<>();
            for (OllamaModel model : models.content()) {
                serverNames.add(model.getName());
            }
            ctx.stash().put(modelsListKey(url), namesToConfigure(serverNames));
        } catch ( Exception e ) {
            logger.severe("Ollama service polling at `"+url+"` returned a mistake: " + e.getMessage());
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
            logger.warning("Ollama at `" + url + "` didn't say what model `" + modelId + "` can do: " + e.getMessage());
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
}

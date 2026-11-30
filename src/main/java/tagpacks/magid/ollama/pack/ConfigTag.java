package tagpacks.magid.ollama.pack;

import com.zarterstein.magid.api.tags.*;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.model.ollama.OllamaDecisionModel;
import dev.langchain4j.model.ollama.OllamaStreamingChatModel;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * {@code <olla-config url="…" model="…" [id="…"] [guideline="…"] [stash-in="story|caller"] [timeout="…"]/>}:
 * configures an Ollama
 * chat model and keeps it where {@code <olla-reply>} finds it ({@link Utilities}).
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
 *   number of milliseconds or ISO-8601 ({@code PT2S}; {@link Utilities#parseDuration}); without it,
 *   {@link Constants#DEFAULT_TIMEOUT} (15 s); a value in none of these forms is logged and the default used. Both
 *   models get it. A reply that runs out of time shows its {@code fallback}: a streamed one ends as failed, an
 *   unstreamed one prints the fallback in place of the answer. For a streamed reply the limit
 *   may cover only the wait for the model's first words, not the whole answer; the server's
 *   {@code magid.streams.timeout} still ends any stream that stays open too long. Keep it generous: the first
 *   request after a pause loads the model, which can take seconds by itself.</li>
 * </ul>
 * <p>
 * <b>Is the model there?</b> The tag first asks the server which models it has (once per server and session;
 * {@code <olla-reset-model-info>} asks again: {@link Utilities#determineAvailableModels}). If the server has the
 * model, the tag builds it and its streaming twin (the same server and model, which {@code <olla-reply>} streams with when the client takes streamed texts) and sets
 * the status {@link Constants.ModelStatus#OK_STREAMING}. If not, or if the server can't be reached, it builds nothing
 * and sets {@link Constants.ModelStatus#NOT_FOUND}: the story goes on, and every {@code <olla-reply>} to this model
 * shows its {@code fallback}. A model id that no {@code <olla-config>} ever set up is the author's error instead:
 * {@code <olla-reply>} stops the story for it.
 * </p>
 * <p>
 * The status and the guideline are kept in the session's stash whatever {@code stash-in} says ({@link Utilities}).
 * The models are built when the tag runs: a model kept in the caller's stash keeps its timeout until an
 * {@code <olla-config>} with the same id runs again; in a new session it needs that run anyway, for its status.
 * </p>
 * An action tag ({@code <on-entry>}, an action): in a description it is skipped, as it prints nothing.
 *
 * @author Mark-Marion Gondelman (Creator)
 * @author JavaDocs: Claude Code (Model: claude-opus-5-5)
 * @author Refactoring: Claude Code (agentic refactoring)
 */
@MagidXmlTag(target = "config", types = {SemanticType.DYNAMIC_GENERATOR})
public class ConfigTag extends MagidTag {
    private static final Logger logger = Logger.getLogger(ConfigTag.class.getName());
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
        if ( !element.hasAttribute("model")) {
            throw new MissingTagAttributeException(element, "model", "the model's name, e.g. llama3");
        }
        if ( !element.hasAttribute("url")) {
            throw new MissingTagAttributeException(element, "url", "the Ollama server, e.g. http://localhost:11434");
        }
        String url = getAttributeAsString("url");
        String where = Utilities.stashPrefix(getAttributeAsString("stash-in"));
        if ( where == null ) {
            throw new BadTagAttributeException(element, "stash-in", "if it is set, it must be `story` (the default) or `caller`");
        }
        String modelMagidId = getAttributeAsString("id");
        if ( Utilities.hasStashPrefix(modelMagidId) ) {
            throw new BadTagAttributeException(element, "id", "say where the model lives with `stash-in`, not in its id");
        }
        Duration timeoutDuration = Constants.DEFAULT_TIMEOUT;
        Utilities.determineAvailableModels(tagContext, url);
        String timeout = getAttributeAsString("timeout");
        if ( !timeout.isEmpty() ) {
            try {
                timeoutDuration = Utilities.parseDuration(timeout);
            } catch (NumberFormatException | DateTimeParseException _ ) {
                logger.warning("Using default duration: `" + timeout + "` is not a correct way to set up timeout duration");
            }
        }
        String model = getAttributeAsString("model");
        boolean decisionOnly = true;
        if ( Utilities.isModelInstalled(tagContext, url, model) ) {
            List<String> capabilities = Utilities.determineModelCapabilities(tagContext, url, model);
            if ( capabilities == null || capabilities.isEmpty() ) {
                Utilities.putModelAttribute(tagContext, modelMagidId, Constants.STATUS_ATTR, Constants.ModelStatus.GENERIC_ERROR.toString());
            } else {
                boolean usableToPack = false;
                if (capabilities.contains("completion")) {
                    usableToPack = true;
                    Utilities.putModel(tagContext, where, modelMagidId, OllamaChatModel.builder()
                            .modelName(model)
                            .baseUrl(url)
                            .timeout(timeoutDuration)
                            .build());
                    Utilities.putModelAttribute(tagContext, modelMagidId, Constants.STATUS_ATTR, Constants.ModelStatus.OK.toString());
                    Utilities.putModelName(tagContext, modelMagidId, model);
                    Utilities.putStreamingModel(tagContext, where, modelMagidId, OllamaStreamingChatModel.builder()
                            .modelName(model)
                            .baseUrl(url)
                            .timeout(timeoutDuration)
                            .build());
                    Utilities.putModelAttribute(tagContext, modelMagidId, Constants.STATUS_ATTR, Constants.ModelStatus.OK_STREAMING.toString());
                    decisionOnly = false;
                }
                if (capabilities.contains("decision")) {
                    usableToPack = true;
                    Utilities.putDecisionModel(tagContext, where, modelMagidId, OllamaDecisionModel.builder()
                            .modelName(model)
                            .baseUrl(url)
                            .timeout(timeoutDuration)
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

        Utilities.putModelAttribute(tagContext,  modelMagidId, Constants.GUIDELINE_ATTR, getAttributeAsString(Constants.GUIDELINE_ATTR));


        return TagProcessorResult.emptyMapWithTextField();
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

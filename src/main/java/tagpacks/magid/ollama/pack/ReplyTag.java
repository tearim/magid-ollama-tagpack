package tagpacks.magid.ollama.pack;

import com.zarterstein.magid.api.streams.TagStream;
import com.zarterstein.magid.api.tags.*;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.LangChain4jException;
import dev.langchain4j.exception.ModelNotFoundException;
import dev.langchain4j.exception.TimeoutException;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.model.output.FinishReason;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * {@code <olla-reply request="…" [persona="…"] [model-id="…"] [stream="no"] [warm-up="…"] [fallback="…"]/>}: asks a
 * model configured by {@code <olla-config>} and prints its answer.
 * <ul>
 *   <li>{@code request}: what the model is asked (evaluated, so {@code {question}} works);</li>
 *   <li>{@code persona}: the id of a persona defined by {@code <olla-persona>}, the role the model answers in; an
 *   undefined persona is logged, and the model answers without one;</li>
 *   <li>{@code model-id}: the {@code id} of an {@code <olla-config>}; without it, the default model;</li>
 *   <li>{@code stream}: {@code no} asks for the whole answer at once even when the client takes streamed texts (for a
 *   reply the story needs whole);</li>
 *   <li>{@code warm-up}: what a streamed reply shows until the model's first words (e.g. "The butler is answering…");
 *   without it, nothing;</li>
 *   <li>{@code fallback}: what the reply shows if the model can't answer (the error goes to the log); without it,
 *   nothing.</li>
 * </ul>
 * <p>
 * <b>When the model can't answer</b>, the story goes on with the {@code fallback}:
 * </p>
 * <ul>
 *   <li>the model was configured but the server doesn't have it, or couldn't be reached
 *   ({@link Constants.ModelStatus#NOT_FOUND}, {@link Constants.ModelStatus#GENERIC_ERROR}): the model isn't asked;</li>
 *   <li>a streamed answer fails: the stream ends as failed, showing the fallback ({@link ReplyStreamHandler});</li>
 *   <li>an unstreamed answer times out, comes back empty, or stops before its end (any finish reason but
 *   {@code STOP}, e.g. the model's length limit): the fallback is printed in place of the answer.</li>
 * </ul>
 * <p>
 * A model id that no {@code <olla-config>} set up (no status) is the author's error, and the story stops.
 * </p>
 * The system message is the model's guideline, then the persona's rule (none if both are empty, so the model's own
 * defaults apply); the request is the user message.
 * <p>
 * In a description the answer joins the text around it; in an action it is narrated. Each rendering asks the model
 * again: a description is rendered again on every action in its scene.
 * </p>
 * <p>
 * <b>Streaming</b> (development-docs/STREAMING-DESIGN.md §12): when the client takes streamed texts, the reply is the
 * stream's placeholder and the answer arrives token by token ({@link ReplyStreamHandler}); the response doesn't wait
 * for the model. Otherwise (the client doesn't stream, the session's limit of open streams is reached, {@code
 * stream="no"}, or a model configured before the pack kept streaming twins) the model is asked for the whole answer
 * and the tag waits for it.
 * </p>
 *
 * @author Mark-Marion Gondelman (Creator)
 * @author JavaDocs: Claude Code (Model: claude-opus-5-5)
 * @author Refactoring: Claude Code (agentic refactoring)
 */
@MagidXmlTag(target = "reply", types = {SemanticType.TEXT_GENERATOR, SemanticType.DYNAMIC_GENERATOR})
public class ReplyTag extends MagidTag {
    private static Logger logger = Logger.getLogger(ReplyTag.class.getName());
    /**
     * Asks the model and returns its answer as the text.
     *
     * @return the model's answer, joining the text before it; the {@code fallback} if the model can't answer
     * @throws BadTagAttributeException if no {@code <olla-config>} set up the model {@code model-id} names
     * @throws TagException             if there is no {@code model-id} and no default model was set up
     */
    @Override
    public Map<String, String> process(TagElement element, String context) {
        return TagProcessorResult.mapWithTextOnly(reply(element));
    }

    /** In an action: the answer is narrated. */
    @Override
    public Outcome execute() {
        narrate(reply(element));
        return Outcome.proceed();
    }

    /** Asks the model; see {@link #process}. */
    private String reply(TagElement element) {
        appendToLastText = true;
        String personaTagAttr = getAttributeAsString("persona");
        String persona = Utilities.getPersonaRule(tagContext, personaTagAttr);
        if (!personaTagAttr.isEmpty() && persona.isEmpty()) {
            logger.warning("Persona with `" + personaTagAttr + "` is empty. Did you set it up with <olla-persona>?");
        }
        String request = getAttributeAsString("request");
        String modelId = getAttributeAsString("model-id");
        Constants.ModelStatus status = Utilities.requireModelStatus(tagContext, element, modelId);
        boolean allowStreaming = false;
        switch (status) {
            case DECISION_ONLY:
                logger.warning("The model you requested to produce an answer (`"+modelId+"`) is decision only model ");
            case NOT_FOUND, GENERIC_ERROR:  {
                return getAttributeAsString(Constants.FALLBACK_ATTR);
            }
            case OK_STREAMING:
                allowStreaming = true;
        }
        OllamaChatModel ollamaChatModel = Utilities.getModel(tagContext, modelId);
        String guideline = Utilities.getModelAttribute(tagContext, modelId, "guideline");
        if (!guideline.isEmpty()) {
            guideline = guideline + "; ";
        }
        if (ollamaChatModel == null) {
            throw Utilities.noModelConfigured(element, modelId);
        }
        // the system message: the guideline, then the persona; none if both are empty (the model's own defaults)
        String system = (guideline + persona).strip();
        String fallback = getAttributeAsString(Constants.FALLBACK_ATTR);
        if (system.endsWith(";")) {
            system = system.substring(0, system.length() - 1).strip();
        }
        List<ChatMessage> messages = new ArrayList<>();
        if (!system.isEmpty()) {
            messages.add(new SystemMessage(system));
        }
        messages.add(new UserMessage(request));
        TagStream stream = null;
        try {
            // Everything the stream's handler needs is read above: it runs on langchain4j's thread, apart from the story.
            if (!"no".equalsIgnoreCase(getAttributeAsString(Constants.STREAM_ATTR).strip()) && allowStreaming) {
                StreamingChatModel streamingModel = Utilities.getStreamingModel(tagContext, modelId);
                if (streamingModel != null) {
                    stream = tagContext.streams().open();

                    if (stream.isOpen()) {
                        String warmUp = getAttributeAsString(Constants.WARM_UP_ATTR);
                        stream.warmUp(warmUp);   // shown until the model's first token
                        streamingModel.chat(messages, new ReplyStreamHandler(stream, fallback));
                        return stream.placeholder();
                    }
                }
            }
            ChatResponse response = ollamaChatModel.chat(messages);
            if (response == null || response.aiMessage().text() == null || response.aiMessage().text().isEmpty()
                    || FinishReason.STOP != response.metadata().finishReason()) {
                return fallback;
            }
            return response.aiMessage().text();
        } catch (TimeoutException e) {
            logger.warning("Model `" + modelId + "` timed out: " + e.getMessage());
            return fail(stream, fallback);
        } catch (ModelNotFoundException e) {            // removed from the server after its list was cached
            Utilities.putModelAttribute(tagContext, modelId, Constants.STATUS_ATTR, Constants.ModelStatus.NOT_FOUND.name());
            logger.warning("Model `" + modelId + "` is gone from the server: " + e.getMessage());
            return fail(stream, fallback);
        } catch (HttpException e) {                     // Ollama answered 4xx/5xx, e.g. out of memory
            logger.warning("Ollama refused model `" + modelId + "` (" + e.statusCode() + "): " + e.getMessage());
            return fail(stream, fallback);
        } catch (LangChain4jException e) {              // anything else langchain4j reports
            logger.warning("Model `" + modelId + "` failed: " + e);
            return fail(stream, fallback);
        } catch (
                RuntimeException e) {                  // a refused connection may arrive unwrapped: check this with Ollama stopped
            logger.warning("Model `" + modelId + "` could not be reached. Error: " + e);
            return fail(stream, fallback);
        }
    }

    /**
     * Gives up on the answer: ends the stream, if one was opened, as failed with the fallback, so it doesn't stay open
     * with its warm-up message until the server's {@code magid.streams.timeout}.
     *
     * @param stream   the reply's stream; {@code null} if none was opened
     * @param fallback the reply's {@code fallback}
     * @return the fallback, as the reply's text
     */
    private String fail (TagStream stream, String fallback) {
        if ( stream != null && stream.isOpen()) {
            stream.fail(fallback);
        }
        return fallback;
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

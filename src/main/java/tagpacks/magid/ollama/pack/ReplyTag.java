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
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.model.output.FinishReason;
import tagpacks.magid.ollama.pack.utilities.Utilities;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import static com.zarterstein.magid.api.tags.AttributeRequired.YES;
import static com.zarterstein.magid.api.tags.AttributeType.DECIMAL;
import static com.zarterstein.magid.api.tags.AttributeType.SWITCH;

/**
 * {@code <olla-reply>}: asks a model configured by {@code <olla-cfg>} and prints its answer.
 * <pre>{@code
 * <olla-persona id="butler" rule="You are a butler. You answer politely, in two sentences."/>
 * ...
 * <description>
 *     The butler bows. <olla-reply request="{question}" persona="butler" model-id="clerk" warm-up="The butler thinks…"
 *     temperature="0.4" fallback="The butler says nothing."/>
 * </description>
 * }</pre>
 * <ul>
 *   <li>{@code request}: what the model is asked;</li>
 *   <li>{@code persona}: the id of an {@code <olla-persona>}, the role the model answers in; an undefined one is
 *   logged, and the model answers without a role;</li>
 *   <li>{@code model-id}: the {@code id} of an {@code <olla-cfg>}; without it, the default model. A model that was
 *   never configured stops the story;</li>
 *   <li>{@code warm-up}: what a streamed reply shows until the model's first words;</li>
 *   <li>{@code fallback}: what the reply shows if the model can't answer (it is missing or unreachable, it times out,
 *   its answer is empty or cut off); without it, nothing. The error goes to the log;</li>
 *   <li>{@code temperature}: how freely this reply is worded, a number from 0 up (0: the most likely answer every
 *   time); without it, or with a value that isn't such a number (logged), the model's ({@code <olla-cfg>});</li>
 *   <li>{@code stream="no"}: wait for the whole answer even when the client takes streamed texts. Magid's yes/no
 *   rule: written, only {@code yes}, {@code true}, {@code 1} and {@code enabled} stream.</li>
 * </ul>
 * <p>
 * When the client takes streamed texts, the answer arrives word by word after the scene ({@link ReplyStreamHandler});
 * otherwise the tag waits for the whole answer.
 * </p>
 * <p>
 * In a description the answer joins the text around it; in an action it is narrated. A description is rendered again
 * on every action in its scene, and each rendering asks the model again.
 * </p>
 * The model's system message is its {@code guideline} ({@code <olla-cfg>}), then the persona's rule.
 *
 * @author Mark-Marion Gondelman (Creator)
 * @author JavaDocs: Claude Code (Model: claude-opus-5-5)
 * @author Refactoring: Claude Code (agentic refactoring)
 */
@MagidXmlTag(target = "reply", types = {SemanticType.TEXT_GENERATOR, SemanticType.DYNAMIC_GENERATOR})
@MagidAttribute(name = "request", required = YES, description = "What the model is asked")
@MagidAttribute(name = "persona", refersTo = "persona",
                description = "The id of an <olla-persona>: the role the model answers in")
@MagidAttribute(name = "model-id", refersTo = "model",
                description = "The id of the <olla-cfg> whose model answers; without it, the default model")
@MagidAttribute(name = "warm-up", description = "What a streamed reply shows until the model's first words")
@MagidAttribute(name = "fallback", description = "What the reply shows if the model can't answer; without it, nothing")
@MagidAttribute(name = "temperature", type = DECIMAL,
                description = "How freely this reply is worded, from 0 up; without it, the model's")
@MagidAttribute(name = "stream", type = SWITCH, defaultValue = "yes",
                description = "no: wait for the whole answer, even where the reader's client takes streamed texts")
public class ReplyTag extends MagidTag {
    private static Logger logger = Logger.getLogger(ReplyTag.class.getName());
    /**
     * Asks the model and returns its answer as the text.
     *
     * @return the model's answer, joining the text before it; the {@code fallback} if the model can't answer
     * @throws BadTagAttributeException if no {@code <olla-cfg>} set up the model {@code model-id} names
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
        // null: the temperature <olla-cfg> gave the model
        Double temperature = Utilities.parseTemperature(getAttributeAsString(Constants.TEMPERATURE_ATTR));
        if ( temperature == null && !getAttributeAsString(Constants.TEMPERATURE_ATTR).isBlank() ) {
            logger.warning("`" + element.name() + "`: temperature `" + getAttributeAsString(Constants.TEMPERATURE_ATTR)
                    + "` is not a number from 0 up, so the reply is asked at the model's temperature");
        }
        Constants.ModelStatus status = Utilities.requireModelStatus(tagContext, element, modelId);
        boolean allowStreaming = false;
        switch (status) {
            case DECISION_ONLY:
                logger.warning("The model you requested to produce an answer (`"+modelId+"`) is decision only model ");
            case NOT_FOUND, GENERIC_ERROR:  {
                return getAttributeAsString(Constants.FALLBACK_ATTR);
            }
            case OK_STREAMING: case OK_STREAMING_AND_DECISION:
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
        // the model's own settings (<olla-cfg>) stay; only a temperature given here replaces the model's
        ChatRequest chatRequest = ChatRequest.builder()
                .messages(messages)
                .parameters(ChatRequestParameters.builder().temperature(temperature).build())
                .build();
        TagStream stream = null;
        try {
            // Everything the stream's handler needs is read above: it runs on langchain4j's thread, apart from the story.
            if ((!element.hasAttribute(Constants.STREAM_ATTR) || tagContext.isEnabled(getAttributeAsString(Constants.STREAM_ATTR).strip())) && allowStreaming) {
                StreamingChatModel streamingModel = Utilities.getStreamingModel(tagContext, modelId);
                if (streamingModel != null) {
                    stream = tagContext.streams().open();

                    if (stream.isOpen()) {
                        String warmUp = getAttributeAsString(Constants.WARM_UP_ATTR);
                        stream.warmUp(warmUp);   // shown until the model's first token
                        streamingModel.chat(chatRequest, new ReplyStreamHandler(stream, fallback));
                        return stream.placeholder();
                    }
                }
            }
            ChatResponse response = ollamaChatModel.chat(chatRequest);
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

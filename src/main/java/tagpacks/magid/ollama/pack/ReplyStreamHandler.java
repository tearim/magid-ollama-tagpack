package tagpacks.magid.ollama.pack;

import com.zarterstein.magid.api.streams.TagStream;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;

/**
 * Feeds a streamed {@code <olla-reply>} (development-docs/STREAMING-DESIGN.md §12): each token the model sends is
 * appended to the reply's {@link TagStream}, the complete answer ends it, an error ends it as failed with the tag's
 * {@code default}. When the stream is cancelled (the scene changed), it cancels the model's answer, so no more tokens
 * are generated for it.
 * <p>
 * langchain4j calls it on its own thread: it touches nothing but its stream, never the story or the session.
 * </p>
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (agentic implementation)
 */
final class ReplyStreamHandler implements StreamingChatResponseHandler {

    private static final System.Logger LOG = System.getLogger(ReplyStreamHandler.class.getName());

    private final TagStream stream;
    private final String fallback;

    /**
     * @param stream   the reply's stream; its warm-up message, if any, is set by {@code ReplyTag} and replaced by the
     *                 first token (the stream does that)
     * @param fallback what the reply shows if the model fails ({@code fallback}); {@code ""} for nothing
     */
    ReplyStreamHandler(TagStream stream, String fallback) {
        this.stream = stream;
        this.fallback = fallback == null ? "" : fallback;
    }

    /** A token, with the handle that cancels the answer: cancelled once the stream is. */
    @Override
    public void onPartialResponse(PartialResponse partial, PartialResponseContext context) {
        if (stream.isCancelled()) {
            context.streamingHandle().cancel();
            return;
        }
        stream.append(partial.text());
    }

    /** A token from a model that offers no handle: appended while the stream is open. */
    @Override
    public void onPartialResponse(String token) {
        if (!stream.isCancelled()) {
            stream.append(token);
        }
    }

    @Override
    public void onCompleteResponse(ChatResponse response) {
        String text = response == null || response.aiMessage() == null ? null : response.aiMessage().text();
        stream.done(text);
    }

    /** The error goes to the log, never into the story's text. */
    @Override
    public void onError(Throwable error) {
        LOG.log(System.Logger.Level.WARNING, "magid-ollama-pack: a streamed reply failed: " + error, error);
        stream.fail(fallback);
    }
}

package tagpacks.magid.ollama.pack;

import com.zarterstein.magid.api.streams.TagStream;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.StreamingHandle;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link ReplyStreamHandler}: what a streamed {@code <olla-reply>} sends to its stream as the model answers
 * (development-docs/STREAMING-DESIGN.md §12). No model runs: the test calls the handler as langchain4j would.
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (agentic implementation)
 */
class ReplyStreamHandlerTest {

    /** Records what the handler sends. */
    private static final class Recorder implements TagStream {
        final List<String> appended = new ArrayList<>();
        boolean cancelled;
        String doneWith;
        boolean done;
        String failedWith;

        @Override public String id() { return "rec"; }
        @Override public boolean isOpen() { return true; }
        @Override public boolean isCancelled() { return cancelled; }
        @Override public void warmUp(String text) { }
        @Override public void append(String text) { appended.add(text); }
        @Override public void done(String wholeText) { done = true; doneWith = wholeText; }
        @Override public void fail(String fallback) { failedWith = fallback; }
    }

    /** The model's handle for one answer. */
    private static final class Handle implements StreamingHandle {
        boolean cancelled;

        @Override public void cancel() { cancelled = true; }
        @Override public boolean isCancelled() { return cancelled; }
    }

    private final Recorder stream = new Recorder();
    private final Handle handle = new Handle();
    private final ReplyStreamHandler handler = new ReplyStreamHandler(stream, "The wizard is silent.");

    private void token(String text) {
        handler.onPartialResponse(new PartialResponse(text), new PartialResponseContext(handle));
    }

    private static ChatResponse answer(String text) {
        return ChatResponse.builder().aiMessage(AiMessage.from(text)).build();
    }

    @Test
    void tokensAreAppendedInOrder() {
        token("The ");
        token("tower");

        assertEquals(List.of("The ", "tower"), stream.appended);
    }

    @Test
    void tokensWithoutAHandleAreAppended() {
        handler.onPartialResponse("The ");

        assertEquals(List.of("The "), stream.appended);
    }

    @Test
    void theCompleteAnswerEndsTheStreamWithItsText() {
        token("The ");

        handler.onCompleteResponse(answer("The tower."));

        assertEquals("The tower.", stream.doneWith);
    }

    @Test
    void anAnswerWithoutTextEndsTheStreamWithWhatWasAppended() {
        handler.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("")).build());

        assertTrue(stream.done);
    }

    @Test
    void anErrorEndsTheStreamWithTheDefault() {
        handler.onError(new RuntimeException("connection refused"));

        assertEquals("The wizard is silent.", stream.failedWith);
    }

    @Test
    void anErrorWithoutADefaultShowsNothing() {
        new ReplyStreamHandler(stream, null).onError(new RuntimeException("connection refused"));

        assertEquals("", stream.failedWith);
    }

    @Test
    void aCancelledStreamTakesNoMoreTokens() {
        token("The ");
        stream.cancelled = true;

        token("tower");

        assertEquals(List.of("The "), stream.appended);
    }

    @Test
    void aCancelledStreamCancelsTheAnswer() {
        stream.cancelled = true;

        token("The ");

        assertTrue(handle.cancelled);
    }

    @Test
    void anOpenStreamLeavesTheAnswerRunning() {
        token("The ");

        assertFalse(handle.cancelled);
    }
}

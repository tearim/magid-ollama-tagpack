package tagpacks.magid.ollama.pack;

import com.zarterstein.magid.api.tags.MagidTag;
import com.zarterstein.magid.api.tags.MagidXmlTag;
import com.zarterstein.magid.api.tags.Outcome;
import com.zarterstein.magid.api.tags.SemanticType;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagProcessorResult;

import java.util.Map;

/**
 * {@code <olla-hello/>}: prints a greeting from the pack magid-ollama-pack. Use this tag for initial testing. If the system sees it,
 * it means that Ollama-Tagpack is ready to serve, and you can develop further!
 * Don't forget, though: you'll need either an API keep for a cloude or a local LLM running.
 * This pack comes without an Ollama (or a llama; for that you better visit Peru).
 */
@MagidXmlTag(target = "hello", types = {SemanticType.TEXT_GENERATOR})
public class HelloTag extends MagidTag {


    /** In a narration block ({@code <description>}, {@code <show>}): the text joins the text around it. */
    @Override
    public Map<String, String> process(TagElement element, String context) {
        appendToLastText = true;
        return TagProcessorResult.mapWithTextOnly(Constants.GREETING);
    }

    /** In an action: the text is narrated. */
    @Override
    public Outcome execute() {
        narrate(Constants.GREETING);
        return Outcome.proceed();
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

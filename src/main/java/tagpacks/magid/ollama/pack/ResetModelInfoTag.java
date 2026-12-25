package tagpacks.magid.ollama.pack;

import com.zarterstein.magid.api.tags.*;
import tagpacks.magid.ollama.pack.utilities.Utilities;

import java.util.Map;
import java.util.logging.Logger;

import static com.zarterstein.magid.api.tags.AttributeRequired.YES;
import static com.zarterstein.magid.api.tags.AttributeType.URL;

/**
 * {@code <olla-reset-model-info for-url="…"/>}: asks an Ollama server again which models it has. Use it for a model
 * that was pulled, or a server that came up, after the session first asked.
 * <pre>{@code
 * <action id="try-again">
 *     <olla-reset-model-info for-url="http://localhost:11434"/>
 *     <olla-cfg url="http://localhost:11434" model="llama3" id="clerk"/>
 * </action>
 * }</pre>
 * <ul>
 *   <li>{@code for-url}: the server, as in {@code <olla-cfg url="…">}; without it, the tag logs a warning and does
 *   nothing.</li>
 * </ul>
 * It renews only the server's list: run the model's {@code <olla-cfg>} again after it, as above, or the model keeps
 * its old status. It runs in an action or {@code <on-entry>} and prints nothing.
 *
 * @author Mark-Marion Gondelman (Creator)
 * @author JavaDocs: Claude Code (Model: claude-opus-5-5)
 */
@MagidXmlTag(target = "reset-model-info", types = {SemanticType.DYNAMIC_GENERATOR})
@MagidAttribute(name = "for-url", required = YES, type = URL,
                description = "The Ollama server to ask again which models it has")
public class ResetModelInfoTag extends MagidTag {
    private static final Logger logger = Logger.getLogger(ResetModelInfoTag.class.getName());

    /**
     * Asks the server named by {@code for-url} for its models again.
     *
     * @return no text
     */
    @Override
    public Map<String, String> process(TagElement element, String context) {
        String url = getAttributeAsString("for-url");
        if ( url.isEmpty() ) {
            logger.warning("tag `olla-reset-model-info`: Attribute `for-url` is empty. Nothing is done.");
        } else {
            Utilities.determineAvailableModels(tagContext, url, true);
        }
        return TagProcessorResult.emptyMapWithTextField();
    }

    @Override
    public boolean newLine() {
        return false;
    }

    @Override
    public boolean zeroLength() {
        return true;
    }
}

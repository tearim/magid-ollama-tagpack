package tagpacks.magid.ollama.pack;

import com.zarterstein.magid.api.tags.*;

import java.util.Map;
import java.util.logging.Logger;

/**
 * {@code <olla-reset-model-info for-url="…"/>}: asks an Ollama server again which models it has, for this session
 * ({@link Utilities#determineAvailableModels}). For a model pulled after the session first asked, or a server that was
 * down then.
 * <ul>
 *   <li>{@code for-url}: the Ollama server, as in {@code <olla-config url="…">}; without it, the tag logs a warning and
 *   does nothing.</li>
 * </ul>
 * It renews only the list. A model {@code <olla-config>} already found missing keeps its status
 * {@link Constants.ModelStatus#NOT_FOUND} until an {@code <olla-config>} with its id runs again.
 * An action tag ({@code <on-entry>}, an action): it prints nothing.
 *
 * @author Mark-Marion Gondelman (Creator)
 * @author JavaDocs: Claude Code (Model: claude-opus-5-5)
 */
@MagidXmlTag(target = "reset-model-info", types = {SemanticType.DYNAMIC_GENERATOR})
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

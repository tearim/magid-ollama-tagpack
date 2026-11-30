package tagpacks.magid.ollama.pack;

import com.zarterstein.magid.api.symbols.SymbolRef;
import com.zarterstein.magid.api.tags.*;

import java.util.Map;

/**
 * {@code <olla-persona id="…" rule="…"/>}: defines a persona, the role a model plays when {@code <olla-reply
 * persona="…">} asks it something: "You are a butler. You speak politely, …".
 * <p>
 * The persona is a reference, {@code ^ai-persona/<id>} (DECISIONS.md D20), so the story can also print it
 * ({@code {^ai-persona/butler}}). Like every reference it isn't saved: after a restore, it exists again once the tag
 * runs again (e.g. in the scene's {@code <on-entry>}).
 * </p>
 * An action tag ({@code <on-entry>}, an action): in a description it is skipped, as it prints nothing.
 *
 * @author Mark-Marion Gondelman (Creator)
 * @author JavaDocs: Claude Code (Model: claude-opus-5-5)
 */
@MagidXmlTag(target = "persona", types = {SemanticType.DYNAMIC_GENERATOR})
public class PersonaTag extends MagidTag {

    /**
     * Defines the persona {@code ^ai-persona/<id>} with the (evaluated) rule.
     *
     * @return no text
     * @throws MissingTagAttributeException if {@code id} or {@code rule} is missing
     */
    @Override
    public Map<String, String> process(TagElement element, String context) {
        if ( !element.hasAttribute("id") ) {
            throw new MissingTagAttributeException(element, "id", "the persona's name, e.g. butler");
        }
        if ( !element.hasAttribute("rule") ) {
            throw new MissingTagAttributeException(element, "rule", "who the persona is and how it speaks");
        }
        tagContext.symbols().set(Constants.PERSONA_PREFIX + element.attribute("id"), getAttributeValue("rule"));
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

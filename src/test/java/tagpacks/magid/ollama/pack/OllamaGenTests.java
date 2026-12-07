package tagpacks.magid.ollama.pack;

import com.zarterstein.magid.api.expressions.EvaluatorInterface;
import com.zarterstein.magid.api.som.StoryObjectModel;
import com.zarterstein.magid.api.symbols.SymbolPinax;
import com.zarterstein.magid.api.tags.*;
import tagpacks.magid.ollama.pack.utilities.Utilities;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

public class OllamaGenTests {
    static void main() {
        TagContext tagContext = new TagContext() {
            StoryObjectStash storyObjectStash = new StoryObjectStash() {

                final Map<String, Object> stash = new HashMap<>();
                @Override
                public Object get(String key) {
                    return stash.get(key);
                }

                @Override
                public boolean has(String key) {
                    return stash.containsKey(key);
                }

                @Override
                public void put(String key, Object value) {
                    stash.put(key, value);
                }

                @Override
                public void remove(String key) {
                    stash.remove(key);
                }

                @Override
                public Set<String> keys() {
                    return Set.copyOf(stash.keySet());
                }

                @Override
                public void clear() {
                    stash.clear();
                }
            };

            @Override
            public StoryObjectModel som() {
                return null;
            }

            @Override
            public SymbolPinax symbols() {
                return null;
            }

            @Override
            public EvaluatorInterface evaluator() {
                return null;
            }

            @Override
            public String blockName() {
                return "";
            }

            @Override
            public Outcome executeBlock(List<TagNode> nodes) {
                return null;
            }

            @Override
            public TagProcessorResultInterface renderBlock(List<TagNode> nodes) {
                return null;
            }

            @Override
            public Logger logger() {
                return null;
            }

            @Override
            public StoryObjectStash stash() {
               return storyObjectStash;
            }
        };
        String url = "http://localhost:11434";
        Utilities.determineAvailableModels( tagContext, url);
        for ( String key : tagContext.stash().keys() ) {
            System.out.println("Key: " + key + " : "+tagContext.stash().get(key));
        }

        System.out.println("did you get it? " + tagContext.pluginProps().get("TEST"));

        Utilities.determineModelCapabilities(tagContext, url, "d3:2b");
        Utilities.determineModelCapabilities(tagContext, url, "eriktonon/gemma4-uncensored:12b");
        Utilities.determineModelCapabilities(tagContext, url, "qwen3.5:27b");
    }
}

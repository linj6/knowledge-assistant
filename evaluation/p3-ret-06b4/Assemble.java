import com.lnjecit.knowledge.assistant.rag.context.AssembledContext;
import com.lnjecit.knowledge.assistant.rag.context.ContextBuilder;
import com.lnjecit.knowledge.assistant.rag.context.ContextProperties;
import com.lnjecit.knowledge.assistant.rag.context.SelectedEvidence;
import com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk;
import java.util.Arrays;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

class Assemble {
    public static void main(String[] args) throws Exception {
        JsonMapper mapper = JsonMapper.builder().build();
        RankedChunk[] chunks = mapper.readValue(System.in.readAllBytes(), RankedChunk[].class);
        AssembledContext result = new ContextBuilder(new ContextProperties()).build(Arrays.asList(chunks));
        System.out.println(mapper.writeValueAsString(Map.of(
                "ids", result.selectedEvidence().stream().map(SelectedEvidence::chunkId).map(String::valueOf).toList(),
                "tokens", result.usage().estimatedTokens(), "excluded", result.excludedByBudget())));
    }
}

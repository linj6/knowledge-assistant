import com.lnjecit.knowledge.assistant.rag.context.*;
import com.lnjecit.knowledge.assistant.rag.generation.AnswerGenerator;
import com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk;
import java.util.Arrays;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

class Prepare {
    public static void main(String[] args) throws Exception {
        JsonMapper mapper = JsonMapper.builder().build();
        var input = mapper.readTree(System.in.readAllBytes());
        RankedChunk[] chunks = mapper.treeToValue(input.get("chunks"), RankedChunk[].class);
        AssembledContext context = new ContextBuilder(new ContextProperties()).build(Arrays.asList(chunks));
        var prompt = new AnswerGenerator(null).prompt(input.get("question").asString(), context, null);
        System.out.write(mapper.writeValueAsBytes(Map.of(
                "ids", context.selectedEvidence().stream().map(e -> e.chunkId().toString()).toList(),
                "tokens", context.usage().estimatedTokens(),
                "messages", java.util.List.of(
                        Map.of("role", "system", "content", prompt.getInstructions().get(0).getText()),
                        Map.of("role", "user", "content", prompt.getInstructions().get(1).getText())))));
    }
}

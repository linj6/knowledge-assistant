import com.lnjecit.knowledge.assistant.ingestion.parser.MarkdownDocumentParser;
import com.lnjecit.knowledge.assistant.ingestion.parser.TxtDocumentParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

class ParseSections {
    public static void main(String[] args) throws Exception {
        var markdown = new MarkdownDocumentParser();
        var plainText = new TxtDocumentParser();
        for (String entry : args) {
            Path file = Path.of(entry);
            byte[] bytes = Files.readAllBytes(file);
            var document = (entry.endsWith(".md") ? markdown : plainText).parse(bytes);
            for (var fragment : document.fragments()) {
                var span = fragment.span();
                System.out.printf("%s\t%d\t%d", file.getFileName(), span.start(), span.end());
                for (var heading : fragment.headingPath()) {
                    String encoded = Base64.getEncoder().encodeToString(heading.text().getBytes(StandardCharsets.UTF_8));
                    System.out.printf("\t%d:%d:%d:%s", heading.level(), heading.span().start(),
                            heading.span().end(), encoded);
                }
                System.out.println();
            }
        }
    }
}

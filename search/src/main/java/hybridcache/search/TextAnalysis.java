package hybridcache.search;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;

/** Splits text into words. The index, the queries and the cache all use the one analyzer named here (D16). */
public final class TextAnalysis {
    static final String FIELD = "text";

    private final Analyzer analyzer = new StandardAnalyzer();

    Analyzer analyzer() {
        return analyzer;
    }

    /** Each word of the text and how often it occurs. O(length of the text). */
    public Map<String, Integer> termCounts(String text) {
        Map<String, Integer> counts = new HashMap<>();
        try (TokenStream words = analyzer.tokenStream(FIELD, text)) {
            CharTermAttribute word = words.addAttribute(CharTermAttribute.class);
            words.reset();
            while (words.incrementToken()) {
                counts.merge(word.toString(), 1, Integer::sum);
            }
            words.end();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return counts;
    }

    /** The different words of a query. */
    public Set<String> queryTerms(String text) {
        return termCounts(text).keySet();
    }
}

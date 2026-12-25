package hybridcache.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JsonTest {
    @Test
    void writesMapsInTheirOwnOrderAndListsAndValues() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("b", 1);
        m.put("a", List.of(2L, true, "x"));
        m.put("c", null);
        m.put("d", 0.5);
        assertEquals("{\"b\":1,\"a\":[2,true,\"x\"],\"c\":null,\"d\":0.5}", Json.write(m));
    }

    @Test
    void escapesQuotesBackslashesAndControlCharacters() {
        // A real ESCI title: Fani 40 Pcs 3"Grosgrain Ribbon ...
        assertEquals("\"3\\\"Grosgrain\"", Json.write("3\"Grosgrain"));
        assertEquals("\"a\\\\b\"", Json.write("a\\b"));
        assertEquals("\"\\n\\r\\t\\u0001\\u001f\"", Json.write("\n\r\t\u0001\u001f"));
    }

    @Test
    void escapesWhatCouldEndAScriptTag() {
        assertEquals("\"\\u003c/script\\u003e \\u0026\"", Json.write("</script> &"));
        assertEquals("\"\\u2028\\u2029\"", Json.write("\u2028\u2029"));
    }

    @Test
    void keepsOtherTextAsItIs() {
        assertEquals("\"Café 東京 ünïcode\"", Json.write("Café 東京 ünïcode"));
    }

    @Test
    void refusesWhatJsonCannotHold() {
        assertThrows(IllegalArgumentException.class, () -> Json.write(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> Json.write(Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> Json.write(Map.of(1, "x")));
        assertThrows(IllegalArgumentException.class, () -> Json.write(new Object()));
    }

    @Test
    void writesALongListInOrder() {
        Integer[] numbers = new Integer[100];
        Arrays.setAll(numbers, i -> i);
        String out = Json.write(List.of(numbers));
        assertEquals(100, out.split(",").length);
        assertEquals("[0,1,", out.substring(0, 5));
    }
}

package com.example.skydive.live;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class GeminiTest {
    @Test public void offersTextOnFailureOnly() {
        for (String reason : new String[]{"connectionFailed", "channelClosed", "serviceError", "replyFailed"})
            assertTrue(reason, GeminiKt.shouldOfferGemini(reason));
        for (String reason : new String[]{"stopped", "hangup", "safetyBlocked", "phoneDisconnected", "confirmation"})
            assertFalse(reason, GeminiKt.shouldOfferGemini(reason));
    }

    @Test public void readsOnlyFinalModelText() throws Exception {
        JSONObject response = new JSONObject("{steps:[{type:'user_input',content:[{type:'text',text:'prompt'}]},"
            + "{type:'model_output',content:[{type:'thought',text:'hidden'},{type:'text',text:'answer'}]}]}");
        assertEquals("answer", GeminiKt.geminiText(response));
        assertEquals("", GeminiKt.geminiText(response.put("status", "failed")));
    }

    @Test public void handlesOutputsAndEmptyResults() throws Exception {
        assertEquals("hello", GeminiKt.geminiText(new JSONObject("{outputs:[{type:'text',text:'hello'}]}")));
        assertEquals("", GeminiKt.geminiText(new JSONObject()));
    }
}

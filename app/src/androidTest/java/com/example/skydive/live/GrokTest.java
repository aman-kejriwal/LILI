package com.example.skydive.live;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class GrokTest {
    @Test public void readsAssistantMessage() throws Exception {
        JSONObject response = new JSONObject("{choices:[{index:0,finish_reason:'stop',"
            + "message:{role:'assistant',content:'  answer  ',reasoning_content:'hidden'}}]}");
        assertEquals("answer", GrokKt.grokText(response));
    }

    @Test public void readsContentParts() throws Exception {
        JSONObject response = new JSONObject("{choices:[{message:{content:["
            + "{type:'text',text:'a'},{type:'image_url',image_url:{}},{type:'text',text:'b'}]}}]}");
        assertEquals("a\nb", GrokKt.grokText(response));
    }

    @Test public void handlesEmptyAndFilteredResults() throws Exception {
        assertEquals("", GrokKt.grokText(new JSONObject()));
        assertEquals("", GrokKt.grokText(new JSONObject("{choices:[]}")));
        assertEquals("", GrokKt.grokText(new JSONObject("{choices:[{message:{content:null}}]}")));
        assertEquals("", GrokKt.grokText(new JSONObject(
            "{choices:[{finish_reason:'content_filter',message:{content:'x'}}]}")));
    }

    @Test public void readsErrorMessages() {
        assertEquals("Model not found: grok-x", GrokKt.grokError("{\"code\":\"bad\",\"error\":\"Model not found: grok-x\"}"));
        assertEquals("bad key", GrokKt.grokError("{\"error\":{\"message\":\"bad key\"}}"));
        assertEquals("", GrokKt.grokError("not json"));
    }
}

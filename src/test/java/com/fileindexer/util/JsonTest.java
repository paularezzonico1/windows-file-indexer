package com.fileindexer.util;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonTest {

    @Test
    void writesFlatObjectInInsertionOrder() {
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("status", "ok");
        obj.put("count", 2L);
        obj.put("done", Boolean.TRUE);
        assertEquals("{\"status\":\"ok\",\"count\":2,\"done\":true}", Json.write(obj));
    }

    @Test
    void writesNestedArraysAndObjects() {
        Map<String, Object> inner = new LinkedHashMap<>();
        inner.put("path", "/a/b.txt");
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("results", Arrays.asList(inner));
        assertEquals("{\"results\":[{\"path\":\"/a/b.txt\"}]}", Json.write(obj));
    }

    @Test
    void escapesSpecialCharacters() {
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("text", "line1\nline2\t\"quoted\"\\");
        String json = Json.write(obj);
        assertTrue(json.contains("\\n"));
        assertTrue(json.contains("\\t"));
        assertTrue(json.contains("\\\""));
        assertTrue(json.contains("\\\\"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void parsesObjectWithMixedTypes() {
        Map<String, Object> obj = Json.parseObject(
                "{\"name\":\"*.pdf\",\"limit\":10,\"ratio\":1.5,\"regex\":false,\"extra\":null}");
        assertEquals("*.pdf", obj.get("name"));
        assertEquals(10L, obj.get("limit"));
        assertEquals(1.5, (Double) obj.get("ratio"), 1e-9);
        assertEquals(Boolean.FALSE, obj.get("regex"));
        assertNull(obj.get("extra"));
        assertTrue(obj.containsKey("extra"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void parsesNestedArrays() {
        Map<String, Object> obj = Json.parseObject("{\"items\":[1,2,3],\"nested\":[{\"k\":\"v\"}]}");
        List<Object> items = (List<Object>) obj.get("items");
        assertEquals(Arrays.asList(1L, 2L, 3L), items);
        List<Object> nested = (List<Object>) obj.get("nested");
        assertEquals("v", ((Map<String, Object>) nested.get(0)).get("k"));
    }

    @Test
    void roundTripsEscapedString() {
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("msg", "a\"b\\c\nd");
        String json = Json.write(obj);
        Map<String, Object> parsed = Json.parseObject(json);
        assertEquals("a\"b\\c\nd", parsed.get("msg"));
    }
}

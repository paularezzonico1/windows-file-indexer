package com.fileindexer.cli;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArgsParserTest {

    @Test
    void parsesSpaceSeparatedValues() {
        ArgsParser p = ArgsParser.parse(new String[]{"--watch", "/tmp/dir", "--port", "9100"});
        assertEquals("/tmp/dir", p.get("watch"));
        assertEquals(9100, p.getInt("port", 0));
    }

    @Test
    void parsesEqualsSeparatedValues() {
        ArgsParser p = ArgsParser.parse(new String[]{"--db=/var/index.db", "--rank=size"});
        assertEquals("/var/index.db", p.get("db"));
        assertEquals("size", p.get("rank"));
    }

    @Test
    void treatsTrailingFlagAsBoolean() {
        ArgsParser p = ArgsParser.parse(new String[]{"--query", "*.pdf", "--regex"});
        assertEquals("*.pdf", p.get("query"));
        assertTrue(p.getBool("regex"));
        assertTrue(p.has("regex"));
    }

    @Test
    void flagFollowedByFlagIsBoolean() {
        ArgsParser p = ArgsParser.parse(new String[]{"--regex", "--type", "pdf"});
        assertTrue(p.getBool("regex"));
        assertEquals("pdf", p.get("type"));
    }

    @Test
    void defaultsAreReturnedForMissingKeys() {
        ArgsParser p = ArgsParser.parse(new String[]{});
        assertEquals("localhost", p.get("host", "localhost"));
        assertEquals(9099, p.getInt("port", 9099));
        assertFalse(p.has("watch"));
        assertFalse(p.getBool("regex"));
    }

    @Test
    void ignoresNonFlagTokens() {
        ArgsParser p = ArgsParser.parse(new String[]{"garbage", "--port", "8080", "extra"});
        assertEquals(8080, p.getInt("port", 0));
    }
}

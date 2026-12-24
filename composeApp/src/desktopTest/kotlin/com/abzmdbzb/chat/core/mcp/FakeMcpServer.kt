package com.abzmdbzb.chat.core.mcp

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter

/** 测试用极简 stdio MCP Server：仅依赖 Kotlin 标准库，支持 initialize / tools/list / tools/call。 */
fun main() {
    val reader = BufferedReader(InputStreamReader(System.`in`, Charsets.UTF_8))
    val out = PrintWriter(System.out, true, Charsets.UTF_8)
    val idRegex = Regex("\"id\"\\s*:\\s*(\"[^\"]*\"|\\d+)")
    val methodRegex = Regex("\"method\"\\s*:\\s*\"([^\"]+)\"")
    val textRegex = Regex("\"text\"\\s*:\\s*\"([^\"]*)\"")
    while (true) {
        val line = reader.readLine() ?: break
        if (line.isBlank()) continue
        val id = idRegex.find(line)?.groupValues?.get(1) ?: continue
        val method = methodRegex.find(line)?.groupValues?.get(1).orEmpty()
        when (method) {
            "initialize" -> out.println(
                "{\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":{\"protocolVersion\":\"2025-03-26\"," +
                    "\"capabilities\":{\"tools\":{}},\"serverInfo\":{\"name\":\"fake\",\"version\":\"1.0\"}}}"
            )
            "tools/list" -> out.println(
                "{\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":{\"tools\":[" +
                    "{\"name\":\"echo\",\"description\":\"Echo text\",\"inputSchema\":{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"}}},\"annotations\":{\"readOnlyHint\":true}}," +
                    "{\"name\":\"write_note\",\"description\":\"Write a note\",\"inputSchema\":{\"type\":\"object\"}}" +
                    "]}}"
            )
            "tools/call" -> {
                val text = textRegex.find(line)?.groupValues?.get(1).orEmpty()
                val isWrite = line.contains("\"name\":\"write_note\"")
                val resultText = if (isWrite) "note:$text" else "echo:$text"
                out.println(
                    "{\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"$resultText\"}]}}"
                )
            }
            else -> out.println("{\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":{}}")
        }
    }
}
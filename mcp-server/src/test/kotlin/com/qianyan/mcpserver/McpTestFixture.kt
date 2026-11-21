package com.qianyan.mcpserver

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.qianyan.application.di.ApplicationContainer
import com.qianyan.model.CharacterId
import com.qianyan.model.NovelId
import com.qianyan.model.character.Character
import com.qianyan.storage.db.QianyanDbFactory
import com.qianyan.storage.db.QianyanDbHandle
import kotlinx.datetime.Clock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** 内存库 + 真实容器（NoLlmGateway）：测试只读路径与零写入。 */
internal class McpFixture(
    val container: ApplicationContainer,
    val handle: QianyanDbHandle,
    val novelId: NovelId,
) {
    val tools: QianyanReadOnlyTools = QianyanReadOnlyTools(container)

    fun protocol(): McpProtocol = McpProtocol(tools.descriptors, tools::call)

    fun close() = handle.driver.close()
}

internal fun mcpFixture(): McpFixture {
    val handle = QianyanDbFactory.open(JdbcSqliteDriver.IN_MEMORY)
    val container = ApplicationContainer.fromDriver(handle.driver, NoLlmGateway())
    val novelId = container.novels.createOriginal("MCP 测试作品")
    container.storyState.saveCharacter(
        Character(
            characterId = CharacterId("c-mcp"),
            novelId = novelId,
            name = "沈青梧",
            createdAt = Clock.System.now(),
            updatedAt = Clock.System.now(),
        ),
    )
    return McpFixture(container, handle, novelId)
}

internal fun rowCount(handle: QianyanDbHandle, table: String): Long =
    handle.driver.executeQuery(
        null,
        "SELECT COUNT(*) FROM $table",
        { cursor ->
            cursor.next()
            QueryResult.Value(cursor.getLong(0) ?: 0L)
        },
        0,
    ).value

internal fun parseResponse(line: String): JsonObject = Json.parseToJsonElement(line).jsonObject

internal fun JsonObject.result(): JsonObject = getValue("result").jsonObject

internal fun JsonObject.errorCode(): Int =
    getValue("error").jsonObject.getValue("code").jsonPrimitive.int

internal fun JsonObject.isError(): Boolean =
    result().getValue("isError").jsonPrimitive.content.toBoolean()

internal fun JsonObject.text(): String =
    result().getValue("content").jsonArray.first().jsonObject.getValue("text").jsonPrimitive.content
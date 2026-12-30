package ly.count.android.sdk.ai;

import androidx.annotation.NonNull;

/**
 * The kind of a tool call, as AI observability records it.
 */
public enum AiToolType {
    /**
     * A function of the app that the model asked for.
     */
    FUNCTION_CALL("function_call"),
    /**
     * A tool of an MCP server.
     */
    MCP_TOOL_CALL("mcp_tool_call"),
    /**
     * A search in a knowledge source.
     */
    RETRIEVAL("retrieval"),
    /**
     * Code that the model ran.
     */
    CODE_INTERPRETER("code_interpreter");

    private final @NonNull String value;

    AiToolType(@NonNull String value) {
        this.value = value;
    }

    /**
     * @return the value the AI events carry for this kind of tool
     */
    public @NonNull String getValue() {
        return value;
    }
}

package io.jenkins.plugins.majordome.benchmark;

import io.jenkins.plugins.majordome.llm.ChatMessage;
import io.jenkins.plugins.majordome.llm.LlmException;
import io.jenkins.plugins.majordome.llm.LlmProvider;
import io.jenkins.plugins.majordome.llm.LlmRequest;
import io.jenkins.plugins.majordome.llm.LlmResponse;
import io.jenkins.plugins.majordome.llm.ToolCall;
import io.jenkins.plugins.majordome.llm.ToolResult;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Passes requests to a real provider and records the tool calls and tool outputs of a turn. */
final class RecordingProvider extends LlmProvider {

    private final transient LlmProvider delegate;
    final transient List<Scorer.Call> calls = new ArrayList<>();
    final transient List<String> toolOutputs = new ArrayList<>();
    /** The text of each model response, as the model wrote it (null when there was none). */
    final transient List<String> texts = new ArrayList<>();
    transient long modelCalls;
    /** The calls recorded, by identity: the history holds the very objects the model returned. */
    private final transient java.util.Set<ToolCall> callIds =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    RecordingProvider(LlmProvider delegate) {
        this.delegate = delegate;
    }

    void reset() {
        calls.clear();
        callIds.clear();
        texts.clear();
        toolOutputs.clear();
        modelCalls = 0;
    }

    @Override
    public LlmResponse chat(LlmRequest request) throws LlmException, InterruptedException {
        return record(request, delegate.chat(request));
    }

    @Override
    public LlmResponse chat(LlmRequest request, Consumer<String> onTextDelta) throws LlmException, InterruptedException {
        return record(request, delegate.chat(request, onTextDelta));
    }

    private LlmResponse record(LlmRequest request, LlmResponse response) {
        modelCalls++;
        // The tool results of the previous step travel in the last message of this request.
        List<ChatMessage> messages = request.messages();
        if (!messages.isEmpty()) {
            for (ToolResult r : messages.get(messages.size() - 1).getToolResults()) {
                toolOutputs.add(r.content());
            }
        }
        if (messages.size() >= 2 && !messages.get(messages.size() - 1).getToolResults().isEmpty()) {
            // Calls the agent made itself (a read when the model answered without looking) are in the history only.
            for (ToolCall call : messages.get(messages.size() - 2).getToolCalls()) {
                add(call);
            }
        }
        for (ToolCall call : response.message().getToolCalls()) {
            add(call);
        }
        texts.add(response.message().getText());
        return response;
    }

    private void add(ToolCall call) {
        if (callIds.add(call)) {
            calls.add(new Scorer.Call(call.name(), call.input()));
        }
    }

    @Override
    public String fingerprint() {
        return delegate.fingerprint();
    }
}

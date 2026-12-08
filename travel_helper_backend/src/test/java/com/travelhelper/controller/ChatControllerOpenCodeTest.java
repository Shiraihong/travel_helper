package com.travelhelper.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.travelhelper.preference.PreferenceExtractionService;

/**
 * OpenCode Go 的传输层测试：每个 conversationId 都要变成 x-opencode-session。
 * 用内存 H2 + mock ChatModel，不发起任何外部请求。
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:opencode-chat-test;DB_CLOSE_DELAY=-1",
        "OPENCODE_API_KEY=test-key"
})
class ChatControllerOpenCodeTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ChatModel chatModel;

    @MockitoBean
    private PreferenceExtractionService preferenceExtractionService;

    @Test
    void attachesSessionHeaderFromConversationId() throws Exception {
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(
                        new Generation(new AssistantMessage("ok")))));

        mockMvc.perform(get("/api/chat")
                        .param("message", "你好")
                        .param("conversationId", "conv-42"))
                .andExpect(status().isOk());

        ArgumentCaptor<Prompt> captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());

        ChatOptions options = captor.getValue().getOptions();
        assertThat(options).isInstanceOf(OpenAiChatOptions.class);
        assertThat(((OpenAiChatOptions) options).getHttpHeaders())
                .containsEntry("x-opencode-session", "conv-42")
                .containsKey("User-Agent");
    }

    @Test
    void triggersAsyncPreferenceExtractionAfterChat() throws Exception {
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(
                        new Generation(new AssistantMessage("ok")))));

        mockMvc.perform(get("/api/chat")
                        .param("message", "我预算改成奢华了")
                        .param("conversationId", "conv-9"))
                .andExpect(status().isOk());

        verify(preferenceExtractionService)
                .extractAndMergeAsync("dev-user", "conv-9", "我预算改成奢华了");
    }

    @Test
    void registersWeatherAndMapTools() throws Exception {
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(
                        new Generation(new AssistantMessage("ok")))));

        mockMvc.perform(get("/api/chat")
                        .param("message", "你好")
                        .param("conversationId", "conv-tools"))
                .andExpect(status().isOk());

        ArgumentCaptor<Prompt> captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());

        ChatOptions options = captor.getValue().getOptions();
        assertThat(options).isInstanceOf(ToolCallingChatOptions.class);
        assertThat(((ToolCallingChatOptions) options).getToolCallbacks())
                .extracting(tool -> tool.getToolDefinition().name())
                .contains("search", "getCurrentTime", "getWeather", "getWeatherByCoordinates",
                        "searchPlace", "geocodeAddress", "reverseGeocode");
    }
}

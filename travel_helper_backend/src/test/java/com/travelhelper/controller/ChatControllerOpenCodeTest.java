package com.travelhelper.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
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
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.travelhelper.preference.PreferenceExtractionService;

import reactor.core.publisher.Flux;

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
                        "searchPOI", "geocodeAddress", "reverseGeocode");
    }

    @Test
    void tripPlanEndpointReturnsWeatherAndPois() throws Exception {
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(
                        new Generation(new AssistantMessage("""
                                {"destination":"成都","days":3,
                                 "attractions":["宽窄巷子","熊猫基地"],
                                 "weather":[{"date":"2026-12-15","weather":"多云",
                                   "tempMin":5.0,"tempMax":12.0,"wind":"微风"}],
                                 "pois":[{"name":"宽窄巷子","address":"四川省成都市青羊区金河路口",
                                   "type":"景点","location":"104.053,30.663"}]}
                                """)))));

        mockMvc.perform(get("/api/chat/trip-plan").param("message", "成都3天怎么玩"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.destination").value("成都"))
                .andExpect(jsonPath("$.days").value(3))
                .andExpect(jsonPath("$.attractions[0]").value("宽窄巷子"))
                .andExpect(jsonPath("$.weather[0].weather").value("多云"))
                .andExpect(jsonPath("$.weather[0].tempMin").value(5.0))
                .andExpect(jsonPath("$.pois[0].name").value("宽窄巷子"))
                .andExpect(jsonPath("$.pois[0].type").value("景点"));
    }

    @Test
    void tripPlanPromptRegistersToolCallbacksAndTripPlanSystemPrompt() throws Exception {
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(
                        new Generation(new AssistantMessage("""
                                {"destination":"成都","days":3,
                                 "attractions":[],"weather":[],"pois":[]}
                                """)))));

        mockMvc.perform(get("/api/chat/trip-plan").param("message", "成都3天怎么玩"))
                .andExpect(status().isOk());

        ArgumentCaptor<Prompt> captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());

        Prompt prompt = captor.getValue();
        assertThat(prompt.getInstructions().toString())
                .contains("TripPlan")
                .contains("成都3天怎么玩");
        ChatOptions options = prompt.getOptions();
        assertThat(options).isInstanceOf(ToolCallingChatOptions.class);
        assertThat(((ToolCallingChatOptions) options).getToolCallbacks())
                .extracting(tool -> tool.getToolDefinition().name())
                .contains("getWeather", "getWeatherByCoordinates", "searchPOI", "search");
    }

    @Test
    void streamEndpointReturnsSseChunks() throws Exception {
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(
                        new ChatResponse(List.of(new Generation(new AssistantMessage("你好")))),
                        new ChatResponse(List.of(new Generation(new AssistantMessage("，成都"))))));

        MvcResult result = mockMvc.perform(get("/api/chat/stream")
                        .param("message", "成都3天怎么玩")
                        .param("conversationId", "conv-stream"))
                .andExpect(request().asyncStarted())
                .andReturn();

        MvcResult asyncResult = mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                .andReturn();

        // SseEmitter 固定按 UTF-8 输出；MockHttpServletResponse 默认按 ISO-8859-1 解码，这里显式用 UTF-8 断言
        String body = asyncResult.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body)
                .contains("data:")
                .contains("你好")
                .contains("成都");
    }
}

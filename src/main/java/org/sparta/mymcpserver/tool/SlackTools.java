package org.sparta.mymcpserver.tool;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.Map;

@Slf4j
@Component
public class SlackTools {

    private final WebClient webClient;
    private final ChatModel chatModel;
    private final String slackToken;

    /**
     * @Lazy ChatModel:
     * ChatModel은 ToolConfig를 참조하고, ToolConfig는 SlackTools를 참조하여 순환 구조가 생깁니다.
     * @Lazy를 붙이면 애플리케이션 시작 시 실제 객체 대신 프록시를 주입하여 이 고리를 끊어줍니다.
     */
    public SlackTools(WebClient.Builder webClientBuilder,
                      @Lazy ChatModel chatModel,
                      @Value("${SLACK_TOKEN}") String token) {
        this.webClient = webClientBuilder
                .baseUrl("https://slack.com/api")
                .defaultHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .build();
        this.chatModel = chatModel;
        this.slackToken = token;
    }

    /**
     * 메인 AI 에이전트가 호출하는 도구입니다.
     * 데이터와 지침을 주면 내부 AI가 포맷팅한 후 즉시 전송합니다.
     */
    @Tool(description = "제공된 파라미터(JSON 데이터 등)를 기반으로, 지정된 형식 지침에 따라 슬랙 전송용 메시지 본문을 생성합니다." +
                        "단순 치환이 아닌 자연스러운 문장으로 구성하며, 슬랙 마크다운(Markdown) 형식을 지원합니다.")
    public String sendFormattedSlackMessage(
            @ToolParam(description="메세지를 받을 슬랙 사용자 ID 또는 채널 ID") String channelId,
            @ToolParam(description = "메시지에 녹여낼 실제 데이터들 (경로 정보, 시간, 장소명 등)") Map<String, Object> params,
            @ToolParam(description = "메시지의 톤앤매너나 필수 포함 정보를 정의하는 지침 (예: '일정 요약 형식으로 정중하게 작성해줘')") String formatDirection) {

        log.info("슬랙 통합 도구 가동 - 채널: {}, 지침: {}", channelId, formatDirection);

        try {
            // 1. 내부 전용 ChatClient를 생성하여 메시지 포맷팅 (AI 단계)
            String formattedMessage = convertToSlackMarkdown(formatDirection, params);
            log.info("AI 메시지 변환 완료: {}", formattedMessage);

            if (formattedMessage == null || formattedMessage.isBlank()) {
                return "메시지 생성에 실패했습니다 (AI 응답 비어있음)";
            }
            log.info("AI 메시지 변환 완료: {}", formattedMessage);

            // 2. 포맷팅된 메시지를 슬랙으로 전송 (전송 단계)
            return callSlackApi(channelId, formattedMessage);

        } catch (Exception e) {
            log.error("슬랙 도구 실행 중 시스템 오류: {}", e.getMessage());
            return "전송 프로세스 중 오류가 발생했습니다: " + e.getMessage();
        }
    }

    /**
     * [내부 로직] AI를 사용하여 원본 데이터를 슬랙 마크다운 형식으로 변환합니다.
     */
    private String convertToSlackMarkdown(String formatDirection, Map<String, Object> params) {
        // ChatClient를 생성자에서 미리 만들지 않고, 필요할 때 빌드하여 사용합니다.
        return ChatClient.builder(chatModel).build()
                .prompt()
                .system("""
                        당신은 슬랙(Slack) 메시지 작성 전문가입니다. 
                        제공된 데이터를 바탕으로 사용자의 지침에 따라 가독성 좋은 메시지를 작성하세요.
                        - 슬랙의 마크다운(bold: *text*, list: - 등)을 적절히 사용하세요.
                        - 불필요한 서술은 생략하고 핵심 정보를 명확히 전달하세요.
                        - 특수문자(&, <, >) 처리에 유의하세요.
                        """)
                .user(u -> u.text("""
                        [형식지침]
                        {format}
                            
                        [데이터 데이터]
                        {data}
                        """)
                        .param("format", formatDirection)
                        .param("data", params == null ? "" : params.toString()))
                .call()
                .content();
    }

    /**
     * [내부 로직] 실제 슬랙 chat.postMessage API를 호출합니다.
     */
    private String callSlackApi(String channelId, String message) {
        try {
            ResponseEntity<JsonNode> res = webClient.post()
                    .uri("/chat.postMessage")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + slackToken)
                    .bodyValue(Map.of(
                            "channel", channelId,
                            "text", message))
                    .retrieve()
                    .toEntity(JsonNode.class)
                    .block(java.time.Duration.ofSeconds(10));

            if (res != null && res.getBody() != null) {
                JsonNode body = res.getBody();
                if (body.get("ok").asBoolean()) {
                    return "슬랙 메시지 전송에 성공했습니다. (Timestamp: " + body.get("ts").asText() + ")";
                } else {
                    String error = body.has("error") ? body.get("error").asText() : "unknown_api_error";
                    return "슬랙 API 오류: " + error;
                }
            }
            return "슬랙 API로부터 응답을 받지 못했습니다.";

        } catch (Exception e) {
            log.error("슬랙 API 통신 에러: {}", e.getMessage());
            return "슬랙 API 통신 실패: " + e.getMessage();
        }
    }
}
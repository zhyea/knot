package org.chobit.knot.svc.service.support;

import org.chobit.knot.common.constants.enums.RoutingDiagnosisCauseEnum;
import org.chobit.knot.svc.vo.routing.RoutingDiagnosisCheckItem;
import org.chobit.knot.svc.vo.routing.RoutingDiagnosisRequestItem;
import org.chobit.knot.svc.vo.routing.RoutingDiagnosisSuspectItem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RoutingTestDiagnosisSupport} 单测：钉住「只有拿到证据才归因到参数」这条纪律。
 *
 * <p>这套规则最容易出的两类错都在这里守着：</p>
 * <ol>
 *   <li><b>误报</b>：把 401 / 429 / 网关 5xx 说成「某个参数错了」——用户会照着改请求体，越改越远；</li>
 *   <li><b>漏报</b>：协议必填缺失却判「无法判定」——这是最容易自动发现的失败原因，不该漏。</li>
 * </ol>
 */
class RoutingTestDiagnosisSupportTest {

    // ===================== 参数问题 =====================

    @Test
    @DisplayName("错误信息点名字段 → PARAMETER，且疑似参数带 ERROR_TEXT 来源")
    void errorTextMentionsField() {
        RoutingTestDiagnosisSupport.Finding finding = RoutingTestDiagnosisSupport.analyze(caseOf(
                "CHAT_COMPLETIONS", 400,
                body(Map.of("messages", List.of(Map.of("role", "user", "content", "hi")),
                        "temperature", 3)),
                "{\"error\":{\"message\":\"temperature must be less than or equal to 2\"}}"));

        assertEquals(RoutingDiagnosisCauseEnum.PARAMETER.code(), finding.cause());
        RoutingDiagnosisSuspectItem suspect = suspectOf(finding, "temperature");
        assertEquals("ERROR_TEXT", suspect.source());
        assertEquals("3", suspect.value());
    }

    @Test
    @DisplayName("协议必填缺失（图片协议无 prompt）→ PARAMETER，校验项 FAIL")
    void missingRequiredField() {
        RoutingTestDiagnosisSupport.Finding finding = RoutingTestDiagnosisSupport.analyze(caseOf(
                "IMAGE_GENERATIONS", 400,
                body(Map.of("n", 1)),
                "{\"error\":{\"message\":\"invalid request\"}}"));

        assertEquals(RoutingDiagnosisCauseEnum.PARAMETER.code(), finding.cause());
        RoutingDiagnosisCheckItem check = checkOf(finding, "prompt");
        assertEquals(RoutingDiagnosisCheckItem.FAIL, check.status());
        assertEquals("PROTOCOL_RULE", suspectOf(finding, "prompt").source());
    }

    @Test
    @DisplayName("取值越界（temperature 3）→ 即便错误文本没点名也判 PARAMETER")
    void valueOutOfRange() {
        RoutingTestDiagnosisSupport.Finding finding = RoutingTestDiagnosisSupport.analyze(caseOf(
                "CHAT_COMPLETIONS", 422,
                body(Map.of("messages", List.of(Map.of("role", "user", "content", "hi")),
                        "temperature", 3)),
                ""));

        assertEquals(RoutingDiagnosisCauseEnum.PARAMETER.code(), finding.cause());
        assertEquals(RoutingDiagnosisCheckItem.FAIL, checkOf(finding, "temperature").status());
    }

    @Test
    @DisplayName("messages 每项必须含 role / content：缺 role 报 FAIL")
    void messageItemMissingRole() {
        RoutingTestDiagnosisSupport.Finding finding = RoutingTestDiagnosisSupport.analyze(caseOf(
                "CHAT_COMPLETIONS", 400,
                body(Map.of("messages", List.of(Map.of("content", "hi")))),
                "{\"error\":{\"message\":\"messages: role is required\"}}"));

        assertEquals(RoutingDiagnosisCauseEnum.PARAMETER.code(), finding.cause());
        assertTrue(finding.checks().stream().anyMatch(item -> item.path().startsWith("messages[0]")
                && item.failed()));
    }

    @Test
    @DisplayName("HTTP 413 → PARAMETER（请求体过大），不指向具体字段")
    void payloadTooLarge() {
        RoutingTestDiagnosisSupport.Finding finding = RoutingTestDiagnosisSupport.analyze(caseOf(
                "IMAGE_EDITS", 413, body(Map.of("prompt", "x", "image", "data:image/png;base64,AAAA")), ""));

        assertEquals(RoutingDiagnosisCauseEnum.PARAMETER.code(), finding.cause());
        assertEquals("(整体请求体)", finding.suspects().get(0).path());
    }

    @Test
    @DisplayName("网关 502 包着上游 400：以 error.upstreamStatus 为有效状态码，仍能归因到参数")
    void upstreamStatusUnwrapped() {
        RoutingTestDiagnosisSupport.Finding finding = RoutingTestDiagnosisSupport.analyze(caseOf(
                "AUDIO_SPEECH", 502,
                body(Map.of("input", "hi")),
                "{\"error\":{\"message\":\"voice: field required\",\"upstreamStatus\":400}}"));

        assertEquals(RoutingDiagnosisCauseEnum.PARAMETER.code(), finding.cause());
        assertEquals(RoutingDiagnosisCheckItem.FAIL, checkOf(finding, "voice").status());
    }

    // ===================== 非参数问题 =====================

    @Test
    @DisplayName("401 / 429 / 5xx → NON_PARAMETER，且不给任何疑似参数")
    void nonParameterStatuses() {
        for (int status : new int[]{401, 403, 404, 429, 500, 503}) {
            RoutingTestDiagnosisSupport.Finding finding = RoutingTestDiagnosisSupport.analyze(caseOf(
                    "CHAT_COMPLETIONS", status,
                    body(Map.of("messages", List.of(Map.of("role", "user", "content", "hi")))),
                    "{\"error\":{\"message\":\"unauthorized\"}}"));

            assertEquals(RoutingDiagnosisCauseEnum.NON_PARAMETER.code(), finding.cause(), "HTTP " + status);
            assertTrue(finding.suspects().isEmpty(), "HTTP " + status + " 不该给出疑似参数");
        }
    }

    @Test
    @DisplayName("网络失败（无状态码）→ NON_PARAMETER")
    void networkFailure() {
        RoutingTestDiagnosisSupport.Finding finding = RoutingTestDiagnosisSupport.analyze(caseOf(
                "CHAT_COMPLETIONS", null,
                body(Map.of("messages", List.of(Map.of("role", "user", "content", "hi")))),
                ""));

        assertEquals(RoutingDiagnosisCauseEnum.NON_PARAMETER.code(), finding.cause());
    }

    @Test
    @DisplayName("400 但错误文本指向额度 → NON_PARAMETER（错误信息优先于状态码）")
    void nonParameterSignalInText() {
        RoutingTestDiagnosisSupport.Finding finding = RoutingTestDiagnosisSupport.analyze(caseOf(
                "CHAT_COMPLETIONS", 400,
                body(Map.of("messages", List.of(Map.of("role", "user", "content", "hi")))),
                "{\"error\":{\"message\":\"insufficient quota for this account\"}}"));

        assertEquals(RoutingDiagnosisCauseEnum.NON_PARAMETER.code(), finding.cause());
        assertTrue(finding.suspects().isEmpty());
    }

    // ===================== 无法判定 =====================

    @Test
    @DisplayName("400 且无字段线索、必填齐全 → UNDETERMINED（不编参数）")
    void undetermined() {
        RoutingTestDiagnosisSupport.Finding finding = RoutingTestDiagnosisSupport.analyze(caseOf(
                "CHAT_COMPLETIONS", 400,
                body(Map.of("messages", List.of(Map.of("role", "user", "content", "hi")))),
                "{\"error\":{\"message\":\"invalid request\"}}"));

        assertEquals(RoutingDiagnosisCauseEnum.UNDETERMINED.code(), finding.cause());
        assertTrue(finding.suspects().isEmpty());
        assertTrue(finding.summary().contains("未点名"));
    }

    // ===================== 匹配口径 =====================

    @Test
    @DisplayName("整词匹配：model 不能命中 modelFamily")
    void wholeWordMatch() {
        RoutingTestDiagnosisSupport.Finding finding = RoutingTestDiagnosisSupport.analyze(caseOf(
                "CHAT_COMPLETIONS", 400,
                body(Map.of("modelFamily", "qwen",
                        "messages", List.of(Map.of("role", "user", "content", "hi")))),
                "{\"error\":{\"message\":\"model not found\"}}"));

        assertFalse(finding.suspects().stream().anyMatch(item -> item.path().equals("modelFamily")));
    }

    @Test
    @DisplayName("疑似参数上限 5 条，候选字段上限 12 条（超出截断，不淹没最强证据）")
    void capsApplied() {
        Map<String, Object> body = new LinkedHashMap<>();
        List<Map<String, Object>> messages = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            messages.add(Map.of("role", "user", "content", "c" + i));
        }
        body.put("messages", messages);
        RoutingTestDiagnosisSupport.Finding finding = RoutingTestDiagnosisSupport.analyze(
                caseOf("CHAT_COMPLETIONS", 400, body, ""));

        assertTrue(finding.fields().size() <= 12, "候选字段应截断到 12 条，实际 " + finding.fields().size());
        assertTrue(finding.suspects().size() <= 5);
    }

    @Test
    @DisplayName("复核输入裁剪：长字符串截断、超长数组只留前 6 项")
    void truncateBody() {
        String longText = "x".repeat(500);
        Map<String, Object> body = Map.of(
                "prompt", longText,
                "documents", List.of("a", "b", "c", "d", "e", "f", "g", "h"));

        Map<String, Object> truncated = RoutingTestDiagnosisSupport.truncateBody(body);

        String prompt = String.valueOf(truncated.get("prompt"));
        assertTrue(prompt.length() < longText.length());
        assertTrue(prompt.endsWith("…"));
        assertEquals(7, ((List<?>) truncated.get("documents")).size(), "6 项 + 省略标记");
    }

    // ===================== 工具 =====================

    private static RoutingDiagnosisRequestItem caseOf(String protocol,
                                                      Integer httpStatus,
                                                      Map<String, Object> body,
                                                      String responseBody) {
        return new RoutingDiagnosisRequestItem(1L, "用例", protocol, httpStatus, body, responseBody, "");
    }

    private static Map<String, Object> body(Map<String, Object> values) {
        return new LinkedHashMap<>(values);
    }

    private static RoutingDiagnosisSuspectItem suspectOf(RoutingTestDiagnosisSupport.Finding finding, String path) {
        return finding.suspects().stream()
                .filter(item -> item.path().equals(path))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未找到疑似参数 " + path + "，实际 " + finding.suspects()));
    }

    private static RoutingDiagnosisCheckItem checkOf(RoutingTestDiagnosisSupport.Finding finding, String path) {
        return finding.checks().stream()
                .filter(item -> item.path().equals(path))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未找到校验项 " + path + "，实际 " + finding.checks()));
    }
}

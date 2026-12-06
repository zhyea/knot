package org.chobit.knot.svc.service.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.chobit.knot.common.constants.enums.ModelApiProtocolEnum;
import org.chobit.knot.common.constants.enums.RoutingDiagnosisCauseEnum;
import org.chobit.knot.svc.vo.routing.RoutingDiagnosisCheckItem;
import org.chobit.knot.svc.vo.routing.RoutingDiagnosisRequestItem;
import org.chobit.knot.svc.vo.routing.RoutingDiagnosisSuspectItem;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 多维验证的**规则化归因**引擎：纯函数、无状态、不发请求、不查库，可被单测逐条钉住。
 *
 * <p>归因只做两件有证据的事，绝不做「猜测」：</p>
 * <ol>
 *   <li><b>错误文本点名字段</b>：把错误信息里出现的参数名与请求体实际字段对上（整词匹配，避免
 *       {@code model} 命中 {@code modelFamily}），命中即列为疑似参数；</li>
 *   <li><b>协议必填与取值校验</b>：按协议声明逐项核对请求体（必填、非空、数值区间、格式），
 *       不满足即列为疑似参数并给出「协议要求什么、当前是什么」。</li>
 * </ol>
 *
 * <p>⭐ 分类纪律：只有拿到上述证据才判 {@code PARAMETER}；凭据 / 限流 / 额度 / 路由 / 网关 5xx
 * 一律判 {@code NON_PARAMETER} 并说明原因——把 401 说成「某个参数错了」比不给结论更有害。
 * 两者都不成立时判 {@code UNDETERMINED}，界面必须显式展示「无证据」，不许填空。</p>
 *
 * <p>状态码口径：网关把上游 4xx 包成 502 时，以响应体 {@code error.upstreamStatus} 为有效状态码
 * （与 {@code JevBillingJudge} 同一口径），否则会把这些失败一律误判成「网关异常」。</p>
 */
public final class RoutingTestDiagnosisSupport {

    /** 单次归因请求允许的用例上限：超过说明调用方没分批，直接拒绝比悄悄截断安全 */
    public static final int MAX_CASES = 20;

    /** 疑似参数上限（再多用户也读不完，且会淹没最强证据） */
    private static final int MAX_SUSPECTS = 5;

    /** 候选字段上限（喂给复核模型的 criteria 条目数） */
    private static final int MAX_FIELDS = 12;

    /** 字段取值摘要上限（图片 base64 之类的长串只留开头） */
    private static final int MAX_VALUE_CHARS = 120;

    /** 请求体遍历上限，防止超深超宽结构拖垮归因 */
    private static final int MAX_PATHS = 200;

    private static final int MAX_DEPTH = 4;

    /** 请求体里承载「必填文本」的字段：空串与空数组同样算缺失 */
    private static final Pattern SIZE_PATTERN = Pattern.compile("^\\d{1,5}x\\d{1,5}$");

    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * 非参数类失败的关键词：命中即判「与请求体参数无关」。
     * 只收具体短语，不收 {@code invalid} / {@code error} 这类泛词——它们恰恰常出现在参数错误里。
     */
    private static final List<String> NON_PARAMETER_TOKENS = List.of(
            "unauthorized", "invalid api key", "incorrect api key", "api key", "authentication",
            "permission", "forbidden", "insufficient", "quota", "balance", "billing",
            "rate limit", "too many requests", "throttl",
            "model not found", "no available", "not available", "not deployed",
            "route", "routing", "consumer", "disabled",
            "timeout", "timed out", "connection", "unreachable", "dns"
    );

    private RoutingTestDiagnosisSupport() {
    }

    /**
     * 请求体中的一个候选字段：路径 + 取值摘要。
     * 复核模型只能从这份候选里挑，挑不到就答 {@code NONE}——避免它凭空造字段名。
     */
    public record FieldValue(String path, String value) {
    }

    /**
     * 单条用例的规则化归因结果。
     *
     * @param cause     归因分类 code（{@link RoutingDiagnosisCauseEnum}）
     * @param summary   一句话结论
     * @param suspects  疑似参数（可能为空：非参数问题或无法判定）
     * @param checks    协议级校验明细（证据：查过哪些字段、哪些不满足）
     * @param fields    请求体候选字段（供复核模型选择）
     */
    public record Finding(String cause,
                          String summary,
                          List<RoutingDiagnosisSuspectItem> suspects,
                          List<RoutingDiagnosisCheckItem> checks,
                          List<FieldValue> fields) {
    }

    /**
     * 对一条失败用例做规则化归因。
     */
    public static Finding analyze(RoutingDiagnosisRequestItem item) {
        Map<String, Object> body = item.requestBody() == null ? Map.of() : item.requestBody();
        ModelApiProtocolEnum protocol = ModelApiProtocolEnum.fromCode(item.protocol());
        if (protocol != null) {
            protocol = protocol.canonical();
        }
        List<RoutingDiagnosisCheckItem> checks = protocolChecks(protocol, body);
        List<FieldValue> fields = leafFields(body);
        Integer status = effectiveStatus(item);
        String errorText = (safe(item.responseBody()) + " " + safe(item.errorMessage())).toLowerCase();

        List<RoutingDiagnosisSuspectItem> suspects = collectSuspects(errorText, fields, checks);

        if (status == null) {
            return new Finding(RoutingDiagnosisCauseEnum.NON_PARAMETER.code(),
                    "未拿到网关响应（网络失败或请求超时），与请求体参数无关",
                    List.of(), checks, fields);
        }
        if (isNonParameterStatus(status)) {
            return new Finding(RoutingDiagnosisCauseEnum.NON_PARAMETER.code(),
                    nonParameterSummary(status), List.of(), checks, fields);
        }
        if (status == 413) {
            return new Finding(RoutingDiagnosisCauseEnum.PARAMETER.code(),
                    "请求体超过上游体积上限（HTTP 413）：需缩小请求体（如参考图改小/改 URL、减少内联 base64）",
                    List.of(new RoutingDiagnosisSuspectItem("(整体请求体)", null,
                            "HTTP 413 表示负载过大，属于请求侧参数问题", "PROTOCOL_RULE")),
                    checks, fields);
        }
        if (!suspects.isEmpty()) {
            return new Finding(RoutingDiagnosisCauseEnum.PARAMETER.code(),
                    "疑似请求体参数导致失败：" + joinPaths(suspects), suspects, checks, fields);
        }
        if (isNonParameterSignal(errorText)) {
            return new Finding(RoutingDiagnosisCauseEnum.NON_PARAMETER.code(),
                    "错误信息指向凭据 / 额度 / 路由等非参数原因，与请求体参数无关",
                    List.of(), checks, fields);
        }
        return new Finding(RoutingDiagnosisCauseEnum.UNDETERMINED.code(),
                "请求被判为非法（HTTP " + status + "），但错误信息未点名任何参数，也没有必填项不满足："
                        + "无法定位到具体字段，请对照错误原文排查",
                List.of(), checks, fields);
    }

    // ===================== 状态码与错误文本 =====================

    /**
     * 有效状态码：网关把上游 4xx 包成 502 时以 {@code error.upstreamStatus} 为准。
     * 读不到时退回原状态码；网络失败（httpStatus 为 null）返回 null。
     */
    private static Integer effectiveStatus(RoutingDiagnosisRequestItem item) {
        Integer status = item.httpStatus();
        if (status == null || status != 502) {
            return status;
        }
        Integer upstream = readUpstreamStatus(item.responseBody());
        return upstream == null ? status : upstream;
    }

    private static Integer readUpstreamStatus(String responseBody) {
        String raw = safe(responseBody).trim();
        if (raw.isEmpty() || !raw.startsWith("{")) {
            return null;
        }
        try {
            Map<?, ?> root = JSON.readValue(raw, Map.class);
            Object error = root.get("error");
            Object value = error instanceof Map<?, ?> map ? map.get("upstreamStatus") : null;
            if (value instanceof Number number) {
                return number.intValue();
            }
            if (value instanceof String text && text.matches("\\d{3}")) {
                return Integer.valueOf(text);
            }
            return null;
        } catch (Exception ex) {
            return null;
        }
    }

    private static boolean isNonParameterStatus(int status) {
        return status == 401 || status == 403 || status == 404 || status == 405
                || status == 408 || status == 429 || status >= 500;
    }

    private static String nonParameterSummary(int status) {
        String reason = switch (status) {
            case 401, 403 -> "凭据无效或无权访问该模型";
            case 404, 405 -> "端点或路由未命中（协议 / 规则配置问题）";
            case 408 -> "上游响应超时";
            case 429 -> "被上游限流";
            default -> status >= 500 ? "网关或上游服务异常" : "非请求体参数问题";
        };
        return reason + "（HTTP " + status + "），与请求体参数无关";
    }

    private static boolean isNonParameterSignal(String errorText) {
        return NON_PARAMETER_TOKENS.stream().anyMatch(errorText::contains);
    }

    // ===================== 疑似参数收集 =====================

    private static List<RoutingDiagnosisSuspectItem> collectSuspects(String errorText,
                                                                     List<FieldValue> fields,
                                                                     List<RoutingDiagnosisCheckItem> checks) {
        Map<String, RoutingDiagnosisSuspectItem> merged = new LinkedHashMap<>();
        // ① 错误文本点名的字段（最强证据，优先占位）
        for (FieldValue field : fields) {
            String name = leafName(field.path());
            if (name.isEmpty() || !containsWord(errorText, name)) {
                continue;
            }
            merged.putIfAbsent(field.path(), new RoutingDiagnosisSuspectItem(
                    field.path(), field.value(), "错误信息点名字段「" + name + "」", "ERROR_TEXT"));
            if (merged.size() >= MAX_SUSPECTS) {
                break;
            }
        }
        // ② 协议校验未通过的字段
        for (RoutingDiagnosisCheckItem check : checks) {
            if (!check.failed() || merged.containsKey(check.path())) {
                continue;
            }
            merged.put(check.path(), new RoutingDiagnosisSuspectItem(
                    check.path(), valueOf(fields, check.path()),
                    "协议要求「" + check.rule() + "」，当前不满足：" + safe(check.detail()), "PROTOCOL_RULE"));
            if (merged.size() >= MAX_SUSPECTS) {
                break;
            }
        }
        return List.copyOf(merged.values());
    }

    /** 整词匹配：{@code model} 不能命中 {@code modelFamily}，{@code size} 不能命中 {@code resize} */
    private static boolean containsWord(String text, String word) {
        if (text.isEmpty() || word.isEmpty()) {
            return false;
        }
        Pattern pattern = Pattern.compile("(?<![a-z0-9_])" + Pattern.quote(word.toLowerCase()) + "(?![a-z0-9_])");
        Matcher matcher = pattern.matcher(text);
        return matcher.find();
    }

    private static String joinPaths(List<RoutingDiagnosisSuspectItem> suspects) {
        Set<String> paths = new LinkedHashSet<>();
        suspects.forEach(item -> paths.add(item.path()));
        return String.join("、", paths);
    }

    private static String valueOf(List<FieldValue> fields, String path) {
        return fields.stream()
                .filter(field -> field.path().equals(path))
                .map(FieldValue::value)
                .findFirst()
                .orElse(null);
    }

    // ===================== 请求体字段遍历 =====================

    /** 叶子字段（含数组下标的路径），按文档顺序、限深限量 */
    private static List<FieldValue> leafFields(Map<String, Object> body) {
        List<FieldValue> out = new ArrayList<>();
        collectFields(body, "", 0, out);
        return out.size() <= MAX_FIELDS ? List.copyOf(out) : List.copyOf(out.subList(0, MAX_FIELDS));
    }

    private static void collectFields(Object node, String prefix, int depth, List<FieldValue> out) {
        if (out.size() >= MAX_PATHS || depth > MAX_DEPTH) {
            return;
        }
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)) {
                    continue;
                }
                String path = prefix.isEmpty() ? key : prefix + "." + key;
                Object value = entry.getValue();
                if (value instanceof Map<?, ?> || value instanceof List<?>) {
                    collectFields(value, path, depth + 1, out);
                } else {
                    out.add(new FieldValue(path, excerpt(value)));
                }
                if (out.size() >= MAX_PATHS) {
                    return;
                }
            }
            return;
        }
        if (node instanceof List<?> list) {
            for (int i = 0; i < list.size(); i++) {
                String path = prefix + "[" + i + "]";
                Object value = list.get(i);
                if (value instanceof Map<?, ?> || value instanceof List<?>) {
                    collectFields(value, path, depth + 1, out);
                } else {
                    out.add(new FieldValue(path, excerpt(value)));
                }
                if (out.size() >= MAX_PATHS) {
                    return;
                }
            }
        }
    }

    private static String excerpt(Object value) {
        if (value == null) {
            return "null";
        }
        String text = String.valueOf(value);
        return text.length() <= MAX_VALUE_CHARS ? text : text.substring(0, MAX_VALUE_CHARS) + "…";
    }

    /** 路径末段名（去掉数组下标）：{@code messages[0].content} → {@code content} */
    private static String leafName(String path) {
        String last = path;
        int dot = path.lastIndexOf('.');
        if (dot >= 0) {
            last = path.substring(dot + 1);
        }
        int bracket = last.indexOf('[');
        return bracket > 0 ? last.substring(0, bracket) : last;
    }

    // ===================== 协议级校验 =====================

    /**
     * 按协议核对请求体。协议与 {@link RoutingRuleDebugSupport#DEBUGGABLE_PROTOCOLS} 同源，
     * 未收录的协议返回空列表（不编造规则）。
     */
    private static List<RoutingDiagnosisCheckItem> protocolChecks(ModelApiProtocolEnum protocol,
                                                                  Map<String, Object> body) {
        List<RoutingDiagnosisCheckItem> checks = new ArrayList<>();
        if (protocol == null) {
            return checks;
        }
        switch (protocol) {
            case CHAT_COMPLETIONS -> {
                requireList(checks, body, "messages");
                requireMessageItems(checks, body);
                optionalNumberRange(checks, body, "temperature", 0, 2);
                optionalNumberRange(checks, body, "top_p", 0, 1);
                optionalPositiveInt(checks, body, "max_tokens");
                optionalPositiveInt(checks, body, "max_completion_tokens");
                optionalIntRange(checks, body, "n", 1, 128);
            }
            case MESSAGES -> {
                requireList(checks, body, "messages");
                requireMessageItems(checks, body);
                requirePositiveInt(checks, body, "max_tokens");
            }
            case RESPONSES -> {
                requireAny(checks, body, "input");
                optionalPositiveInt(checks, body, "max_output_tokens");
            }
            case COMPLETIONS -> requireAny(checks, body, "prompt");
            case EMBEDDINGS -> requireAny(checks, body, "input");
            case IMAGE_GENERATIONS -> {
                requireText(checks, body, "prompt");
                optionalIntRange(checks, body, "n", 1, 10);
                optionalSize(checks, body, "size");
            }
            case IMAGE_EDITS -> {
                requireText(checks, body, "prompt");
                requireAny(checks, body, "image");
                optionalIntRange(checks, body, "n", 1, 10);
            }
            case IMAGE_VARIATIONS -> {
                requireAny(checks, body, "image");
                optionalIntRange(checks, body, "n", 1, 10);
            }
            case AUDIO_TRANSCRIPTIONS, AUDIO_TRANSLATIONS -> requireAny(checks, body, "file");
            case AUDIO_SPEECH -> {
                requireText(checks, body, "input");
                requireText(checks, body, "voice");
            }
            case VIDEO_GENERATIONS -> requireText(checks, body, "prompt");
            case RERANK -> {
                requireText(checks, body, "query");
                requireList(checks, body, "documents");
                optionalPositiveInt(checks, body, "top_n");
            }
            case MODERATIONS -> requireAny(checks, body, "input");
            case DECISIONS -> {
                requireAny(checks, body, "state");
                requireAny(checks, body, "questions");
            }
            default -> {
                // 其余协议没有已声明的字段约束：不编造规则
            }
        }
        return checks;
    }

    private static void requireAny(List<RoutingDiagnosisCheckItem> checks, Map<String, Object> body, String path) {
        Object value = body.get(path);
        if (value == null) {
            checks.add(new RoutingDiagnosisCheckItem(path, "必填", RoutingDiagnosisCheckItem.FAIL,
                    "请求体缺少该字段"));
            return;
        }
        checks.add(new RoutingDiagnosisCheckItem(path, "必填", RoutingDiagnosisCheckItem.PASS, null));
    }

    private static void requireText(List<RoutingDiagnosisCheckItem> checks, Map<String, Object> body, String path) {
        Object value = body.get(path);
        if (value == null) {
            checks.add(new RoutingDiagnosisCheckItem(path, "必填且非空", RoutingDiagnosisCheckItem.FAIL,
                    "请求体缺少该字段"));
            return;
        }
        if (isBlankValue(value)) {
            checks.add(new RoutingDiagnosisCheckItem(path, "必填且非空", RoutingDiagnosisCheckItem.FAIL,
                    "字段存在但为空（空串 / 空数组 / 空对象）"));
            return;
        }
        checks.add(new RoutingDiagnosisCheckItem(path, "必填且非空", RoutingDiagnosisCheckItem.PASS, null));
    }

    private static void requireList(List<RoutingDiagnosisCheckItem> checks, Map<String, Object> body, String path) {
        Object value = body.get(path);
        if (value == null) {
            checks.add(new RoutingDiagnosisCheckItem(path, "必填的非空数组", RoutingDiagnosisCheckItem.FAIL,
                    "请求体缺少该字段"));
            return;
        }
        if (!(value instanceof List<?> list)) {
            checks.add(new RoutingDiagnosisCheckItem(path, "必填的非空数组", RoutingDiagnosisCheckItem.FAIL,
                    "字段类型不是数组（实际为 " + typeName(value) + "）"));
            return;
        }
        if (list.isEmpty()) {
            checks.add(new RoutingDiagnosisCheckItem(path, "必填的非空数组", RoutingDiagnosisCheckItem.FAIL,
                    "数组为空"));
            return;
        }
        checks.add(new RoutingDiagnosisCheckItem(path, "必填的非空数组", RoutingDiagnosisCheckItem.PASS, null));
    }

    /** 对话消息结构：每项都必须是对象且含 role 与 content */
    private static void requireMessageItems(List<RoutingDiagnosisCheckItem> checks, Map<String, Object> body) {
        Object value = body.get("messages");
        if (!(value instanceof List<?> list) || list.isEmpty()) {
            return; // 缺字段 / 类型错已由 requireList 报出，不重复计一次
        }
        for (int i = 0; i < list.size(); i++) {
            Object item = list.get(i);
            if (!(item instanceof Map<?, ?> message)) {
                checks.add(new RoutingDiagnosisCheckItem("messages[" + i + "]", "每项需为含 role / content 的对象",
                        RoutingDiagnosisCheckItem.FAIL, "第 " + (i + 1) + " 项不是对象"));
                return;
            }
            Object role = message.get("role");
            Object content = message.get("content");
            if (role == null || String.valueOf(role).isBlank()) {
                checks.add(new RoutingDiagnosisCheckItem("messages[" + i + "].role", "每项需含非空 role",
                        RoutingDiagnosisCheckItem.FAIL, "第 " + (i + 1) + " 项缺少 role"));
                return;
            }
            if (content == null) {
                checks.add(new RoutingDiagnosisCheckItem("messages[" + i + "].content", "每项需含 content",
                        RoutingDiagnosisCheckItem.FAIL, "第 " + (i + 1) + " 项缺少 content"));
                return;
            }
        }
        checks.add(new RoutingDiagnosisCheckItem("messages", "每项需为含 role / content 的对象",
                RoutingDiagnosisCheckItem.PASS, null));
    }

    private static void requirePositiveInt(List<RoutingDiagnosisCheckItem> checks,
                                           Map<String, Object> body,
                                           String path) {
        Object value = body.get(path);
        if (value == null) {
            checks.add(new RoutingDiagnosisCheckItem(path, "必填的正整数", RoutingDiagnosisCheckItem.FAIL,
                    "请求体缺少该字段"));
            return;
        }
        Integer number = asInt(value);
        if (number == null || number <= 0) {
            checks.add(new RoutingDiagnosisCheckItem(path, "必填的正整数", RoutingDiagnosisCheckItem.FAIL,
                    "当前值 " + excerpt(value) + " 不是正整数"));
            return;
        }
        checks.add(new RoutingDiagnosisCheckItem(path, "必填的正整数", RoutingDiagnosisCheckItem.PASS, null));
    }

    private static void optionalPositiveInt(List<RoutingDiagnosisCheckItem> checks,
                                            Map<String, Object> body,
                                            String path) {
        Object value = body.get(path);
        if (value == null) {
            checks.add(new RoutingDiagnosisCheckItem(path, "可选，提供时须为正整数",
                    RoutingDiagnosisCheckItem.SKIP, "未提供"));
            return;
        }
        Integer number = asInt(value);
        if (number == null || number <= 0) {
            checks.add(new RoutingDiagnosisCheckItem(path, "可选，提供时须为正整数",
                    RoutingDiagnosisCheckItem.FAIL, "当前值 " + excerpt(value) + " 不是正整数"));
            return;
        }
        checks.add(new RoutingDiagnosisCheckItem(path, "可选，提供时须为正整数",
                RoutingDiagnosisCheckItem.PASS, null));
    }

    private static void optionalIntRange(List<RoutingDiagnosisCheckItem> checks,
                                         Map<String, Object> body,
                                         String path,
                                         int min,
                                         int max) {
        String rule = "可选，提供时须为 " + min + "~" + max + " 的整数";
        Object value = body.get(path);
        if (value == null) {
            checks.add(new RoutingDiagnosisCheckItem(path, rule, RoutingDiagnosisCheckItem.SKIP, "未提供"));
            return;
        }
        Integer number = asInt(value);
        if (number == null || number < min || number > max) {
            checks.add(new RoutingDiagnosisCheckItem(path, rule, RoutingDiagnosisCheckItem.FAIL,
                    "当前值 " + excerpt(value) + " 超出范围"));
            return;
        }
        checks.add(new RoutingDiagnosisCheckItem(path, rule, RoutingDiagnosisCheckItem.PASS, null));
    }

    private static void optionalNumberRange(List<RoutingDiagnosisCheckItem> checks,
                                            Map<String, Object> body,
                                            String path,
                                            double min,
                                            double max) {
        String rule = "可选，提供时须为 " + trimNumber(min) + "~" + trimNumber(max) + " 的数值";
        Object value = body.get(path);
        if (value == null) {
            checks.add(new RoutingDiagnosisCheckItem(path, rule, RoutingDiagnosisCheckItem.SKIP, "未提供"));
            return;
        }
        Double number = asDouble(value);
        if (number == null || number < min || number > max) {
            checks.add(new RoutingDiagnosisCheckItem(path, rule, RoutingDiagnosisCheckItem.FAIL,
                    "当前值 " + excerpt(value) + " 超出范围"));
            return;
        }
        checks.add(new RoutingDiagnosisCheckItem(path, rule, RoutingDiagnosisCheckItem.PASS, null));
    }

    /** 尺寸格式：{@code 1024x1024}；{@code auto} 等非像素值一律放过（上游口径不统一，不硬卡） */
    private static void optionalSize(List<RoutingDiagnosisCheckItem> checks,
                                     Map<String, Object> body,
                                     String path) {
        String rule = "可选，提供时须为 WxH 像素格式（如 1024x1024）";
        Object value = body.get(path);
        if (value == null) {
            checks.add(new RoutingDiagnosisCheckItem(path, rule, RoutingDiagnosisCheckItem.SKIP, "未提供"));
            return;
        }
        String text = String.valueOf(value).trim();
        boolean looksLikeSize = text.contains("x") || text.contains("X");
        if (looksLikeSize && !SIZE_PATTERN.matcher(text).matches()) {
            checks.add(new RoutingDiagnosisCheckItem(path, rule, RoutingDiagnosisCheckItem.FAIL,
                    "当前值 " + excerpt(value) + " 不符合 WxH 格式"));
            return;
        }
        checks.add(new RoutingDiagnosisCheckItem(path, rule, RoutingDiagnosisCheckItem.PASS, null));
    }

    // ===================== 复核输入裁剪 =====================

    /**
     * 请求体裁剪：复核模型只需要看清结构，不需要完整载荷（图片 base64 动辄数百 KB）。
     * 字符串截到 {@value #MAX_VALUE_CHARS} 字符、数组最多 6 项、嵌套最多 3 层，超出部分以省略标记替代。
     *
     * <p>⭐ 裁剪只影响送进模型的副本，规则归因与界面展示仍用原始请求体。</p>
     */
    public static Map<String, Object> truncateBody(Map<String, Object> body) {
        if (body == null || body.isEmpty()) {
            return Map.of();
        }
        return truncateMap(body, 0);
    }

    private static Map<String, Object> truncateMap(Map<?, ?> source, int depth) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                continue;
            }
            out.put(key, truncateValue(entry.getValue(), depth + 1));
        }
        return out;
    }

    private static Object truncateValue(Object value, int depth) {
        if (depth > 3) {
            return "…";
        }
        if (value instanceof Map<?, ?> map) {
            return truncateMap(map, depth);
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>();
            for (int i = 0; i < list.size() && i < 6; i++) {
                out.add(truncateValue(list.get(i), depth + 1));
            }
            if (list.size() > 6) {
                out.add("…共 " + list.size() + " 项");
            }
            return out;
        }
        if (value instanceof String text) {
            return text.length() <= MAX_VALUE_CHARS ? text : text.substring(0, MAX_VALUE_CHARS) + "…";
        }
        return value;
    }

    // ===================== 小工具 =====================

    private static boolean isBlankValue(Object value) {
        if (value instanceof String text) {
            return text.trim().isEmpty();
        }
        if (value instanceof List<?> list) {
            return list.isEmpty();
        }
        if (value instanceof Map<?, ?> map) {
            return map.isEmpty();
        }
        return false;
    }

    private static Integer asInt(Object value) {
        if (value instanceof Integer number) {
            return number;
        }
        if (value instanceof Number number) {
            double d = number.doubleValue();
            return d == Math.rint(d) ? (int) d : null;
        }
        if (value instanceof String text) {
            try {
                return Integer.valueOf(text.trim());
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return null;
    }

    private static Double asDouble(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text) {
            try {
                return Double.valueOf(text.trim());
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return null;
    }

    private static String typeName(Object value) {
        if (value instanceof Map<?, ?>) {
            return "object";
        }
        if (value instanceof List<?>) {
            return "array";
        }
        if (value instanceof Number) {
            return "number";
        }
        if (value instanceof Boolean) {
            return "boolean";
        }
        return "string";
    }

    private static String trimNumber(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value) : String.valueOf(value);
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}

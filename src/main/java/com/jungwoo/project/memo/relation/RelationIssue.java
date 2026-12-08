package com.jungwoo.project.memo.relation;

import java.time.LocalDateTime;

/**
 * 항목을 어떤 자리에 두면 관계가 어떻게 되는가 — 사람이 옮길 때 보여 주는 안내 한 줄. 막지 않는다(설계 23번 §정책).
 *
 * @param code         LATE(앞 관계인데 대상 시작보다 늦게 끝남) · EARLY(뒤 관계인데 대상이 끝나기 전에 시작) · MISSING(대상이 없어짐)
 * @param kind         관계의 앞/뒤
 * @param name         관계 이름(예: "자료구조 시험"), 없으면 null
 * @param targetAt     경계 시각(앞이면 대상 시작, 뒤면 대상 끝). MISSING이면 저장 당시 스냅숏
 * @param message      화면에 그대로 쓰는 문장
 * @param relationId   저장된 관계의 id(3단계). 저장 전 관계를 확인한 것이면 null
 * @param key          [그대로 두기]에 돌려보낼 값 — "관계 id@경계". 경계가 바뀌면 key도 바뀐다. relationId가 없으면 null
 * @param acknowledged 사용자가 이 경계를 [그대로 두기]로 알고 뒀다 — 화면은 말풍선 대신 흐린 표시만 남긴다
 */
public record RelationIssue(String code, RelationKind kind, String name, LocalDateTime targetAt, String message,
                            Long relationId, String key, boolean acknowledged) {

    public static final String LATE = "LATE";
    public static final String EARLY = "EARLY";
    public static final String MISSING = "MISSING";

    public RelationIssue(String code, RelationKind kind, String name, LocalDateTime targetAt, String message) {
        this(code, kind, name, targetAt, message, null, null, false);
    }

    /** [그대로 두기]의 key. 경계를 모르면 "-"(그런 관계는 알고 둘 수 없다). */
    public static String keyOf(Long relationId, LocalDateTime bound) {
        return relationId + "@" + (bound == null ? "-" : bound.toString());
    }

    /** key를 읽는다. 모양이 틀리면 null. */
    public static Key parseKey(String key) {
        if (key == null) {
            return null;
        }
        int at = key.indexOf('@');
        if (at <= 0 || at == key.length() - 1) {
            return null;
        }
        try {
            Long id = Long.valueOf(key.substring(0, at).strip());
            String rest = key.substring(at + 1).strip();
            return new Key(id, "-".equals(rest) ? null : LocalDateTime.parse(rest));
        } catch (RuntimeException e) {
            return null;
        }
    }

    public record Key(Long relationId, LocalDateTime bound) {
    }
}

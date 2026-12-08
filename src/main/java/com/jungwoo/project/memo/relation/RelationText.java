package com.jungwoo.project.memo.relation;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.TextStyle;
import java.util.Locale;

/**
 * 관계를 사람이 읽는 말로. 화면·상담 맥락·변경 카드가 같은 문장을 쓴다.
 *
 * <p>예: "자료구조 시험(12/8 화 14:00) 전", "12/9 수 18:00 전", 옮긴 뒤 안내 "자료구조 시험(12/8 화 14:00) 뒤예요".
 * 0시 경계(날짜만 있는 과제 마감 = 그다음 날 0시)는 "12/8 화 24:00"으로 적는다 — "12/9 0:00"은 하루 늦게 읽힌다.
 */
public final class RelationText {

    private RelationText() {
    }

    /** "12/8 화 14:00". 0시는 전날 24:00. */
    public static String when(LocalDateTime at) {
        if (at == null) {
            return "";
        }
        LocalDateTime shown = at;
        String time;
        if (at.toLocalTime().equals(LocalTime.MIDNIGHT)) {
            shown = at.minusDays(1);
            time = "24:00";
        } else {
            time = String.format("%02d:%02d", at.getHour(), at.getMinute());
        }
        String day = shown.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.KOREAN);
        return shown.getMonthValue() + "/" + shown.getDayOfMonth() + " " + day + " " + time;
    }

    /** 관계 한 줄: "자료구조 시험(12/8 화 14:00) 전" · "수업(12/8 화 14:00~17:00) 뒤" · "12/9 수 18:00 전". */
    public static String line(PlanRelation relation, LocalDateTime startAt, LocalDateTime endAt) {
        String name = relation.displayName();
        String span = span(relation.kind(), startAt, endAt);
        String tail = relation.kind() == RelationKind.AFTER ? " 뒤" : " 전";
        return (name == null ? span : name + "(" + span + ")") + tail;
    }

    /** 저장 당시 시각으로 쓴 한 줄. */
    public static String line(PlanRelation relation) {
        return line(relation, relation.targetStartAt(), relation.targetEndAt());
    }

    /** 다시 읽은 시각으로 쓴 한 줄. 대상이 없어졌으면 그 사실을 적는다. */
    public static String line(ResolvedRelation resolved) {
        if (!resolved.resolved()) {
            String name = resolved.relation().displayName();
            return name == null ? "연결된 일정이 없어졌어요" : name + " — 일정이 없어졌어요";
        }
        return line(resolved.relation(), resolved.startAt(), resolved.endAt());
    }

    static String span(RelationKind kind, LocalDateTime startAt, LocalDateTime endAt) {
        if (kind == RelationKind.AFTER && startAt != null && endAt != null && !endAt.equals(startAt)) {
            String end = endAt.toLocalDate().equals(startAt.toLocalDate()) && !endAt.toLocalTime().equals(LocalTime.MIDNIGHT)
                    ? String.format("%02d:%02d", endAt.getHour(), endAt.getMinute())
                    : when(endAt);
            return when(startAt) + "~" + end;
        }
        return when(kind == RelationKind.AFTER && endAt != null ? endAt : startAt);
    }

    /** 앞 관계인데 대상 시작보다 늦게 끝날 때. */
    static String lateMessage(PlanRelation relation, LocalDateTime targetStart) {
        String name = relation.displayName();
        return name == null
                ? "정한 시각(" + when(targetStart) + ")보다 늦게 끝나요"
                : name + "(" + when(targetStart) + ") 뒤예요";
    }

    /** 뒤 관계인데 대상이 끝나기 전에 시작할 때. */
    static String earlyMessage(PlanRelation relation, LocalDateTime targetStart, LocalDateTime targetEnd) {
        String name = relation.displayName();
        return name == null
                ? "정한 시각(" + when(targetEnd != null ? targetEnd : targetStart) + ")보다 일찍 시작해요"
                : name + "(" + span(RelationKind.AFTER, targetStart, targetEnd) + ")이 끝나기 전이에요";
    }

    static String missingMessage(PlanRelation relation) {
        String name = relation.displayName();
        return name == null ? "연결된 일정이 없어졌어요" : "연결된 일정(" + name + ")이 없어졌어요";
    }
}

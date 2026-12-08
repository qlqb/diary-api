-- =====================================================================
-- 2026-12-08 일정 관계: "이 항목은 이 일정 전까지/뒤에"를 저장하는 표
-- =====================================================================
--
-- 설계: docs/product/23-schedule-relations.md(1·2단계). Codex 계획 검토 반영(§검토).
-- 앞선 마이그레이션: docs/sql/2026-12-07-memory-lifespan.sql. 이 파일은 그 뒤에 적용한다.
-- 기존 마감 정리는 따로 있다: docs/sql/2026-12-08-clear-baseless-deadlines.sql(일회성, 새 서버를 올린 뒤).
--
-- 왜:
--   - 12/7 계획에서 AI는 항목마다 "자료구조 시험(12/8 화 14:00) 전"처럼 일정 줄을 가리켰는데, 서버가 그 연결을 버리고 근거 없는
--     마감(계획 끝날·AI 완료 목표)을 execution_items.deadline_at에 남겼다. 연결을 시각으로 베끼지 않고 대상을 가리켜 저장하면,
--     대상이 옮겨져도 확인이 새 시각을 따라간다.
--   - 앞(BEFORE)은 대상 시작이, 뒤(AFTER)는 대상 끝이 경계라 시작·끝 스냅숏을 따로 둔다(과제·그냥 시각은 시작=끝).
--   - 반복 일정 회차는 (반복 일정 id, 원래 날짜)로 가리킨다 — 옮겨진 회차도 원래 날짜로 찾는다(routine_exceptions.exception_date).
--   - 같은 (항목, 앞/뒤, 대상)은 한 번만: target_key + UNIQUE. INSERT IGNORE로 재시도·재확정에도 중복되지 않는다.
--   - 외래키를 두지 않는다(다른 실행 표와 같은 관례). 항목이 지워져도 관계는 남지만 항목 기준으로만 읽는다.
--
-- 다시 돌려도 된다(CREATE TABLE IF NOT EXISTS, MariaDB 10.4).
--
-- 적용: mysql --default-character-set=utf8mb4 memo < docs/sql/2026-12-08-schedule-relations.sql
-- 순서: 이 표는 옛 서버가 읽지 않으므로 옛 서버가 떠 있어도 먼저 만들어도 된다. 새 서버는 이 표가 있어야 뜬다(관계 조회).
-- 테스트 DB(memo_test): scripts/test-db/prepare-memo-test.sh의 PENDING_MIGRATIONS에 넣었다.
--
-- 적용 후 확인:
--   SHOW TABLES LIKE 'schedule_relations';
--
-- 되돌리기(새 서버를 내린 뒤에만. 저장된 관계가 함께 사라진다 — 먼저 덤프):
--   DROP TABLE IF EXISTS schedule_relations;

CREATE TABLE IF NOT EXISTS schedule_relations (
    relation_id              BIGINT       NOT NULL AUTO_INCREMENT,
    user_id                  BIGINT       NOT NULL,
    execution_item_id        BIGINT       NOT NULL COMMENT '관계를 가진 항목',
    kind                     VARCHAR(10)  NOT NULL COMMENT 'BEFORE: 대상 시작 전에 끝 / AFTER: 대상 끝 뒤에 시작',
    target_type              VARCHAR(16)  NOT NULL,
    target_key               VARCHAR(80)  NOT NULL COMMENT '같은 대상 판별(예: ROUTINE:12:2026-12-08)',
    target_routine_id        BIGINT       NULL     COMMENT 'ROUTINE: 반복 일정',
    target_source_date       DATE         NULL     COMMENT 'ROUTINE: 그 회차의 원래 날짜',
    target_commitment_id     BIGINT       NULL     COMMENT 'COMMITMENT: 약속·근무',
    target_assignment_id     BIGINT       NULL     COMMENT 'ASSIGNMENT: 과제',
    target_execution_item_id BIGINT       NULL     COMMENT 'ITEM: 시각이 정해진 다른 항목',
    target_start_at          DATETIME     NULL     COMMENT '저장 당시 대상 시작(TIME이면 그 시각 자체). 확인은 대상을 다시 읽는다',
    target_end_at            DATETIME     NULL     COMMENT '저장 당시 대상 끝',
    target_title             VARCHAR(100) NULL     COMMENT '저장 당시 대상 이름(대상이 없어졌을 때 설명용)',
    label                    VARCHAR(60)  NULL     COMMENT 'AI가 붙인 이름(예: 자료구조 시험)',
    basis                    VARCHAR(16)  NOT NULL COMMENT 'PLAN_AI: 계획 AI가 입력 줄을 근거로 / USER: 사용자',
    plan_version_id          BIGINT       NULL     COMMENT '관계를 건 계획 판',
    created_at               DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at               DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (relation_id),
    CONSTRAINT chk_schedule_relations_kind CHECK (kind IN ('BEFORE', 'AFTER')),
    CONSTRAINT chk_schedule_relations_target_type
        CHECK (target_type IN ('ROUTINE', 'COMMITMENT', 'ASSIGNMENT', 'ITEM', 'TIME')),
    CONSTRAINT chk_schedule_relations_basis CHECK (basis IN ('PLAN_AI', 'USER')),
    UNIQUE KEY uk_schedule_relations_item_target (execution_item_id, kind, target_key),
    INDEX idx_schedule_relations_user_item (user_id, execution_item_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci
  COMMENT = '항목과 일정의 앞뒤 관계(설계 23번). 대상은 가리키고 시각은 스냅숏으로만 둔다';

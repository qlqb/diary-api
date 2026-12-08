-- =====================================================================
-- 2026-12-07 기억의 수명: 기억 행의 판, 기억 변경 이력, 백그라운드 정리 실행
-- =====================================================================
--
-- 설계: docs/product/22-memory-lifespan.md §6(다시 말함)·§7(이력·되돌리기)·§11(정리), Codex 검토 두 번 반영(§15).
-- 앞선 마이그레이션: docs/sql/2026-11-29-plan-intensity-high.sql. 이 파일은 그 뒤에 적용한다.
--
-- 왜:
--   - 기억의 저장·교체·보관을 승인 없이 하는 대신, 모든 자동 변경을 이력에 남기고 되돌릴 수 있게 한다(user_context_changes).
--   - 정리와 되돌리기는 "읽은 뒤 바뀌지 않은 행"만 바꾼다. 초 단위 updated_at으로는 같은 초의 두 변경을 구분하지 못해
--     정수 판(version)을 둔다. 기억 행이 바뀔 때마다 1씩 오른다(매퍼의 UPDATE마다 version = version + 1).
--   - 백그라운드 정리는 번호 수위 대신 "정리가 마지막으로 본 판"(cleanup_checked_version)으로 대상을 고른다 —
--     늦게 커밋된 기억과 다시 말해 바뀐 기억을 놓치지 않는다.
--   - 같은 말을 다시 하면 source_message_id가 마지막 메시지로 바뀐다. 처음 말한 메시지는 first_source_message_id에 남긴다.
--
-- 다시 돌려도 된다(ADD COLUMN IF NOT EXISTS·CREATE TABLE IF NOT EXISTS, MariaDB 10.4).
--
-- 적용: mysql --default-character-set=utf8mb4 memo < docs/sql/2026-12-07-memory-lifespan.sql
--   문자 집합을 빼면 Windows의 mysql 클라이언트가 파일을 euckr로 읽어 한글 COMMENT가 깨진다(2026-12-07 memo_test에서 확인).
--
-- 배포 순서: 옛 서버를 모두 내린다 → 이 마이그레이션 → 새 서버. 옛 서버와 새 서버를 함께 돌리지 않는다 — 옛 서버의 UPDATE는
-- 판(version)을 올리지 않아, 그사이 옛 서버가 바꾼 기억을 새 서버의 되살리기·정리가 "읽은 뒤 그대로"로 보고 덮을 수 있다.
-- 거꾸로(새 서버 먼저) 하면 새 서버가 없는 열을 읽다 실패한다. 개발 PC에서는 IntelliJ 서버(devtools 재시작 포함)도 먼저 멈춘다.
-- 테스트 DB(memo_test): scripts/test-db/prepare-memo-test.sh의 PENDING_MIGRATIONS에 넣었다 — 다시 만든다.
--
-- 적용 후 확인:
--   SHOW COLUMNS FROM user_contexts WHERE Field IN ('version', 'cleanup_checked_version', 'first_source_message_id');
--   SHOW TABLES LIKE 'user_context_changes';
--   SHOW TABLES LIKE 'memory_cleanup_runs';
--
-- 되돌리기(새 서버를 내린 뒤에만. 이력·정리 기록이 함께 사라진다 — 먼저 덤프):
--   DROP TABLE IF EXISTS memory_cleanup_runs;
--   DROP TABLE IF EXISTS user_context_changes;
--   ALTER TABLE user_contexts DROP COLUMN IF EXISTS first_source_message_id,
--                             DROP COLUMN IF EXISTS cleanup_checked_version,
--                             DROP COLUMN IF EXISTS version;

-- ---------------------------------------------------------------------
-- 1. 기억 행: 판, 정리가 본 판, 처음 말한 메시지
-- ---------------------------------------------------------------------
ALTER TABLE user_contexts
    ADD COLUMN IF NOT EXISTS version                 INT    NOT NULL DEFAULT 0
        COMMENT '행이 바뀔 때마다 1씩 오른다(상태·기간·근거·발화 시각·단원). 정리·되돌리기의 낙관적 검사',
    ADD COLUMN IF NOT EXISTS cleanup_checked_version INT    NULL
        COMMENT '백그라운드 정리가 마지막으로 본 판. version과 다르면(또는 NULL) 정리 대상',
    ADD COLUMN IF NOT EXISTS first_source_message_id BIGINT NULL
        COMMENT '처음 말한 사용자 메시지. 다시 말해도 바뀌지 않는다(source_message_id는 마지막 메시지)';

-- 이미 있는 행의 처음 출처는 지금 출처로 채운다(예전에 다시 말해 덮어쓴 것은 되살릴 수 없다).
-- updated_at = updated_at: ON UPDATE CURRENT_TIMESTAMP가 모든 행의 갱신 시각을 지금으로 바꾸지 않게 한다.
UPDATE user_contexts
   SET first_source_message_id = source_message_id,
       updated_at = updated_at
 WHERE first_source_message_id IS NULL
   AND source_message_id IS NOT NULL;

-- ---------------------------------------------------------------------
-- 2. 기억 변경 이력 (행 삭제 없음. 되돌리면 undone_at만 찍는다)
--    있던 기억이 바뀐 일만 남긴다(새로 더한 기억은 남기지 않는다). 되돌릴 수 있는 것은 그 기억의 마지막 변경뿐이다 —
--    이 변경 뒤에 같은 기억을 건드린 이력이 없고, 기억의 지금 판이 context_version·new_context_version과 같을 때.
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS user_context_changes (
    change_id                BIGINT       NOT NULL AUTO_INCREMENT,
    user_id                  BIGINT       NOT NULL,
    context_id               BIGINT       NOT NULL COMMENT '상태·기간이 바뀐 기억(교체면 옛 기억)',
    new_context_id           BIGINT       NULL     COMMENT '교체한 새 기억(REPLACED). 그 밖에는 NULL',
    new_created              TINYINT(1)   NOT NULL DEFAULT 0
        COMMENT '새 기억이 이 변경으로 생겼나(1). 이미 있던 기억을 다시 말한 것이면 0 — 되돌릴 때 0이면 새 기억을 보관하지 않는다',
    action                   VARCHAR(16)  NOT NULL,
    actor                    VARCHAR(16)  NOT NULL,
    prev_status              VARCHAR(20)  NULL     COMMENT '바뀌기 전 상태. 되돌리면 이 상태로',
    prev_scope_start         DATE         NULL,
    prev_scope_end           DATE         NULL,
    new_scope_start          DATE         NULL,
    new_scope_end            DATE         NULL,
    context_version          INT          NULL     COMMENT '바꾼 뒤 context_id 행의 판',
    new_context_version      INT          NULL     COMMENT '바꾼 뒤 new_context_id 행의 판',
    reason                   VARCHAR(300) NULL     COMMENT '정리는 AI가 쓴 한 문장, 거두기는 사용자 인용',
    source_message_id        BIGINT       NULL     COMMENT '원인이 된 사용자 메시지(상담 턴)',
    run_id                   BIGINT       NULL     COMMENT '백그라운드 정리 실행(memory_cleanup_runs.run_id)',
    undone_at                DATETIME     NULL,
    created_at               DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (change_id),
    CONSTRAINT chk_user_context_changes_action
        CHECK (action IN ('REPLACED', 'SCOPED', 'ARCHIVED', 'WITHDRAWN')),
    CONSTRAINT chk_user_context_changes_actor
        CHECK (actor IN ('CONSULT', 'CLEANUP', 'USER')),
    CONSTRAINT chk_user_context_changes_prev_status
        CHECK (prev_status IS NULL OR prev_status IN ('ACTIVE', 'STALE')),
    INDEX idx_user_context_changes_user (user_id, created_at),
    INDEX idx_user_context_changes_context (user_id, context_id),
    INDEX idx_user_context_changes_new (user_id, new_context_id),
    INDEX idx_user_context_changes_run (run_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci
  COMMENT = '기억 변경 이력(설계 22번 §7). 자동 변경을 사용자가 보고 되돌릴 수 있게 한다';

-- ---------------------------------------------------------------------
-- 3. 백그라운드 정리 실행 (사용자별로 열린 실행은 하나)
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS memory_cleanup_runs (
    run_id          BIGINT       NOT NULL AUTO_INCREMENT,
    user_id         BIGINT       NOT NULL,
    status          VARCHAR(16)  NOT NULL DEFAULT 'RUNNING',
    open_guard      TINYINT AS (CASE WHEN status = 'RUNNING' THEN 1 ELSE NULL END) PERSISTENT,
    lease_owner     VARCHAR(64)  NULL,
    lease_until     DATETIME     NULL,
    lease_token     BIGINT       NOT NULL DEFAULT 0
        COMMENT '임대를 거두면 +1. 결과 반영은 토큰이 같고 RUNNING일 때만 — 늦게 돌아온 작업자의 결과는 버려진다',
    candidate_count INT          NOT NULL DEFAULT 0,
    reference_count INT          NOT NULL DEFAULT 0,
    change_count    INT          NOT NULL DEFAULT 0,
    decisions_json  MEDIUMTEXT   NULL COMMENT '판정 전부와 대상별 결과(반영·건너뜀과 이유)',
    model           VARCHAR(80)  NULL,
    error_code      VARCHAR(40)  NULL,
    error_message   VARCHAR(500) NULL,
    started_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finished_at     DATETIME     NULL,
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (run_id),
    CONSTRAINT chk_memory_cleanup_runs_status CHECK (status IN ('RUNNING', 'DONE', 'FAILED')),
    CONSTRAINT chk_memory_cleanup_runs_decisions CHECK (decisions_json IS NULL OR JSON_VALID(decisions_json)),
    UNIQUE KEY uq_memory_cleanup_runs_open (user_id, open_guard),
    INDEX idx_memory_cleanup_runs_user (user_id, status, run_id),
    INDEX idx_memory_cleanup_runs_lease (status, lease_until)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci
  COMMENT = '백그라운드 기억 정리 실행(설계 22번 §11)';

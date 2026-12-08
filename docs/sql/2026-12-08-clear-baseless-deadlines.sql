-- =====================================================================
-- 2026-12-08 일회성 정리: 근거 없이 저장된 마감(execution_items.deadline_at) 백업 후 비우기
-- =====================================================================
--
-- 설계: docs/product/23-schedule-relations.md §1-3. 사용자 결정(12/8): "이미 확정된 항목의 가짜 마감도 같이 지워".
--
-- 왜:
--   - 11/29 이후 계획 확정은 AI의 완료 목표 시각(= 대개 그 항목의 끝 시각)이나 계획 끝날을 마감으로 저장했다. 근거 줄(수업·과제)이
--     있던 값과 구별할 출처 열이 없다. 12/8 02:00 실제 DB(읽기만): 마감 있는 항목 29개(PLANNED 22·DONE 7) 모두 이미 지난 시각,
--     앞으로 올 마감 0개 — 남은 값은 배치에 쓰일 수 없고, 지난 마감은 다시 배치할 때 "마감 전에 넣을 시간이 없어요"만 만든다.
--   - 앞으로의 마감은 schedule_relations(관계)가 맡는다. 새 서버는 deadline_at을 쓰지 않고, 읽을 때는 관계를 먼저 본다.
--
-- 안전:
--   - 백업 표를 먼저 만든다(CREATE TABLE IF NOT EXISTS ... AS SELECT). 이미 있으면 다시 만들지 않는다.
--   - 비우기는 백업 표와 JOIN해 "백업한 값을 아직 그대로 가진 행"만 NULL로 한다. 그래서 다시 돌려도 첫 실행 뒤에 새로 생긴 마감은
--     건드리지 않는다(Codex 계획 검토 높음2).
--   - MariaDB의 DDL은 암묵적으로 커밋한다 — 두 문장은 한 트랜잭션이 아니다. 백업이 실패하면 비우기를 돌리지 않는다(mysql 클라이언트는
--     첫 오류에서 멈춘다).
--
-- 순서(Codex 계획 검토 높음3): 메모 DB 덤프 → 2026-12-08-schedule-relations.sql → 새 서버 코드 → 이 파일.
--
-- 적용: mysql --default-character-set=utf8mb4 memo < docs/sql/2026-12-08-clear-baseless-deadlines.sql
-- 테스트 DB에는 넣지 않는다(데이터 정리라 스키마와 무관).
--
-- 적용 전·후 확인:
--   SELECT COUNT(*), SUM(deadline_at > NOW()) FROM execution_items WHERE deadline_at IS NOT NULL;   -- 앞으로 올 마감 수
--   SELECT COUNT(*) FROM execution_item_deadline_backup_20261208;
--
-- 되돌리기:
--   UPDATE execution_items e JOIN execution_item_deadline_backup_20261208 b ON b.execution_item_id = e.execution_item_id
--      SET e.deadline_at = b.deadline_at WHERE e.deadline_at IS NULL;

CREATE TABLE IF NOT EXISTS execution_item_deadline_backup_20261208
    ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci
    COMMENT = '2026-12-08 근거 없는 마감 정리 전 execution_items.deadline_at 백업(설계 23번 §1-3)'
AS SELECT execution_item_id, user_id, deadline_at, NOW() AS backed_up_at
     FROM execution_items
    WHERE deadline_at IS NOT NULL;

UPDATE execution_items e
  JOIN execution_item_deadline_backup_20261208 b ON b.execution_item_id = e.execution_item_id
   SET e.deadline_at = NULL
 WHERE e.deadline_at = b.deadline_at;

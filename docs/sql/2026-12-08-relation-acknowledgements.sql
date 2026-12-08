-- =====================================================================
-- 2026-12-08 일정 관계 3단계: [그대로 두기]를 기억하는 칸
-- =====================================================================
--
-- 설계: docs/product/23-schedule-relations.md(3단계 — 관계가 깨질 때 말풍선).
-- 앞선 마이그레이션: docs/sql/2026-12-08-schedule-relations.sql(이 표를 만든다). 이 파일은 그 뒤에 적용한다.
--
-- 왜:
--   - 사람이 항목을 옮겨 관계("자료구조 시험 전")를 어기면 일정 탭이 블록 아래 말풍선으로 알리고 AI가 고른 다른 자리를 보여 준다.
--     사용자가 [그대로 두기]를 누르면 그 관계와 **그때의 경계(시험 시각)**를 적어 둔다 — 같은 경계를 다시 어겨도 말풍선을 띄우지 않고
--     블록에 흐린 표시만 남긴다. 시험 시각이 바뀌면(경계가 달라지면) 다시 알린다.
--   - 새로 고침해도 알고 둔 것이 남아야 해서 화면이 아니라 서버에 둔다.
--   - 남은 분량 복사(copyToItem)는 칼럼을 나열해 복사하므로 새 조각에는 알고 둠이 따라가지 않는다(새 조각은 처음 어길 때 다시 알린다).
--
-- 다시 돌려도 된다(ADD COLUMN IF NOT EXISTS, MariaDB 10.4).
--
-- 적용: mysql --default-character-set=utf8mb4 memo < docs/sql/2026-12-08-relation-acknowledgements.sql
-- 순서: 옛 서버는 이 칸을 모르므로 먼저 더해도 된다. 새 서버의 [그대로 두기] 저장은 이 칸이 있어야 한다(없으면 그 요청만 실패한다).
-- 테스트 DB(memo_test): scripts/test-db/prepare-memo-test.sh의 PENDING_MIGRATIONS에 넣었다.
--
-- 적용 후 확인:
--   SHOW COLUMNS FROM schedule_relations LIKE 'acknowledged%';
--
-- 되돌리기(새 서버를 내린 뒤에만. 알고 둔 기록이 사라진다 — 말풍선이 다시 뜰 뿐 다른 데이터는 그대로다):
--   ALTER TABLE schedule_relations DROP COLUMN IF EXISTS acknowledged_at, DROP COLUMN IF EXISTS acknowledged_bound_at;

ALTER TABLE schedule_relations
    ADD COLUMN IF NOT EXISTS acknowledged_bound_at DATETIME NULL
        COMMENT '[그대로 두기] 때의 경계(앞이면 대상 시작, 뒤면 대상 끝, 없어진 대상은 저장 당시 경계). 경계가 같으면 다시 알리지 않는다'
        AFTER plan_version_id,
    ADD COLUMN IF NOT EXISTS acknowledged_at DATETIME NULL
        COMMENT '[그대로 두기]를 누른 때'
        AFTER acknowledged_bound_at;

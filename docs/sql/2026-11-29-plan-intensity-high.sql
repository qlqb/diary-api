-- =====================================================================
-- 2026-11-29 계획 강도에 '많이'(HIGH)를 더한다
-- =====================================================================
--
-- 앞선 마이그레이션: docs/sql/2026-11-19-message-kind.sql. 이 파일은 그 뒤에 적용한다.
--
-- 왜: 강도를 "쓸 수 있는 시간을 얼마나 채울지" 네 단계로 나눴다(2026-11-29 사용자 결정).
--   LIGHT    널널하게   하루 1~2덩어리, 핵심만
--   NORMAL   적당히     하루의 절반쯤 공부하고 나머지는 비운다
--   HIGH     많이       꽉 채우기에서 하루 한두 번 긴 휴식과 하루 중 한 덩어리(예: 저녁)를 더 비운다   ← 새 값
--   FOCUSED  꽉 채우기  잠·식사·이동·등록 일정·짧은 휴식만 비운다
-- 기존 이름(LIGHT/NORMAL/FOCUSED)은 그대로 둔다 — 저장된 행이 계속 유효하다. CHECK 제약만 넓힌다.
--
-- 다시 돌려도 된다(DROP CONSTRAINT IF EXISTS, MariaDB 10.4).
--
-- 배포 순서: 이 마이그레이션 → 서버. 순서를 거꾸로 하면 HIGH 제안·계획 저장이 CHECK 위반으로 실패한다.
-- 테스트 DB(memo_test)도 스키마가 바뀌었으므로 다시 만든다: bash scripts/test-db/prepare-memo-test.sh
--
-- 적용 후 확인:
--   SELECT CONSTRAINT_NAME, CHECK_CLAUSE FROM information_schema.CHECK_CONSTRAINTS
--    WHERE CONSTRAINT_SCHEMA = DATABASE()
--      AND CONSTRAINT_NAME IN ('chk_ai_proposals_plan_intensity', 'chk_plan_versions_intensity');
--
-- 되돌리기(새 서버를 내리고 HIGH 행이 없을 때만):
--   아래 두 ADD CONSTRAINT의 IN 목록에서 'HIGH'를 뺀 것으로 다시 만든다.

ALTER TABLE ai_proposals DROP CONSTRAINT IF EXISTS chk_ai_proposals_plan_intensity;
ALTER TABLE ai_proposals ADD CONSTRAINT chk_ai_proposals_plan_intensity CHECK (
    plan_intensity IS NULL
 OR plan_intensity IN ('LIGHT', 'NORMAL', 'HIGH', 'FOCUSED')
);

ALTER TABLE plan_versions DROP CONSTRAINT IF EXISTS chk_plan_versions_intensity;
ALTER TABLE plan_versions ADD CONSTRAINT chk_plan_versions_intensity CHECK (
    intensity IS NULL
 OR intensity IN ('LIGHT', 'NORMAL', 'HIGH', 'FOCUSED')
);

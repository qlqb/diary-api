-- =====================================================================
-- 2026-11-19 상담 메시지 종류(ai_messages.message_kind)
-- =====================================================================
--
-- 앞선 마이그레이션: docs/sql/2026-10-26-change-bundles.sql. 이 파일은 그 뒤에 적용한다.
--
-- 왜: 계획 생성기에 넘기는 "사용자가 말한 것"에 버튼 자리표시 문구("(기간 계획 초안 생성 요청)")가 섞여 실제 발언을 밀어냈다
--     (2026-11-18, 대화 2170 — 최근 발언 8칸 중 5칸이 그런 줄이었다). 내용을 문자열로 비교해 거르지 않도록, 저장할 때
--     "사용자가 직접 쓴 글이 있는가"를 남긴다.
--
--   USER_TEXT    사용자가 글을 입력했다(버튼과 함께 보낸 글 포함)
--   ACTION_ONLY  버튼·가져오기만 있었고 내용은 서버가 적은 자리표시 문구다
--   NULL         이 열이 생기기 전의 행, 그리고 ASSISTANT 메시지
--
-- 추가형이다(NULL 허용 열). 기존 행은 고치지 않는다 — 옛 행은 서버가 읽을 때 자리표시 문구와 정확히 같은지로만 판정한다
-- (ConversationMessages.actionOnly). 보정 UPDATE를 하지 않는 이유: 보정한 행과 새 행을 나중에 구별할 수 없게 되고, 읽을 때의
-- 판정과 규칙이 둘로 갈린다.
-- 다시 돌려도 된다(IF NOT EXISTS, MariaDB 10.4).
--
-- 배포 순서: 이 마이그레이션 → 서버. 옛 서버는 이 열을 모른 채 그대로 동작한다(INSERT가 열 목록을 적는다).
-- 테스트 DB(memo_test)는 스키마가 바뀌었으므로 다시 만든다: bash scripts/test-db/prepare-memo-test.sh
--
-- 적용 후 확인:
--   SHOW COLUMNS FROM ai_messages LIKE 'message_kind';
--
-- 되돌리기(새 서버를 내린 뒤):
--   ALTER TABLE ai_messages DROP CONSTRAINT IF EXISTS chk_ai_messages_message_kind, DROP COLUMN IF EXISTS message_kind;

ALTER TABLE ai_messages
    ADD COLUMN IF NOT EXISTS message_kind VARCHAR(20) NULL AFTER status;

ALTER TABLE ai_messages DROP CONSTRAINT IF EXISTS chk_ai_messages_message_kind;
ALTER TABLE ai_messages ADD CONSTRAINT chk_ai_messages_message_kind
    CHECK (message_kind IS NULL OR message_kind IN ('USER_TEXT', 'ACTION_ONLY'));

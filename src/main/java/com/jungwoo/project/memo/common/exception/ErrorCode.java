package com.jungwoo.project.memo.common.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * 애플리케이션 전체의 에러 코드 정의
 *
 * 각 에러는 다음 정보를 포함:
 * - HTTP 상태 코드
 * - 에러 코드 (클라이언트가 에러 타입을 식별하는 용도)
 * - 에러 메시지 (사용자에게 표시될 메시지)
 */
@Getter
@RequiredArgsConstructor
public enum ErrorCode {

    // ===== 400 Bad Request =====
    INVALID_INPUT_VALUE(HttpStatus.BAD_REQUEST, "E400_001", "입력값이 올바르지 않습니다"),
    INVALID_TYPE_VALUE(HttpStatus.BAD_REQUEST, "E400_002", "입력 타입이 올바르지 않습니다"),
    MISSING_INPUT_VALUE(HttpStatus.BAD_REQUEST, "E400_003", "필수 입력값이 누락되었습니다"),
    INVALID_TIME_RANGE(HttpStatus.BAD_REQUEST, "E400_004", "종료 시각은 시작 시각보다 이후여야 합니다"),
    MOVE_TARGET_DATE_INVALID(HttpStatus.BAD_REQUEST, "E400_006", "이동 대상 날짜가 현재 날짜와 같습니다"),
    PLAN_PLACEMENT_IN_PAST(HttpStatus.BAD_REQUEST, "E400_026",
            "이미 지난 시간에는 배치할 수 없습니다. 기간을 다시 잡아 주세요"),
    // E400_027은 PLAN_TARGET_EXCEEDS_ITEM_CAP이었다. 예산이 항목 상한을 넘으면 거절하는 대신
    // 상한으로 깎고 그 사실을 응답에 싣기로 해 제거했다(2026-09-04). 번호는 재사용하지 않는다.
    REDUCE_TITLE_UNCHANGED(HttpStatus.BAD_REQUEST, "E400_007", "줄인 후 제목이 기존 제목과 같습니다"),
    TIME_FIXED_REQUIRES_TIME(HttpStatus.BAD_REQUEST, "E400_008", "시간 고정 블록은 시작/종료 시각이 필요합니다"),
    PARTIAL_TIME_RANGE(HttpStatus.BAD_REQUEST, "E400_009", "시작/종료 시각은 함께 입력해야 합니다"),
    TASK_MUST_NOT_HAVE_TIME(HttpStatus.BAD_REQUEST, "E400_011", "시간 미지정 작업은 시작/종료 시각을 가질 수 없습니다"),
    INVALID_PROPOSAL_ITEM_SELECTION(HttpStatus.BAD_REQUEST, "E400_012", "제안 항목 선택이 올바르지 않습니다"),
    EXECUTION_ITEM_NO_ACTUAL_CHANGE(HttpStatus.BAD_REQUEST, "E400_013", "변경된 내용이 없습니다"),
    UNSUPPORTED_FILE_TYPE(HttpStatus.BAD_REQUEST, "E400_014", "지원하지 않는 파일 형식입니다"),
    FILE_TOO_LARGE(HttpStatus.BAD_REQUEST, "E400_015", "파일 크기가 너무 큽니다"),
    EMPTY_FILE(HttpStatus.BAD_REQUEST, "E400_016", "빈 파일입니다"),
    MATERIAL_ANALYSIS_NOT_DRAFT(HttpStatus.BAD_REQUEST, "E400_017", "이미 처리된 분석 결과입니다"),
    MATERIAL_EXTRACTION_NOT_READY(HttpStatus.BAD_REQUEST, "E400_018", "자료에서 텍스트를 추출하지 못해 분석할 수 없습니다"),
    STUDY_RECOMMENDATION_NOT_SUGGESTED(HttpStatus.BAD_REQUEST, "E400_019", "이미 처리된 학습 추천입니다"),
    REDUCE_MUST_SHORTEN(HttpStatus.BAD_REQUEST, "E400_020", "줄이기는 지금보다 짧은 시간으로만 가능합니다"),
    // 반복 일정은 자정 넘김(end <= start)이 정상값이라 INVALID_TIME_RANGE를 쓸 수 없다.
    // 여기서 막는 것은 길이 0(시작 == 종료)과 초·나노가 섞인 시각이다.
    ROUTINE_TIME_INVALID(HttpStatus.BAD_REQUEST, "E400_021",
            "반복 일정의 시각은 분 단위여야 하고, 시작과 종료가 같을 수 없습니다"),
    ROUTINE_WEEKDAYS_REQUIRED(HttpStatus.BAD_REQUEST, "E400_022", "반복 일정은 요일을 하나 이상 골라야 합니다"),
    ROUTINE_RANGE_INVALID(HttpStatus.BAD_REQUEST, "E400_023", "반복 일정의 종료일은 시작일과 같거나 이후여야 합니다"),
    ROUTINE_EXCEPTION_DATE_INVALID(HttpStatus.BAD_REQUEST, "E400_024",
            "예외 날짜가 이 반복 일정의 기간이나 요일에 맞지 않습니다"),
    /** 이미지 가져오기: 비었거나 형식이 허용 범위 밖. 크기 초과는 {@link #IMAGE_TOO_LARGE}로 따로 알린다. */
    INVALID_IMAGE(HttpStatus.BAD_REQUEST, "E400_026",
            "jpg, png, webp 이미지만 올릴 수 있습니다"),
    /** 이미지 가져오기: 크기가 상한(5MB)을 넘었다. 화면은 넘는 이미지를 줄여 보내므로, 줄이지 못했을 때만 여기 닿는다. */
    IMAGE_TOO_LARGE(HttpStatus.BAD_REQUEST, "E400_043",
            "이미지가 5MB를 넘어요. 크기를 줄여서 다시 올려 주세요"),
    /** 이미지 가져오기: 모델이 일정표로 읽지 못했다. 실패가 아니라 "이건 표가 아니다"는 답이다. */
    NOT_A_SCHEDULE_IMAGE(HttpStatus.BAD_REQUEST, "E400_027",
            "이 이미지에서는 일정표를 찾지 못했어요"),
    /** 이미지 가져오기: 뜻을 모르는 칸이 남았다. 추측해 채우지 않고 사용자에게 묻는다. */
    UNRESOLVED_CELLS_REMAIN(HttpStatus.BAD_REQUEST, "E400_028",
            "아직 해석하지 못한 칸이 있어요. 시간을 알려주시면 마저 만들게요"),
    /** 이미지 가져오기: 어느 행이 본인인지 정해지지 않았다. 서버가 대신 고르지 않는다. */
    SCHEDULE_IMPORT_ROW_REQUIRED(HttpStatus.BAD_REQUEST, "E400_029",
            "표에서 어느 줄이 본인인지 골라주세요"),

    ROUTINE_EXCEPTION_MOVED_INVALID(HttpStatus.BAD_REQUEST, "E400_025",
            "옮기려면 옮길 날짜가 필요하고, 옮길 시각은 둘 다 있거나 둘 다 없어야 합니다"),
    TOPIC_CHANGE_INVALID(HttpStatus.BAD_REQUEST, "E400_030", "적용할 수 없는 학습 구조 변경입니다"),
    ASSIGNMENT_DUE_INVALID(HttpStatus.BAD_REQUEST, "E400_031", "마감 입력이 올바르지 않습니다"),
    PLAN_ITEM_DETAIL_UNAVAILABLE(HttpStatus.BAD_REQUEST, "E400_032", "이 항목에는 자세한 안내를 만들 근거가 없습니다"),
    PLAN_SCOPE_TOO_LARGE(HttpStatus.BAD_REQUEST, "E400_034",
            "한 번에 계획할 범위가 너무 커서 꼭 필요한 사실만으로도 입력 한도를 넘어요. 기간이나 프로젝트 범위를 좁혀 주세요"),
    MATERIAL_WEEK_INVALID(HttpStatus.BAD_REQUEST, "E400_035", "자료를 놓을 주차가 올바르지 않아요"),
    TEXTBOOK_VERSION_REQUIRED(HttpStatus.BAD_REQUEST, "E400_036",
            "교재를 고칠 때는 화면이 본 교재 판(expectedTextbookVersion)을 함께 보내야 해요. 화면을 새로고침해 주세요"),
    TEXTBOOK_LINK_INVALID(HttpStatus.BAD_REQUEST, "E400_037", "받을 수 없는 링크예요(http/https 공개 주소만)"),
    PHOTO_NEEDS_COURSE(HttpStatus.BAD_REQUEST, "E400_038", "교재 사진은 과목 대화에서 올릴 수 있어요"),
    PHOTO_INVALID(HttpStatus.BAD_REQUEST, "E400_039", "JPG·PNG·WebP 사진을 8MB까지 올릴 수 있어요"),
    PHOTO_IDS_INVALID(HttpStatus.BAD_REQUEST, "E400_040", "이 대화에 올린 사진만 4장까지 붙일 수 있어요"),
    PHOTO_TOPIC_INVALID(HttpStatus.BAD_REQUEST, "E400_041", "이 과목의 단원만 고를 수 있어요"),
    NOT_CONSULT_PHOTO(HttpStatus.BAD_REQUEST, "E400_042", "상담에서 올린 사진이 아니에요"),
    PLAN_REQUESTED_MATERIAL_INVALID(HttpStatus.BAD_REQUEST, "E400_033",
            "지정한 자료를 이 계획에 쓸 수 없습니다(삭제됐거나 선택한 프로젝트에 연결돼 있지 않습니다)"),

    // ===== 401 Unauthorized =====
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "E401_001", "인증이 필요합니다"),
    INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "E401_002", "이메일 또는 비밀번호가 올바르지 않습니다"),
    EXPIRED_TOKEN(HttpStatus.UNAUTHORIZED, "E401_003", "토큰이 만료되었습니다"),
    INVALID_TOKEN(HttpStatus.UNAUTHORIZED, "E401_004", "유효하지 않은 토큰입니다"),

    // ===== 403 Forbidden =====
    FORBIDDEN(HttpStatus.FORBIDDEN, "E403_001", "접근 권한이 없습니다"),
    NOT_RESOURCE_OWNER(HttpStatus.FORBIDDEN, "E403_002", "리소스 소유자만 접근할 수 있습니다"),

    // ===== 404 Not Found =====
    ENTITY_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_001", "요청한 리소스를 찾을 수 없습니다"),
    USER_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_002", "사용자를 찾을 수 없습니다"),
    DIARY_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_003", "일기를 찾을 수 없습니다"),
    DIARY_REVISION_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_004", "일기 수정 이력을 찾을 수 없습니다"),
    EXECUTION_ITEM_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_007", "실행 조각을 찾을 수 없습니다"),
    AI_PROPOSAL_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_009", "AI 제안을 찾을 수 없습니다"),
    PLAN_VERSION_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_018", "계획을 찾을 수 없습니다"),
    CONTEXT_SUGGESTION_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_010", "컨텍스트 변경 후보를 찾을 수 없습니다"),
    COURSE_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_011", "과목을 찾을 수 없습니다"),
    COURSE_MATERIAL_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_012", "학습 자료를 찾을 수 없습니다"),
    MATERIAL_ANALYSIS_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_013", "자료 분석 결과를 찾을 수 없습니다"),
    COURSE_TOPIC_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_014", "학습 항목을 찾을 수 없습니다"),
    STUDY_RECOMMENDATION_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_015", "학습 추천을 찾을 수 없습니다"),
    LEARNING_CONVERSATION_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_016", "학습 상담을 찾을 수 없습니다"),
    MATERIAL_NOT_LINKED_TO_COURSE(HttpStatus.NOT_FOUND, "E404_017", "이 프로젝트에 연결되지 않은 자료입니다"),
    ROUTINE_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_019", "반복 일정을 찾을 수 없습니다"),
    ROUTINE_EXCEPTION_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_020", "반복 일정의 예외를 찾을 수 없습니다"),
    COMMITMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_021", "약속을 찾을 수 없습니다"),
    SCHEDULE_SUGGESTION_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_022", "일정 후보를 찾을 수 없습니다"),
    CHANGE_BUNDLE_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_034", "변경 묶음을 찾을 수 없습니다"),
    /** 기억 변경 이력(user_context_changes)의 한 줄. 남의 것이거나 없는 번호. */
    CONTEXT_CHANGE_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_035", "바뀐 기억 기록을 찾을 수 없습니다"),
    /*
     * 메타데이터는 ACTIVE인데 디스크에 원본이 없는 상태. 업로드/삭제 규칙상 정상적으로는
     * 생기지 않지만(고아 파일은 반대 방향으로만 남는다), 파일을 직접 열어 주는 경로가
     * 생겼으므로 이 어긋남을 500이 아니라 이 코드로 말한다.
     */
    MATERIAL_FILE_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_023", "자료의 원본 파일을 찾을 수 없습니다"),
    TOPIC_CHANGE_PROPOSAL_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_024", "자료 정리 변경안을 찾을 수 없습니다"),
    ASSIGNMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_025", "과제를 찾을 수 없습니다"),
    MATERIAL_ANALYSIS_JOB_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_026", "분석 작업을 찾을 수 없습니다"),
    MATERIAL_SECTION_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_027", "자료 구간을 찾을 수 없습니다"),
    ZIP_IMPORT_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_028", "압축 파일 가져오기를 찾을 수 없습니다"),
    ZIP_IMPORT_ENTRY_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_029", "가져오기 항목을 찾을 수 없습니다"),
    CONTEXT_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_030", "기억한 내용을 찾을 수 없습니다"),
    MATERIAL_ANALYSIS_BATCH_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_031", "분석 묶음을 찾을 수 없습니다"),
    PROJECT_TIDY_PROPOSAL_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_032", "프로젝트 정리안을 찾을 수 없습니다"),
    TEXTBOOK_LOOKUP_NOT_FOUND(HttpStatus.NOT_FOUND, "E404_033", "교재 조회 결과를 찾을 수 없어요"),

    // ===== 409 Conflict =====
    DUPLICATE_RESOURCE(HttpStatus.CONFLICT, "E409_001", "이미 존재하는 리소스입니다"),
    EMAIL_ALREADY_EXISTS(HttpStatus.CONFLICT, "E409_002", "이미 사용 중인 이메일입니다"),
    INVALID_STATUS_TRANSITION(HttpStatus.CONFLICT, "E409_003", "현재 상태에서는 수행할 수 없는 작업입니다"),
    VERSION_CONFLICT(HttpStatus.CONFLICT, "E409_004", "다른 곳에서 먼저 변경되었습니다"),
    AI_PROPOSAL_ALREADY_RESPONDED(HttpStatus.CONFLICT, "E409_005", "이미 처리된 제안입니다"),
    AI_CONVERSATION_BUSY(HttpStatus.CONFLICT, "E409_006", "다른 상담 요청이 진행 중입니다"),
    CONTEXT_SUGGESTION_ALREADY_RESOLVED(HttpStatus.CONFLICT, "E409_007", "이미 처리된 컨텍스트 변경 후보입니다"),
    MATERIAL_ALREADY_LINKED_TO_COURSE(HttpStatus.CONFLICT, "E409_009", "이미 이 프로젝트에 연결된 자료입니다"),
    CONTEXT_APPLY_CONFLICT(HttpStatus.CONFLICT, "E409_008", "컨텍스트 상태가 그 사이 바뀌어 적용할 수 없습니다"),
    // 자료 연결과 반복 일정이 같은 코드를 쓴다 — 상황이 같기 때문이다(보관된 프로젝트에
    // 새로 무언가를 붙이려는 시도). 문구는 그래서 자료에 한정하지 않는다.
    COURSE_ARCHIVED(HttpStatus.CONFLICT, "E409_010",
            "보관된 프로젝트에는 새로 연결하거나 연결을 바꿀 수 없습니다"),
    ROUTINE_EXCEPTIONS_CONFLICT(HttpStatus.CONFLICT, "E409_011",
            "이 변경은 기존 예외를 무효로 만듭니다. 예외를 먼저 정리해 주세요"),
    ROUTINE_EXCEPTION_DATE_TAKEN(HttpStatus.CONFLICT, "E409_012", "그 날짜에는 이미 예외가 있습니다"),
    SCHEDULE_SUGGESTION_ALREADY_RESOLVED(HttpStatus.CONFLICT, "E409_013", "이미 처리된 일정 후보입니다"),
    DERIVED_COMMITMENT_ALREADY_EXISTS(HttpStatus.CONFLICT, "E409_014",
            "그 근무에는 같은 이동 블록이 이미 있습니다"),
    DERIVED_COMMITMENT_ORIGIN_CHANGED(HttpStatus.CONFLICT, "E409_015",
            "기준이 된 근무가 그 사이 바뀌었습니다. 후보를 다시 만들어 주세요"),
    PLAN_CONFIRM_SCHEDULE_CONFLICT(HttpStatus.CONFLICT, "E409_016",
            "미리보기 이후 일정이 바뀌어 겹치는 항목이 있습니다. 미리보기를 다시 계산해 주세요"),
    TOPIC_TREE_CONFLICT(HttpStatus.CONFLICT, "E409_017",
            "이 변경안을 만든 뒤 학습 구조가 바뀌었습니다. 자료를 다시 분석하면 새 변경안이 만들어집니다"),
    TOPIC_CHANGE_PROPOSAL_RESOLVED(HttpStatus.CONFLICT, "E409_018", "이미 처리된 변경안입니다"),
    PLAN_REDRAFT_CONTEXT_MISSING(HttpStatus.CONFLICT, "E409_019",
            "이 초안은 예전 방식으로 만들어져 같은 조건으로 다시 만들 수 없습니다. 새로 만들어 주세요"),
    PLAN_DRAFT_ALREADY_RESOLVED(HttpStatus.CONFLICT, "E409_020", "이미 확정했거나 다른 초안으로 바뀐 계획입니다"),
    PLAN_REVIEW_STATE_STALE(HttpStatus.CONFLICT, "E409_022", "검토 상태가 다른 곳에서 먼저 저장됐어요. 최신 상태를 다시 불러옵니다."),
    PLAN_DRAFT_IN_PROGRESS(HttpStatus.CONFLICT, "E409_021", "같은 요청으로 초안을 만드는 중입니다"),
    MATERIAL_ALREADY_EXTRACTED(HttpStatus.CONFLICT, "E409_023", "이미 본문을 읽은 자료입니다"),
    ZIP_IMPORT_NOT_READY(HttpStatus.CONFLICT, "E409_024", "지금은 가져올 수 있는 상태가 아닙니다"),
    ZIP_IMPORT_ENTRY_NOT_RETRYABLE(HttpStatus.CONFLICT, "E409_025", "다시 시도할 수 있는 항목이 아닙니다"),
    CONTEXT_ALREADY_CHANGED(HttpStatus.CONFLICT, "E409_027", "이미 고쳤거나 지운 내용이에요. 최신 목록을 다시 불러옵니다."),
    /** 이미 적용·폐기·대체된 정리안. 화면은 최신 상태를 다시 읽는다. */
    PROJECT_TIDY_PROPOSAL_RESOLVED(HttpStatus.CONFLICT, "E409_028", "이미 처리된 정리안입니다"),
    /** 검토한 판과 서버의 판이 다르다. 사용자 편집은 보존하고 최신 정리안을 다시 읽게 한다. */
    PROJECT_TIDY_REVISION_STALE(HttpStatus.CONFLICT, "E409_029",
            "정리안이 그 사이 바뀌었어요. 최신 내용을 다시 불러옵니다"),
    /** 선택한 변경이 서로 딸린 변경을 빼놓았다. 무엇을 함께 빼야 하는지 메시지에 싣는다. */
    PROJECT_TIDY_SELECTION_INCOMPLETE(HttpStatus.CONFLICT, "E409_030",
            "함께 처리해야 하는 변경이 빠져 있어요"),
    /** 검토하는 동안 근거 자료가 바뀌었다(삭제·연결 해제·재분석). 적용하지 않는다. */
    PROJECT_TIDY_EVIDENCE_CHANGED(HttpStatus.CONFLICT, "E409_031",
            "근거 자료가 그 사이 바뀌어 이 정리안을 적용할 수 없어요"),
    /** 이 프로젝트의 정리안을 이미 만드는 중이다. */
    PROJECT_TIDY_IN_PROGRESS(HttpStatus.CONFLICT, "E409_032", "이 프로젝트의 정리안을 만드는 중입니다"),
    /** 정리에 쓸 분석 완료 자료가 하나도 없다. */
    PROJECT_TIDY_NO_MATERIALS(HttpStatus.CONFLICT, "E409_033",
            "정리에 쓸 수 있는 분석 완료 자료가 없어요"),
    /**
     * 이전 판에서 옮겨 온 편집 중 확인하지 않은 것이 남았다.
     *
     * <p>확인하지 않은 "제외"는 새 판의 작업을 조용히 가린다. 무엇을 확인해야 하는지
     * 이름으로 싣는다.
     */
    PROJECT_TIDY_CARRIED_EDIT_UNCONFIRMED(HttpStatus.CONFLICT, "E409_034",
            "이전 판에서 옮겨 온 편집을 먼저 확인해 주세요"),
    /**
     * 같은 입력으로 다시 할 수 없다. 실패한 정리가 없거나, 요청 뒤 입력이 바뀌어 멈춘 실패다.
     * 화면은 [새로 정리]를 안내한다.
     */
    PROJECT_TIDY_RETRY_NOT_AVAILABLE(HttpStatus.CONFLICT, "E409_035",
            "같은 입력으로 다시 할 수 없어요. 새로 정리해 주세요"),
    MATERIAL_WEEK_SUGGESTION_CHANGED(HttpStatus.CONFLICT, "E409_036",
            "그 사이 주차 추천이 바뀌었어요. 목록을 다시 보고 확인해 주세요"),
    TEXTBOOK_INFO_CHANGED(HttpStatus.CONFLICT, "E409_037",
            "그 사이 교재 정보가 바뀌었어요. 지금 값을 다시 보고 골라 주세요"),
    TEXTBOOK_CANDIDATE_CHANGED(HttpStatus.CONFLICT, "E409_038",
            "자료에서 찾은 교재 정보가 그 사이 바뀌었어요. 다시 확인해 주세요"),
    STRUCTURE_OPEN_PROPOSAL_EXISTS(HttpStatus.CONFLICT, "E409_039",
            "검토 중인 정리안이 있어요. 그 안을 적용하거나 버린 뒤 다시 요청해 주세요"),
    TEXTBOOK_VERSION_CHANGED(HttpStatus.CONFLICT, "E409_040",
            "그 사이 교재 정보가 바뀌었어요. 지금 교재를 다시 확인한 뒤 골라 주세요"),
    TEXTBOOK_TOC_CHANGED(HttpStatus.CONFLICT, "E409_041",
            "이 정리안을 만든 뒤 교재나 목차 근거가 바뀌었어요. 목차에서 온 변경은 빼고 적용하거나, 지금 교재로 다시 정리해 주세요"),
    TEXTBOOK_WEB_DISABLED(HttpStatus.CONFLICT, "E409_043",
            "이 프로젝트는 교재 웹 검색을 꺼 두었어요. 켠 뒤 링크로 찾아 주세요"),
    TEXTBOOK_CANDIDATE_NOT_ALLOWED(HttpStatus.CONFLICT, "E409_042",
            "이 조회의 후보가 아니거나 이미 지난 조회예요. 교재 구역을 새로고침해 주세요"),
    ZIP_IMPORT_ARCHIVE_EXPIRED(HttpStatus.CONFLICT, "E409_026",
            "보관 기한이 지나 원본 압축 파일이 없습니다. 파일을 다시 올려주세요"),
    PHOTO_UPLOAD_IN_PROGRESS(HttpStatus.CONFLICT, "E409_044", "이 사진을 아직 읽고 있어요. 잠시 뒤 결과를 다시 확인해 주세요"),
    PHOTO_CONVERSATION_CHANGED(HttpStatus.CONFLICT, "E409_045", "대화나 과목이 바뀌어 사진을 저장하지 않았어요"),
    PHOTO_NOT_REEXTRACTABLE(HttpStatus.CONFLICT, "E409_046", "상담 사진은 다시 읽을 수 없어요. 사진을 새로 올려 주세요"),
    CHANGE_BUNDLE_ALREADY_RESOLVED(HttpStatus.CONFLICT, "E409_047", "이미 적용했거나 닫은 변경 묶음입니다"),
    CHANGE_BUNDLE_REVISION_CHANGED(HttpStatus.CONFLICT, "E409_048", "변경 묶음이 그사이 바뀌었어요. 최신 내용을 다시 확인해 주세요"),
    CHANGE_BUNDLE_STALE(HttpStatus.CONFLICT, "E409_049", "검토한 뒤 일정이나 항목이 바뀌었어요. 다시 검토해 주세요"),
    CHANGE_BUNDLE_IDEMPOTENCY_REUSED(HttpStatus.CONFLICT, "E409_050", "같은 요청 키로 다른 적용 내용이 왔습니다"),
    CHANGE_BUNDLE_DEPENDENCY(HttpStatus.CONFLICT, "E409_051", "기대는 항목을 함께 고르지 않았어요"),
    CHANGE_BUNDLE_ITEM_NOT_APPLICABLE(HttpStatus.CONFLICT, "E409_052", "적용할 수 없는 항목이 선택되어 있어요"),
    PLAN_SCENARIO_CHANGED(HttpStatus.CONFLICT, "E409_053", "이 계획이 기대는 변경이 바뀌었어요. 계획을 다시 만들어 주세요"),
    /** 자료 분석 적용·버리기: 잠그고 다시 보니 이미 DRAFT가 아니다(동시 요청·다른 탭에서 먼저 처리). */
    MATERIAL_ANALYSIS_ALREADY_RESOLVED(HttpStatus.CONFLICT, "E409_054", "이미 적용했거나 버린 분석 결과입니다"),
    /** 「이전 초안으로」: 지금 초안이 그 초안을 대체한 것이 아니거나, 어느 한쪽이 이미 확정·폐기·만료됐다. */
    PLAN_DRAFT_REINSTATE_UNAVAILABLE(HttpStatus.CONFLICT, "E409_055",
            "이전 초안으로 되돌릴 수 없어요. 이미 확정했거나 다른 초안으로 바뀌었어요"),
    /**
     * 기억 되살리기(22번 §7): 이미 되돌렸거나, 그 기억이 그 뒤에 또 바뀌었거나(마지막 변경만 되돌린다), 되살리면 같은 기억이 둘이 되거나
     * "다시 기억하지 않기"에 막힌 내용이다. details.reason에 이유 코드.
     */
    CONTEXT_RESTORE_UNAVAILABLE(HttpStatus.CONFLICT, "E409_056",
            "이 기억은 되돌릴 수 없어요. 그 뒤에 또 바뀌었거나, 이미 되돌렸거나, 같은 내용이 이미 있어요"),

    // ===== 410 Gone =====
    MATERIAL_ORIGINAL_REMOVED(HttpStatus.GONE, "E410_001", "원본 사진은 지워졌어요(읽은 글은 남아 있어요)"),

    // ===== 429 Too Many Requests =====
    AI_QUOTA_EXCEEDED(HttpStatus.TOO_MANY_REQUESTS, "E429_001",
            "AI 사용 한도 또는 결제 상태를 확인한 뒤 다시 시도해 주세요"),
    AI_USAGE_LIMIT_EXCEEDED(HttpStatus.TOO_MANY_REQUESTS, "E429_002",
            "오늘의 AI 상담 호출 한도를 모두 사용했습니다"),
    PHOTO_DAILY_LIMIT(HttpStatus.TOO_MANY_REQUESTS, "E429_003", "오늘 읽을 수 있는 사진 수를 모두 썼어요. 내일 다시 올려 주세요"),

    // ===== 500 Internal Server Error =====
    INTERNAL_SERVER_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "E500_001", "서버 내부 오류가 발생했습니다"),

    // ===== 503 Service Unavailable =====
    AI_NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "E503_001", "AI가 설정되지 않았습니다"),
    AI_GENERATION_FAILED(HttpStatus.SERVICE_UNAVAILABLE, "E503_002", "AI 제안 생성에 실패했습니다"),
    PLAN_MATERIAL_SELECTION_FAILED(HttpStatus.SERVICE_UNAVAILABLE, "E503_003",
            "계획에 쓸 자료를 고르지 못했습니다. 잠시 뒤 다시 시도해 주세요"),
    PLAN_MATERIAL_SELECTION_INVALID(HttpStatus.SERVICE_UNAVAILABLE, "E503_004",
            "자료 선택 응답을 읽지 못했습니다. 다시 시도해 주세요"),
    PLAN_DRAFT_NO_ITEMS(HttpStatus.SERVICE_UNAVAILABLE, "E503_005",
            "이번 조건으로 제안할 학습 항목을 만들지 못했습니다. 지시를 바꾸거나 과제 작업도 넣어 달라고 요청해 보세요");

    /** HTTP 상태 코드 */
    private final HttpStatus status;

    /** 에러 코드 (클라이언트 식별용) */
    private final String code;

    /** 에러 메시지 */
    private final String message;
}

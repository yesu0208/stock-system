import { useState, useRef, useEffect } from "react";
import ModalV2 from "../../components/ModalV2";
import { changePassword } from "../../api/userProfile";
import { refreshAccessToken } from "../../api/auth";
import { useMsg } from "../context/MsgContext";
import { FiEye, FiEyeOff, FiCheck, FiX } from "react-icons/fi";
import "./PasswordModifyModal.css";
import { PASSWORD_MAX_LENGTH, isPasswordLengthOk, sanitizePassword } from "../../utils/passwordRule";

interface Props {
    open: boolean;
    onClose: () => void;
}

type SubmitState = "idle" | "loading" | "success" | "failure";

function PwRuleItem({ ok, children }: { ok: boolean; children: React.ReactNode }) {
    return (
        <li className="pwm-rule" data-state={ok ? "ok" : "fail"}>
            <span className="pwm-rule__icon" aria-hidden="true">
                {ok ? <FiCheck size={13} /> : <FiX size={13} />}
            </span>
            <span>{children}</span>
        </li>
    );
}

export default function PasswordModifyModal({ open, onClose }: Props) {
    const { success } = useMsg();

    const [currentPassword, setCurrentPassword] = useState("");
    const [newPassword, setNewPassword] = useState("");
    const [newPasswordConfirm, setNewPasswordConfirm] = useState("");

    const [showCurrentPw, setShowCurrentPw] = useState(false);
    const [showNewPw, setShowNewPw] = useState(false);
    const [showNewPwConfirm, setShowNewPwConfirm] = useState(false);

    const [currentPwInvalid, setCurrentPwInvalid] = useState(false);
    const [newPwInvalid, setNewPwInvalid] = useState(false);
    const [newPwConfirmInvalid, setNewPwConfirmInvalid] = useState(false);

    const [errorMsg, setErrorMsg] = useState("");
    const [state, setState] = useState<SubmitState>("idle");
    const [shakeKey, setShakeKey] = useState(0);

    const errorInnerRef = useRef<HTMLParagraphElement>(null);
    const [errorHeight, setErrorHeight] = useState(0);

    useEffect(() => {
        if (errorMsg && errorInnerRef.current) {
            setErrorHeight(errorInnerRef.current.scrollHeight);
        } else {
            setErrorHeight(0);
        }
    }, [errorMsg]);

    const pwLengthOk = isPasswordLengthOk(newPassword);
    const pwLowerOk = /[a-z]/.test(newPassword);
    const pwNumberOk = /[0-9]/.test(newPassword);
    const pwSpecialOk = /[!@#$%^&*]/.test(newPassword);
    const pwConfirmMatchOk = newPasswordConfirm.length > 0 && newPassword === newPasswordConfirm;

    const resetAndClose = () => {
        setCurrentPassword("");
        setNewPassword("");
        setNewPasswordConfirm("");
        setShowCurrentPw(false);
        setShowNewPw(false);
        setShowNewPwConfirm(false);
        setCurrentPwInvalid(false);
        setNewPwInvalid(false);
        setNewPwConfirmInvalid(false);
        setErrorMsg("");
        setState("idle");
        onClose();
    };

    const handleSubmit = async (e: React.FormEvent) => {
        e.preventDefault();
        if (state !== "idle") return;

        const isCurrentEmpty = !currentPassword.trim();
        setCurrentPwInvalid(isCurrentEmpty);

        if (isCurrentEmpty) {
            setErrorMsg("현재 비밀번호를 입력해주세요.");
            return;
        }

        if (!pwLengthOk || !pwLowerOk || !pwNumberOk || !pwSpecialOk) {
            setNewPwInvalid(true);
            setErrorMsg("새 비밀번호 조건을 확인해주세요.");
            return;
        }

        if (!pwConfirmMatchOk) {
            setNewPwConfirmInvalid(true);
            setErrorMsg("새 비밀번호가 일치하지 않습니다.");
            return;
        }

        setErrorMsg("");
        setState("loading");

        const MIN_LOADING_MS = 1000;

        try {
            await Promise.all([
                changePassword({ currentPassword, newPassword }),
                new Promise((resolve) => setTimeout(resolve, MIN_LOADING_MS)),
            ]);

            // 서버가 이전 토큰(다른 기기 포함)을 모두 폐기하고 이 브라우저에만 새 리프레시 쿠키를 줬으므로
            // 새 액세스 토큰을 받아 로그인 상태 유지 (실패하면 다음 요청 때 재로그인 안내)
            try {
                await refreshAccessToken();
            } catch (refreshError) {
                console.warn("비밀번호 변경 후 토큰 재발급 실패:", refreshError);
            }

            setState("success");
            success("비밀번호가 변경되었습니다.");
            window.setTimeout(resetAndClose, 1500);
        } catch (e: any) {
            await new Promise((resolve) => setTimeout(resolve, MIN_LOADING_MS));

            setState("failure");
            setShakeKey((prev) => prev + 1);
            setCurrentPwInvalid(true);
            setErrorMsg(e.response?.data?.message ?? "현재 비밀번호가 일치하지 않습니다.");
            window.setTimeout(() => setState("idle"), 1200);
        }
    };

    return (
        <ModalV2 open={open} title="비밀번호 변경" onClose={resetAndClose}>
            <form className="pwm" onSubmit={handleSubmit}>
                <div className="pwm-field">
                    <label htmlFor="pwm-current">현재 비밀번호</label>
                    <div className="pwm-field__input-wrap">
                        <input
                            id="pwm-current"
                            maxLength={PASSWORD_MAX_LENGTH}
                            type={showCurrentPw ? "text" : "password"}
                            value={currentPassword}
                            onChange={(e) => {
                                setCurrentPassword(e.target.value);
                                if (currentPwInvalid) setCurrentPwInvalid(false);
                            }}
                            placeholder="현재 비밀번호를 입력하세요"
                            autoComplete="current-password"
                            disabled={state !== "idle"}
                            className={currentPwInvalid ? "is-invalid" : ""}
                        />
                        <button
                            type="button"
                            className="pwm-field__toggle-pw"
                            onClick={() => setShowCurrentPw((prev) => !prev)}
                            disabled={state !== "idle"}
                            tabIndex={-1}
                        >
                            {showCurrentPw ? <FiEyeOff size={15} /> : <FiEye size={15} />}
                        </button>
                    </div>
                </div>

                <div className="pwm-field">
                    <label htmlFor="pwm-new">새 비밀번호</label>
                    <div className="pwm-field__input-wrap">
                        <input
                            id="pwm-new"
                            maxLength={PASSWORD_MAX_LENGTH}
                            type={showNewPw ? "text" : "password"}
                            value={newPassword}
                            onChange={(e) => {
                                setNewPassword(sanitizePassword(e.target.value));
                                if (newPwInvalid) setNewPwInvalid(false);
                            }}
                            placeholder="새 비밀번호를 입력하세요"
                            autoComplete="new-password"
                            disabled={state !== "idle"}
                            className={newPwInvalid ? "is-invalid" : ""}
                        />
                        <button
                            type="button"
                            className="pwm-field__toggle-pw"
                            onClick={() => setShowNewPw((prev) => !prev)}
                            disabled={state !== "idle"}
                            tabIndex={-1}
                        >
                            {showNewPw ? <FiEyeOff size={15} /> : <FiEye size={15} />}
                        </button>
                    </div>
                </div>

                <div className="pwm-field">
                    <label htmlFor="pwm-new-confirm">새 비밀번호 확인</label>
                    <div className="pwm-field__input-wrap">
                        <input
                            id="pwm-new-confirm"
                            maxLength={PASSWORD_MAX_LENGTH}
                            type={showNewPwConfirm ? "text" : "password"}
                            value={newPasswordConfirm}
                            onChange={(e) => {
                                setNewPasswordConfirm(sanitizePassword(e.target.value));
                                if (newPwConfirmInvalid) setNewPwConfirmInvalid(false);
                            }}
                            placeholder="새 비밀번호를 다시 입력하세요"
                            autoComplete="new-password"
                            disabled={state !== "idle"}
                            className={newPwConfirmInvalid ? "is-invalid" : ""}
                        />
                        <button
                            type="button"
                            className="pwm-field__toggle-pw"
                            onClick={() => setShowNewPwConfirm((prev) => !prev)}
                            disabled={state !== "idle"}
                            tabIndex={-1}
                        >
                            {showNewPwConfirm ? <FiEyeOff size={15} /> : <FiEye size={15} />}
                        </button>
                    </div>
                </div>

                <ul className="pwm-rules">
                    <PwRuleItem ok={pwLengthOk}>8~20자</PwRuleItem>
                    <PwRuleItem ok={pwLowerOk}>영어 소문자 포함</PwRuleItem>
                    <PwRuleItem ok={pwNumberOk}>숫자 포함</PwRuleItem>
                    <PwRuleItem ok={pwSpecialOk}>특수문자 포함 (!@#$%^&*)</PwRuleItem>
                    <PwRuleItem ok={pwConfirmMatchOk}>새 비밀번호와 일치</PwRuleItem>
                </ul>

                <div className="pwm-error-wrap" style={{ height: errorHeight }}>
                    <p className="pwm-error" ref={errorInnerRef}>{errorMsg}</p>
                </div>

                <div
                    className="pwm-submit-area"
                    key={shakeKey}
                    data-shake={state === "failure" ? "true" : undefined}
                >
                    <button
                        type="submit"
                        className="pwm-submit"
                        data-state={state}
                        disabled={state !== "idle"}
                    >
                        <span className="pwm-submit__label">변경하기</span>

                        <span className="pwm-submit__spinner" aria-hidden="true">
                            <svg viewBox="0 0 44 44">
                                <circle className="pwm-submit__spinner-track" cx="22" cy="22" r="18" />
                                <circle className="pwm-submit__spinner-arc" cx="22" cy="22" r="18" />
                            </svg>
                        </span>

                        <span className="pwm-submit__check" aria-hidden="true">
                            <svg viewBox="0 0 44 44">
                                <path className="pwm-submit__check-mark" d="M13 22.5L19 28.5L31 15.5" />
                            </svg>
                        </span>

                        <span className="pwm-submit__cross" aria-hidden="true">
                            <svg viewBox="0 0 44 44">
                                <path className="pwm-submit__cross-line pwm-submit__cross-line--1" d="M15 15L29 29" />
                                <path className="pwm-submit__cross-line pwm-submit__cross-line--2" d="M29 15L15 29" />
                            </svg>
                        </span>
                    </button>

                    <p className="pwm-status" data-state={state}>
                        {state === "loading" ? "변경 처리 중"
                            : state === "success" ? "변경 완료"
                                : state === "failure" ? "변경 실패"
                                    : ""}
                    </p>
                </div>
            </form>
        </ModalV2>
    );
}

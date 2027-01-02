import { useEffect, useRef, useState } from "react";
import type { FormEvent } from "react";
import ModalV2 from "../../components/ModalV2";
import { getStepUpMethod, issueStepUp, type StepUpMethod } from "../../api/stepUp";
import { setStepUpPrompter, StepUpCancelledError, type StepUpIssued } from "../../api/stepUpToken";
import { ErrorSlot } from "./TotpModal";
import "./TotpModal.css";

interface Waiter {
    resolve: (issued: StepUpIssued) => void;
    reject: (reason: unknown) => void;
}

// 문구는 서버가 정함 (줄바꿈 포함), 서버 문구가 없을 때만 기본 문구
function errorMessage(err: unknown, fallback: string): string {
    const message = (err as { response?: { data?: { message?: string } } })?.response?.data?.message;
    return message ?? fallback;
}

/**
 * 본인 확인 창: 위험한 작업(관리자 변경, 계좌 초기화, 2단계 인증 등록)에 서버가 428 을 주면 뜸
 *  - 2단계 인증 사용자는 OTP 번호, 아니면 비밀번호
 *  - 확인하면 원래 요청이 자동으로 다시 나가고, 취소하면 원래 요청은 실패로 끝남
 *  - 로그인한 동안 한 번만 둠 (App)
 */
export default function StepUpModal() {
    const [open, setOpen] = useState(false);
    const [method, setMethod] = useState<StepUpMethod>("PASSWORD");
    const [value, setValue] = useState("");
    const [busy, setBusy] = useState(false);
    const [errorMsg, setErrorMsg] = useState("");
    const waiterRef = useRef<Waiter | null>(null);

    useEffect(() => {
        setStepUpPrompter(async () => {
            const nextMethod = await getStepUpMethod();
            return new Promise<StepUpIssued>((resolve, reject) => {
                waiterRef.current = { resolve, reject };
                setMethod(nextMethod);
                setValue("");
                setErrorMsg("");
                setOpen(true);
            });
        });
        return () => {
            setStepUpPrompter(null);
            waiterRef.current?.reject(new StepUpCancelledError());
            waiterRef.current = null;
        };
    }, []);

    const handleCancel = () => {
        if (busy) return;
        setOpen(false);
        waiterRef.current?.reject(new StepUpCancelledError());
        waiterRef.current = null;
    };

    const handleSubmit = async (e: FormEvent) => {
        e.preventDefault();
        if (busy || !waiterRef.current) return;
        const isOtp = method === "OTP";
        if (isOtp && !/^\d{6}$/.test(value)) {
            setErrorMsg("OTP 앱의 6자리 번호를 입력해 주세요.");
            return;
        }
        if (!isOtp && !value) {
            setErrorMsg("비밀번호를 입력해 주세요.");
            return;
        }
        setBusy(true);
        setErrorMsg("");
        try {
            const issued = await issueStepUp(isOtp ? { code: value } : { password: value });
            setOpen(false);
            waiterRef.current?.resolve(issued);
            waiterRef.current = null;
        } catch (err) {
            setValue("");
            setErrorMsg(errorMessage(err, isOtp ? "인증 번호가 맞지 않습니다." : "비밀번호가 맞지 않습니다."));
        } finally {
            setBusy(false);
        }
    };

    const isOtp = method === "OTP";

    return (
        <ModalV2 open={open} title="본인 확인" onClose={handleCancel} extraClass="totp-modal">
            <form className="totp" onSubmit={handleSubmit}>
                <p className="totp__desc totp__desc--center">
                    중요한 작업이라 본인 확인이 필요합니다.<br />
                    {isOtp ? "휴대폰 OTP 앱의 6자리 번호를 입력해 주세요." : "비밀번호를 입력해 주세요."}
                </p>
                {isOtp ? (
                    <input
                        className="totp__input"
                        value={value}
                        onChange={(e) => setValue(e.target.value.replace(/\D/g, "").slice(0, 6))}
                        placeholder="6자리 번호"
                        inputMode="numeric"
                        autoComplete="one-time-code"
                        autoFocus
                        disabled={busy}
                    />
                ) : (
                    <input
                        className="totp__input"
                        type="password"
                        value={value}
                        onChange={(e) => setValue(e.target.value)}
                        placeholder="비밀번호"
                        maxLength={20}
                        autoComplete="current-password"
                        autoFocus
                        disabled={busy}
                    />
                )}
                <ErrorSlot message={errorMsg} />
                <div className="totp__actions">
                    <button type="button" className="totp__secondary" onClick={handleCancel} disabled={busy}>
                        취소
                    </button>
                    <button type="submit" className="totp__primary" disabled={busy}>
                        확인
                    </button>
                </div>
            </form>
        </ModalV2>
    );
}

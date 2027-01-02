import { useEffect, useState } from "react";
import qrcode from "qrcode-generator";
import ModalV2 from "../../components/ModalV2";
import { useMsg } from "../context/MsgContext";
import {
    disableTotp,
    enableTotp,
    getTotpStatus,
    regenerateRecoveryCodes,
    setupTotp,
    type TotpSetup,
    type TotpStatus,
} from "../../api/totp";
import "./TotpModal.css";

interface Props {
    open: boolean;
    onClose: () => void;
    onChanged?: () => void;
}

type View = "loading" | "off" | "scan" | "codes" | "on";

// 키를 4글자씩 끊어 보여 줌 (손으로 입력할 때 읽기 쉽게)
function groupSecret(secret: string): string {
    return secret.replace(/(.{4})/g, "$1 ").trim();
}

// otpauth 주소를 브라우저 안에서 QR 그림으로 (키가 외부 QR 생성 서비스로 나가지 않게)
function qrDataUrl(text: string): string {
    const qr = qrcode(0, "M");
    qr.addData(text);
    qr.make();
    return qr.createDataURL(4, 2);
}

// 문구는 서버가 정함 (줄바꿈 포함), 서버 문구가 없을 때만 기본 문구
function errorMessage(err: unknown, fallback: string): string {
    const message = (err as { response?: { data?: { message?: string } } })?.response?.data?.message;
    return message ?? fallback;
}

// 오류 문구: 나타날 때 창이 부드럽게 늘어나고 사라질 때 줄어듦 (로그인 화면과 같은 방식)
//  사라질 때도 줄어드는 동안 마지막 문구를 그대로 보여 줌
export function ErrorSlot({ message }: { message: string }) {
    const [shown, setShown] = useState(message);
    if (message && message !== shown) {
        setShown(message);
    }

    return (
        <div className="totp__error-wrap" data-visible={message ? "true" : "false"}>
            <div className="totp__error-wrap__inner">
                <p className="totp__error">{message || shown}</p>
            </div>
        </div>
    );
}

async function copyText(text: string): Promise<boolean> {
    try {
        await navigator.clipboard.writeText(text);
        return true;
    } catch {
        return false;
    }
}

function downloadRecoveryCodes(codes: string[]) {
    const body = [
        "모의투자 시스템 2단계 인증 복구 코드",
        "각 코드는 한 번만 쓸 수 있습니다. 휴대폰(OTP 앱)이 없을 때 인증 번호 대신 입력하세요.",
        "",
        ...codes,
        "",
    ].join("\n");
    const url = URL.createObjectURL(new Blob([body], { type: "text/plain;charset=utf-8" }));
    const a = document.createElement("a");
    a.href = url;
    a.download = "stock-system-recovery-codes.txt";
    a.click();
    URL.revokeObjectURL(url);
}

export default function TotpModal({ open, onClose, onChanged }: Props) {
    const { success, error } = useMsg();

    const [view, setView] = useState<View>("loading");
    const [status, setStatus] = useState<TotpStatus | null>(null);
    const [setup, setSetup] = useState<TotpSetup | null>(null);
    const [code, setCode] = useState("");
    const [recoveryCodes, setRecoveryCodes] = useState<string[]>([]);
    const [saved, setSaved] = useState(false);
    const [busy, setBusy] = useState(false);
    const [errorMsg, setErrorMsg] = useState("");

    const loadStatus = async () => {
        setView("loading");
        try {
            const next = await getTotpStatus();
            setStatus(next);
            setView(next.enabled ? "on" : "off");
        } catch (err) {
            setErrorMsg(errorMessage(err, "2단계 인증 상태를 불러오지 못했습니다."));
            setView("off");
        }
    };

    useEffect(() => {
        if (!open) return;
        setSetup(null);
        setCode("");
        setRecoveryCodes([]);
        setSaved(false);
        setErrorMsg("");
        void loadStatus();
    }, [open]);

    // 복구 코드를 보여 주는 중에는 '저장했습니다'를 확인해야 닫힘 (다시 볼 수 없으므로)
    const handleClose = () => {
        if (view === "codes" && !saved) {
            setErrorMsg("복구 코드를 저장했는지 확인한 뒤 닫아 주세요.");
            return;
        }
        onClose();
    };

    const run = async (task: () => Promise<void>) => {
        if (busy) return;
        setBusy(true);
        setErrorMsg("");
        try {
            await task();
        } finally {
            setBusy(false);
        }
    };

    const handleStart = () => run(async () => {
        try {
            setSetup(await setupTotp());
            setCode("");
            setView("scan");
        } catch (err) {
            setErrorMsg(errorMessage(err, "등록을 시작하지 못했습니다."));
        }
    });

    const handleEnable = () => run(async () => {
        if (!/^\d{6}$/.test(code)) {
            setErrorMsg("OTP 앱의 6자리 번호를 입력해 주세요.");
            return;
        }
        try {
            setRecoveryCodes(await enableTotp(code));
            setSaved(false);
            setSetup(null);
            setCode("");
            setView("codes");
            onChanged?.();
        } catch (err) {
            setCode("");
            setErrorMsg(errorMessage(err, "인증 번호가 맞지 않습니다."));
        }
    });

    const handleDisable = () => run(async () => {
        if (!code.trim()) {
            setErrorMsg("인증 번호 또는 복구 코드를 입력해 주세요.");
            return;
        }
        try {
            await disableTotp(code.trim());
            setCode("");
            success("2단계 인증을 껐습니다.");
            onChanged?.();
            await loadStatus();
        } catch (err) {
            setCode("");
            setErrorMsg(errorMessage(err, "인증 번호가 맞지 않습니다."));
        }
    });

    const handleRegenerate = () => run(async () => {
        if (!code.trim()) {
            setErrorMsg("인증 번호 또는 복구 코드를 입력해 주세요.");
            return;
        }
        try {
            setRecoveryCodes(await regenerateRecoveryCodes(code.trim()));
            setSaved(false);
            setCode("");
            setView("codes");
            onChanged?.();
        } catch (err) {
            setCode("");
            setErrorMsg(errorMessage(err, "인증 번호가 맞지 않습니다."));
        }
    });

    const handleCopySecret = async () => {
        if (setup && await copyText(setup.secret)) success("설정 키를 복사했습니다.");
        else error("복사하지 못했습니다. 키를 직접 입력해 주세요.");
    };

    const handleCopyCodes = async () => {
        if (await copyText(recoveryCodes.join("\n"))) success("복구 코드를 복사했습니다.");
        else error("복사하지 못했습니다. 파일로 저장해 주세요.");
    };

    return (
        <ModalV2 open={open} title="2단계 인증" onClose={handleClose} extraClass="totp-modal">
            <div className="totp">
                {view === "loading" && <p className="totp__desc">불러오는 중…</p>}

                {view === "off" && (
                    <>
                        <p className="totp__desc totp__desc--center">
                            로그인과 위험한 작업(계좌 초기화 등) 때 비밀번호에 더해
                            휴대폰 OTP 앱(Google Authenticator 등)의 6자리 번호를 확인합니다.
                        </p>
                        <ErrorSlot message={errorMsg} />
                        <button type="button" className="totp__primary" onClick={handleStart} disabled={busy}>
                            등록 시작
                        </button>
                    </>
                )}

                {view === "scan" && setup && (
                    <>
                        <p className="totp__desc">1. OTP 앱으로 QR 코드를 찍거나 설정 키를 직접 입력하세요.</p>
                        <img className="totp__qr" src={qrDataUrl(setup.otpauthUri)} alt="OTP 앱 등록용 QR 코드" />
                        <div className="totp__secret-row">
                            <code className="totp__secret">{groupSecret(setup.secret)}</code>
                            <button type="button" className="totp__link" onClick={handleCopySecret}>복사</button>
                        </div>
                        <p className="totp__desc">2. 앱에 나온 6자리 번호를 입력하세요.</p>
                        <input
                            className="totp__input"
                            value={code}
                            onChange={(e) => setCode(e.target.value.replace(/\D/g, ""))}
                            placeholder="6자리 번호"
                            inputMode="numeric"
                            maxLength={6}
                            autoComplete="one-time-code"
                            disabled={busy}
                        />
                        <ErrorSlot message={errorMsg} />
                        <button type="button" className="totp__primary" onClick={handleEnable} disabled={busy}>
                            켜기
                        </button>
                    </>
                )}

                {view === "codes" && (
                    <>
                        <p className="totp__desc totp__desc--center">
                            복구 코드입니다.<br />
                            휴대폰이 없을 때 인증 번호 대신 쓸 수 있고,<br />
                            각 코드는 한 번만 쓸 수 있습니다.
                        </p>
                        <ul className="totp__codes">
                            {recoveryCodes.map((c) => <li key={c}><code>{c}</code></li>)}
                        </ul>
                        <div className="totp__actions">
                            <button type="button" className="totp__secondary" onClick={handleCopyCodes}>복사</button>
                            <button type="button" className="totp__secondary" onClick={() => downloadRecoveryCodes(recoveryCodes)}>
                                텍스트 파일로 저장
                            </button>
                        </div>
                        <p className="totp__warning totp__desc--center">이 창을 닫으면 복구 코드를 다시 볼 수 없습니다.</p>
                        <label className="totp__check totp__check--center">
                            <input type="checkbox" checked={saved} onChange={(e) => setSaved(e.target.checked)} />
                            안전한 곳에 저장했습니다
                        </label>
                        <ErrorSlot message={errorMsg} />
                        <button
                            type="button"
                            className="totp__primary"
                            onClick={() => { setErrorMsg(""); void loadStatus(); }}
                            disabled={!saved}
                        >
                            확인
                        </button>
                    </>
                )}

                {view === "on" && status && (
                    <>
                        <p className="totp__desc totp__desc--center">
                            <strong className="totp__on">사용 중</strong> · 복구 코드 {status.recoveryCodesLeft}개 남음
                        </p>
                        <p className="totp__desc totp__desc--center">
                            끄거나 복구 코드를 새로 받으려면<br />
                            인증 번호(또는 복구 코드)를 입력하세요.
                        </p>
                        <input
                            className="totp__input"
                            value={code}
                            onChange={(e) => setCode(e.target.value)}
                            placeholder="6자리 번호 또는 XXXX-XXXX-XX"
                            maxLength={20}
                            autoComplete="one-time-code"
                            disabled={busy}
                        />
                        <ErrorSlot message={errorMsg} />
                        <div className="totp__actions">
                            <button type="button" className="totp__secondary" onClick={handleRegenerate} disabled={busy}>
                                복구 코드 재발급
                            </button>
                            <button type="button" className="totp__danger" onClick={handleDisable} disabled={busy}>
                                끄기
                            </button>
                        </div>
                    </>
                )}

            </div>
        </ModalV2>
    );
}

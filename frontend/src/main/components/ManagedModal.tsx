import { useEffect, useState } from 'react'
import ModalV2 from '../../components/ModalV2'
import {
    getAllUsersAdmin, getUserAccountAdmin,
    getUserOrdersAdmin, getUserAutoOrdersAdmin, getUserOtocosAdmin,
    getUserTrailingStopsAdmin, getUserAlertsAdmin, getUserTotpAdmin, resetUserTotpAdmin,
} from '../../api/admin'
import type { TotpStatus } from '../../api/totp'
import { useMsg } from '../context/MsgContext'
import RankBadge from './RankBadge'
import HolidayModal from './HolidayModal'
import { AccountSummary, HoldingsTable, LeverageTable } from './AccountSections'
import { stockNameMap } from '../data/stocks'
import type { UserDto } from '../../types/user'
import type { AccountResponse } from '../../types/account'
import type { OrderResponseMessage } from '../../types/order'
import type { AutoOrderResponseMessage } from '../../types/autoOrder'
import type { OtocoResponseMessage } from '../../types/otoco'
import type { TrailingStopResponseMessage } from '../../types/trailingStop'
import type { AlertResponseMessage } from '../../types/alert'
import './ManagedModal.css'

interface Props {
    open: boolean
    onClose: () => void
}

type DetailTab = 'OVERVIEW' | 'HOLDINGS' | 'LEVERAGE' | 'ORDERS' | 'AUTO_ORDERS' | 'OTOCO' | 'TRAILING' | 'ALERTS'

const OTOCO_STATUS_LABEL: Record<string, string> = {
    WAITING_ENTRY: '진입 대기',
    ENTRY_ORDER_PLACED: '진입 주문중',
    WAITING_EXIT: '청산 대기',
    COMPLETED: '완료',
    CANCELED: '취소됨',
}

const TAB_LABEL: Record<DetailTab, string> = {
    OVERVIEW: '개요',
    HOLDINGS: '보유주식',
    LEVERAGE: '레버리지',
    ORDERS: '주문',
    AUTO_ORDERS: '자동주문',
    OTOCO: 'OTOCO',
    TRAILING: '트레일링',
    ALERTS: '알림',
}

function EmptyRow() {
    return <div className="managed-modal__empty">데이터가 없습니다</div>
}

export default function ManagedModal({ open, onClose }: Props) {
    const [users, setUsers] = useState<UserDto[]>([])
    const [selectedUser, setSelectedUser] = useState<UserDto | null>(null)
    const [detailTab, setDetailTab] = useState<DetailTab>('OVERVIEW')

    const [account, setAccount] = useState<AccountResponse | null>(null)
    const [orders, setOrders] = useState<OrderResponseMessage[]>([])
    const [autoOrders, setAutoOrders] = useState<AutoOrderResponseMessage[]>([])
    const [otocos, setOtocos] = useState<OtocoResponseMessage[]>([])
    const [trailingStops, setTrailingStops] = useState<TrailingStopResponseMessage[]>([])
    const [alerts, setAlerts] = useState<AlertResponseMessage[]>([])
    const [totpStatus, setTotpStatus] = useState<TotpStatus | null>(null)

    const [loading, setLoading] = useState(false)
    const [holidayOpen, setHolidayOpen] = useState(false)
    const [totpResetting, setTotpResetting] = useState(false)

    const { success, error } = useMsg()

    useEffect(() => {
        if (!open) return
        setSelectedUser(null)
        getAllUsersAdmin().then(setUsers).catch(() => setUsers([]))
    }, [open])

    const loadUserDetail = async (user: UserDto) => {
        setLoading(true)
        try {
            const [acc, ord, auto, otoco, trailing, alertList, totp] = await Promise.all([
                getUserAccountAdmin(user.username).catch(() => null),
                getUserOrdersAdmin(user.username).catch(() => []),
                getUserAutoOrdersAdmin(user.username).catch(() => []),
                getUserOtocosAdmin(user.username).catch(() => []),
                getUserTrailingStopsAdmin(user.username).catch(() => []),
                getUserAlertsAdmin(user.username).catch(() => []),
                getUserTotpAdmin(user.username).catch(() => null),
            ])
            setAccount(acc)
            setOrders(ord)
            setAutoOrders(auto)
            setOtocos(otoco)
            setTrailingStops(trailing)
            setAlerts(alertList)
            setTotpStatus(totp)
        } finally {
            setLoading(false)
        }
    }

    const openUser = (user: UserDto) => {
        setSelectedUser(user)
        setTotpStatus(null)
        setDetailTab('OVERVIEW')
        loadUserDetail(user)
    }

    const refreshUser = () => {
        if (!selectedUser || loading) return
        loadUserDetail(selectedUser)
    }

    // 휴대폰과 복구 코드를 모두 잃은 사용자의 2단계 인증을 해제 (본인 확인 창이 먼저 뜰 수 있음)
    const resetTotp = async () => {
        if (!selectedUser || totpResetting) return
        const ok = window.confirm(
            `${selectedUser.nickname}(${selectedUser.username})의 2단계 인증을 해제할까요?\n\n` +
            "· 사용자의 모든 로그인이 끊어집니다\n" +
            "· 사용자는 비밀번호로 로그인한 뒤 2단계 인증을 다시 등록해야 합니다\n\n" +
            "휴대폰과 복구 코드를 모두 잃어버린 사용자인지 확인한 뒤에만 해제하세요."
        )
        if (!ok) return
        setTotpResetting(true)
        try {
            await resetUserTotpAdmin(selectedUser.username)
            setTotpStatus({ enabled: false, recoveryCodesLeft: 0 })
            success('2단계 인증을 해제했습니다.')
        } catch (e: unknown) {
            const response = (e as { response?: { status?: number; data?: { message?: string } } }).response
            if (response?.status === 409) {
                setTotpStatus({ enabled: false, recoveryCodesLeft: 0 })   // 그사이 사용자가 직접 끔
            }
            error(response?.data?.message ?? '2단계 인증 해제에 실패했습니다.')
        } finally {
            setTotpResetting(false)
        }
    }

    return (
        <>
            <ModalV2 open={open} title="관리자" onClose={onClose}>
                <div className="managed-modal__content">
                    {!selectedUser ? (
                        <>
                            <div className="managed-modal__list-header">
                                <p className="managed-modal__section-label">전체 회원</p>
                                <button
                                    onClick={() => setHolidayOpen(true)}
                                    className="managed-modal__action"
                                >
                                    휴무일 지정
                                </button>
                            </div>
                            <div className="managed-modal__user-list">
                                {users.length === 0 ? (
                                    <EmptyRow />
                                ) : (
                                    users.map(u => (
                                        <button
                                            key={u.username}
                                            onClick={() => openUser(u)}
                                            className="managed-modal__user-row"
                                        >
                                            <span className="managed-modal__user-info">
                                                <span className="managed-modal__user-nickname">{u.nickname}</span>
                                                <span className="managed-modal__user-id">({u.username})</span>
                                            </span>
                                            <RankBadge rank={u.rank} size={16} />
                                        </button>
                                    ))
                                )}
                            </div>
                        </>
                    ) : (
                        <>
                            <div className="managed-modal__user-header">
                                <h4 className="managed-modal__user-header-name">
                                    {selectedUser.nickname}
                                    <span className="managed-modal__user-id">({selectedUser.username})</span>
                                </h4>
                                {selectedUser.rank && <RankBadge rank={selectedUser.rank} size={18} />}
                                {totpStatus && (
                                    <span className={`managed-modal__totp-status${totpStatus.enabled ? ' on' : ''}`}>
                                        {totpStatus.enabled
                                            ? `2단계 인증 사용 중 · 복구 코드 ${totpStatus.recoveryCodesLeft}개`
                                            : '2단계 인증 사용 안 함'}
                                    </span>
                                )}
                                <button
                                    onClick={refreshUser}
                                    disabled={loading}
                                    className="managed-modal__refresh"
                                >
                                    ↻ 새로고침
                                </button>
                                {totpStatus?.enabled && (
                                    <button
                                        onClick={resetTotp}
                                        disabled={totpResetting}
                                        className="managed-modal__totp-reset"
                                    >
                                        2단계 인증 해제
                                    </button>
                                )}
                                <button
                                    onClick={() => setSelectedUser(null)}
                                    className="managed-modal__back"
                                >
                                    ← 목록으로
                                </button>
                            </div>

                            <div className="managed-modal__tabs">
                                {(Object.keys(TAB_LABEL) as DetailTab[]).map(tab => (
                                    <button
                                        key={tab}
                                        onClick={() => setDetailTab(tab)}
                                        className={`managed-modal__tab${detailTab === tab ? ' active' : ''}`}
                                    >
                                        {TAB_LABEL[tab]}
                                        {tab === 'HOLDINGS' && ` (${Object.keys(account?.stocks ?? {}).length})`}
                                        {tab === 'LEVERAGE' && ` (${account?.leveragePositions?.length ?? 0})`}
                                        {tab === 'ORDERS' && ` (${orders.length})`}
                                        {tab === 'AUTO_ORDERS' && ` (${autoOrders.length})`}
                                        {tab === 'OTOCO' && ` (${otocos.length})`}
                                        {tab === 'TRAILING' && ` (${trailingStops.length})`}
                                        {tab === 'ALERTS' && ` (${alerts.length})`}
                                    </button>
                                ))}
                            </div>

                            {loading ? (
                                <div className="managed-modal__loading">불러오는 중...</div>
                            ) : (
                                <div className="managed-modal__detail-body">
                                    {detailTab === 'OVERVIEW' && (
                                        !account ? <EmptyRow /> : (
                                            <div className="mam-account">
                                                <AccountSummary account={account} />
                                            </div>
                                        )
                                    )}

                                    {detailTab === 'HOLDINGS' && (
                                        !account ? <EmptyRow /> : (
                                            <div className="mam-holdings managed-modal__table-wrap">
                                                <HoldingsTable account={account} />
                                            </div>
                                        )
                                    )}

                                    {detailTab === 'LEVERAGE' && (
                                        !account ? <EmptyRow /> : (
                                            <div className="mam-holdings managed-modal__table-wrap">
                                                <LeverageTable account={account} />
                                            </div>
                                        )
                                    )}

                                    {detailTab === 'ORDERS' && (
                                        orders.length === 0 ? <EmptyRow /> : orders.map(o => (
                                            <div key={o.orderId} className="managed-modal__item-card">
                                                <div className="managed-modal__item-header">
                                                    <span>{stockNameMap[o.stockCode] ?? o.stockCode}</span>
                                                    <span style={{ color: o.orderType === 'BUY' ? '#f87171' : '#60a5fa' }}>
                                                        {o.orderType === 'BUY' ? '매수' : '매도'}
                                                    </span>
                                                </div>
                                                <div className="managed-modal__item-sub">
                                                    {o.orderPrice.toLocaleString()}원 · {o.orderQuantity - o.remainingQuantity}/{o.orderQuantity}주 체결
                                                    {o.leverageRatio && o.leverageRatio !== 'SPOT' && <> · {o.leverageRatio.replace('X', '').replace('_', '.')}배</>}
                                                </div>
                                            </div>
                                        ))
                                    )}

                                    {detailTab === 'AUTO_ORDERS' && (
                                        autoOrders.length === 0 ? <EmptyRow /> : autoOrders.map(o => (
                                            <div key={o.autoOrderId} className="managed-modal__item-card">
                                                <div className="managed-modal__item-header">
                                                    <span>{stockNameMap[o.stockCode] ?? o.stockCode}</span>
                                                    <span style={{ color: o.autoOrderType === 'BUY' ? '#f87171' : '#60a5fa' }}>
                                                        {o.autoOrderType === 'BUY' ? '매수' : '매도'}
                                                    </span>
                                                </div>
                                                <div className="managed-modal__item-sub">
                                                    트리거 {o.triggerPrice.toLocaleString()}원 → {o.orderPrice.toLocaleString()}원 · {o.orderQuantity}주
                                                    {o.leverageRatio && o.leverageRatio !== 'SPOT' && <> · {o.leverageRatio.replace('X', '').replace('_', '.')}배</>}
                                                </div>
                                            </div>
                                        ))
                                    )}

                                    {detailTab === 'OTOCO' && (
                                        otocos.length === 0 ? <EmptyRow /> : otocos.map(o => (
                                            <div key={o.otocoId} className="managed-modal__item-card">
                                                <div className="managed-modal__item-header">
                                                    <span>{stockNameMap[o.stockCode] ?? o.stockCode}</span>
                                                    <span className="managed-modal__item-status">
                                                        {OTOCO_STATUS_LABEL[o.otocoStatus] ?? o.otocoStatus}
                                                    </span>
                                                </div>
                                                <div className="managed-modal__item-sub">
                                                    진입 {o.entryDirection === 'ABOVE' ? '≥' : '≤'} {o.entryTriggerPrice.toLocaleString()}원 · {o.orderQuantity}주
                                                    {o.tpTriggerPrice && <> · TP {o.tpTriggerPrice.toLocaleString()}원</>}
                                                    {o.slTriggerPrice && <> · SL {o.slTriggerPrice.toLocaleString()}원</>}
                                                </div>
                                            </div>
                                        ))
                                    )}

                                    {detailTab === 'TRAILING' && (
                                        trailingStops.length === 0 ? <EmptyRow /> : trailingStops.map(t => (
                                            <div key={t.trailingStopId} className="managed-modal__item-card">
                                                <div className="managed-modal__item-header">
                                                    <span>{stockNameMap[t.stockCode] ?? t.stockCode}</span>
                                                    <span style={{ color: t.trailingStopType === 'BUY' ? '#f87171' : '#60a5fa' }}>
                                                        {t.trailingStopType === 'BUY' ? '매수' : '매도'}
                                                    </span>
                                                </div>
                                                <div className="managed-modal__item-sub">
                                                    기준가 {t.basePrice.toLocaleString()}원 · 추적 {t.stopPercent}% · {t.orderQuantity}주
                                                    {t.triggerPrice != null && <> · 현재 감시가 {t.triggerPrice.toLocaleString()}원</>}
                                                </div>
                                            </div>
                                        ))
                                    )}

                                    {detailTab === 'ALERTS' && (
                                        alerts.length === 0 ? <EmptyRow /> : alerts.map(a => (
                                            <div key={a.alertId} className="managed-modal__item-card">
                                                <div className="managed-modal__item-header">
                                                    <span>{stockNameMap[a.stockCode] ?? a.stockCode}</span>
                                                    <span>
                                                        {a.triggerPrice.toLocaleString()}원 {a.direction === 'ABOVE' ? '이상' : '이하'}
                                                    </span>
                                                </div>
                                            </div>
                                        ))
                                    )}
                                </div>
                            )}
                        </>
                    )}
                </div>
            </ModalV2>

            <HolidayModal
                open={holidayOpen}
                onClose={() => setHolidayOpen(false)}
            />
        </>
    )
}

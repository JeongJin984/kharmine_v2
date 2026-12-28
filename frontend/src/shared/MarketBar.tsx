import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useEffect, useRef, useState } from "react";
import { ApiError } from "../api/client";
import { type Refresh, type RefreshScope, fetchMarketStatus, fetchRefresh, requestRefresh } from "../api/ledger";
import { FRESHNESS_LABEL, formatDate, formatDateTime } from "./format";

export const MARKET_STATUS_KEY = ["market-data", "status"] as const;
/** 시세가 들어간 화면 데이터의 쿼리 키 앞부분. 갱신이 끝나면 이 키로 시작하는 쿼리를 다시 불러온다. */
export const PRICED_DATA_KEY = ["priced"] as const;

const POLL_INTERVAL_MS = 1500;
const POLL_LIMIT_MS = 30_000;

/**
 * 시세 바 (SPEC 13·15장). 화면을 열 때 그 화면 범위의 시세 갱신을 요청하고, 갱신 버튼·마지막 갱신 시각·진행 상태를
 * 보여 준다. 화면은 저장된 마지막 가격으로 먼저 그려지고, 갱신이 끝나면 다시 불러온다.
 * 서버는 접수만 하고(202), 실제 시세 호출은 워커가 한다.
 */
export function MarketBar({ scope, targetId }: { scope: RefreshScope; targetId?: string }) {
  const queryClient = useQueryClient();
  const status = useQuery({ queryKey: MARKET_STATUS_KEY, queryFn: fetchMarketStatus });
  const [refresh, setRefresh] = useState<Refresh | null>(null);
  const [waitedTooLong, setWaitedTooLong] = useState(false);
  const [cooldownUntil, setCooldownUntil] = useState<number | null>(null);
  const [now, setNow] = useState(() => Date.now());
  const openedFor = useRef<string | null>(null);

  const request = useMutation({
    mutationFn: (trigger: "PAGE_OPEN" | "BUTTON") => requestRefresh(scope, trigger, targetId),
    onSuccess: (accepted, trigger) => {
      setRefresh(accepted);
      setWaitedTooLong(false);
      if (trigger === "BUTTON") {
        setCooldownUntil(Date.now() + (status.data?.refreshButtonCooldownSeconds ?? 30) * 1000);
      }
    },
    onError: (error) => {
      if (error instanceof ApiError && error.code === "RATE_LIMITED") {
        const seconds = Number(error.details.retryAfterSeconds ?? "30");
        setCooldownUntil(Date.now() + seconds * 1000);
      }
    },
  });

  // 화면을 열 때(범위가 바뀔 때) 한 번 요청한다.
  const scopeKey = `${scope}:${targetId ?? ""}`;
  useEffect(() => {
    if (openedFor.current !== scopeKey) {
      openedFor.current = scopeKey;
      request.mutate("PAGE_OPEN");
    }
  }, [scopeKey, request]);

  // 진행 상태를 1.5초 간격으로 최대 30초 동안 확인한다.
  const inProgress = refresh !== null && (refresh.status === "QUEUED" || refresh.status === "RUNNING");
  const refreshId = refresh?.refreshId ?? null;
  useEffect(() => {
    if (!inProgress || refreshId === null) {
      return;
    }
    const started = Date.now();
    const timer = window.setInterval(() => {
      if (Date.now() - started > POLL_LIMIT_MS) {
        window.clearInterval(timer);
        setWaitedTooLong(true);
        return;
      }
      void fetchRefresh(refreshId)
        .then((latest) => {
          setRefresh(latest);
          if (latest.status !== "QUEUED" && latest.status !== "RUNNING") {
            window.clearInterval(timer);
            void queryClient.invalidateQueries({ queryKey: PRICED_DATA_KEY });
            void queryClient.invalidateQueries({ queryKey: MARKET_STATUS_KEY });
          }
        })
        .catch(() => {
          // 일시적인 조회 실패는 다음 주기에 다시 시도한다.
        });
    }, POLL_INTERVAL_MS);
    return () => window.clearInterval(timer);
  }, [inProgress, refreshId, queryClient]);

  // 버튼을 다시 누를 수 있을 때까지 남은 초를 보여 준다.
  const cooling = cooldownUntil !== null && cooldownUntil > now;
  useEffect(() => {
    if (!cooling) {
      return;
    }
    const timer = window.setInterval(() => setNow(Date.now()), 1000);
    return () => window.clearInterval(timer);
  }, [cooling]);
  const secondsLeft = cooling && cooldownUntil !== null ? Math.max(1, Math.ceil((cooldownUntil - now) / 1000)) : 0;

  let progress: string | null = null;
  if (waitedTooLong) {
    progress = "갱신이 오래 걸리고 있습니다. 잠시 후 화면을 새로 고쳐 주세요.";
  } else if (refresh?.status === "QUEUED") {
    progress = "갱신 대기 중…";
  } else if (refresh?.status === "RUNNING") {
    progress = "시세를 받는 중…";
  } else if (refresh?.status === "PARTIAL") {
    progress = `일부 종목(${refresh.failedCount}개)은 받지 못해 마지막 가격으로 표시합니다.`;
  } else if (refresh?.status === "FAILED") {
    progress = "시세를 받지 못했습니다. 마지막 가격으로 표시합니다.";
  }

  return (
    <section className="market-bar" aria-label="시세 상태">
      <strong>시세: {status.data ? FRESHNESS_LABEL[status.data.freshness] : status.isError ? "확인 실패" : "확인 중"}</strong>
      {status.data?.priceSource === "MOCK" && <span className="badge warning">모의 시세</span>}
      <span>마지막 갱신 {formatDateTime(status.data?.lastUpdatedAt)}</span>
      {status.data?.pastFxRateDate && (
        <span>환율은 {formatDate(status.data.pastFxRateDate)} 고시 기준 (휴장일에는 마지막 고시 환율을 씁니다)</span>
      )}
      <button
        type="button"
        className="secondary"
        disabled={request.isPending || inProgress || cooling}
        onClick={() => request.mutate("BUTTON")}
      >
        <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden="true">
          <path d="M21 4v6h-6M3 20v-6h6M21 10A9 9 0 0 0 4 8M3 14a9 9 0 0 0 17 2" />
        </svg>
        {cooling ? `시세 갱신 (${secondsLeft}초 후)` : "시세 갱신"}
      </button>
      {progress && (
        <span role="status" className="market-progress">
          {progress}
        </span>
      )}
    </section>
  );
}

/** 모의 시세 환경에서 항상 보이는 배너 (SPEC 15장, INV-13). 서버가 알려 준 시세 구분으로만 판단한다. */
export function DemoPriceBanner() {
  const status = useQuery({ queryKey: MARKET_STATUS_KEY, queryFn: fetchMarketStatus });
  if (status.data?.priceSource !== "MOCK") {
    return null;
  }
  return (
    <p className="demo-banner" role="note">
      데모 시세 — 실제 가격이 아닙니다
    </p>
  );
}

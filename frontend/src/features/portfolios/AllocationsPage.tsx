import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { useParams } from "react-router";
import { ApiError } from "../../api/client";
import { type AssetItem, fetchAssets } from "../../api/ledger";
import { type PortfolioDetail, allocateSlots, endAllocation, listAllocations, moveAllocation } from "../../api/portfolios";
import { PRICED_DATA_KEY } from "../../shared/MarketBar";
import { CALCULATION_LABEL, formatDateTime, formatKrw } from "../../shared/format";
import { errorMessage } from "../auth/formHelpers";
import { PortfolioShell } from "./PortfolioShell";

function slotLabel(asset: AssetItem): string {
  return asset.kind === "CASH" ? `현금 (${asset.currency})` : `${asset.instrumentName ?? "종목"} (${asset.symbol ?? ""})`;
}

function assetValue(asset: AssetItem): string {
  return asset.valueKrw === null ? CALCULATION_LABEL[asset.calculationStatus] : formatKrw(asset.valueKrw);
}

/** S08 배정: 슬롯 전량 배정·해제·이동. 다른 포트폴리오의 슬롯은 명시적으로 확인한 뒤에만 옮긴다. */
export function AllocationsPage() {
  const { portfolioId = "" } = useParams();
  return (
    <PortfolioShell portfolioId={portfolioId}>{(detail) => <Allocations portfolioId={portfolioId} detail={detail} />}</PortfolioShell>
  );
}

function Allocations({ portfolioId, detail }: { portfolioId: string; detail: PortfolioDetail }) {
  const queryClient = useQueryClient();
  const readOnly = detail.portfolio.status === "ARCHIVED";
  const [selected, setSelected] = useState<string[]>([]);
  const [moving, setMoving] = useState<AssetItem | null>(null);
  const [showHistory, setShowHistory] = useState(false);

  const assets = useQuery({ queryKey: [...PRICED_DATA_KEY, "assets", "allocation"], queryFn: () => fetchAssets({ view: "ACCOUNT" }) });
  const allocations = useQuery({
    queryKey: ["allocations", portfolioId, showHistory],
    queryFn: () => listAllocations(portfolioId, !showHistory),
  });
  const refresh = async () => {
    setSelected([]);
    setMoving(null);
    await queryClient.invalidateQueries({ queryKey: PRICED_DATA_KEY });
    await queryClient.invalidateQueries({ queryKey: ["allocations"] });
  };

  const allocate = useMutation({ mutationFn: () => allocateSlots(portfolioId, selected), onSuccess: refresh, onError: refresh });
  const release = useMutation({ mutationFn: endAllocation, onSuccess: refresh });
  const move = useMutation({
    mutationFn: async (asset: AssetItem) => {
      // 옮길 배정의 최신 버전을 그 포트폴리오에서 다시 읽는다.
      const current = (await listAllocations(asset.portfolioId ?? "", true)).find(
        (allocation) => allocation.allocationId === asset.allocationId,
      );
      if (!current) {
        throw new ApiError(409, "VERSION_CONFLICT", "배정이 이미 바뀌었습니다. 목록을 다시 확인해 주세요.", {}, null);
      }
      return moveAllocation(current, portfolioId);
    },
    onSuccess: refresh,
  });

  const items = assets.data?.items ?? [];
  const mine = items.filter((asset) => asset.portfolioId === portfolioId);
  const others = items.filter((asset) => asset.portfolioId !== portfolioId);
  const mineBySlot = new Map((allocations.data ?? []).filter((a) => a.validTo === null).map((a) => [a.assetSlotId, a]));

  const toggle = (slotId: string) =>
    setSelected((current) => (current.includes(slotId) ? current.filter((id) => id !== slotId) : [...current, slotId]));

  return (
    <>
      <p className="form-info">
        배정 대상은 슬롯(계좌 + 종목 또는 통화)의 <strong>현재 전체 수량</strong>입니다. 수량이 늘면 자동으로 포함되고, 0이 돼도 배정은
        유지됩니다. 배정·해제·이동은 거래 기록을 바꾸지 않습니다.
      </p>
      {assets.isPending && <p role="status">불러오는 중…</p>}
      {assets.isError && (
        <p className="form-error" role="alert">
          {errorMessage(assets.error)}{" "}
          <button type="button" className="link" onClick={() => void assets.refetch()}>
            다시 시도
          </button>
        </p>
      )}
      {[allocate, release, move].map(
        (mutation, index) =>
          mutation.isError && (
            <p key={index} className="form-error" role="alert">
              {errorMessage(mutation.error)}
            </p>
          ),
      )}

      {assets.data && !readOnly && (
        <section aria-label="배정 가능한 슬롯">
          <h2>배정 가능한 슬롯</h2>
          {others.length === 0 ? (
            <p className="empty">배정할 수 있는 자산이 없습니다. 먼저 계좌에 보유·거래를 입력해 주세요.</p>
          ) : (
            <div className="table-scroll">
              <table>
                <thead>
                  <tr>
                    <th scope="col">
                      <span className="visually-hidden">선택</span>
                    </th>
                    <th scope="col">슬롯</th>
                    <th scope="col">계좌</th>
                    <th scope="col" className="num">
                      평가액
                    </th>
                    <th scope="col">현재 배정</th>
                  </tr>
                </thead>
                <tbody>
                  {others.map((asset) => (
                    <tr key={asset.assetSlotId}>
                      <td>
                        {asset.portfolioId === null && (
                          <input
                            type="checkbox"
                            aria-label={`${slotLabel(asset)} (${asset.accountName}) 선택`}
                            checked={selected.includes(asset.assetSlotId)}
                            onChange={() => toggle(asset.assetSlotId)}
                          />
                        )}
                      </td>
                      <td>{slotLabel(asset)}</td>
                      <td>{asset.accountName}</td>
                      <td className="num">{assetValue(asset)}</td>
                      <td>
                        {asset.portfolioId === null ? (
                          "미배정"
                        ) : (
                          <>
                            {asset.portfolioName}{" "}
                            <button type="button" className="link" onClick={() => setMoving(asset)}>
                              이 포트폴리오로 이동…
                            </button>
                          </>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          <div className="actions">
            <button type="button" disabled={selected.length === 0 || allocate.isPending} onClick={() => allocate.mutate()}>
              선택 슬롯 배정 ({selected.length})
            </button>
          </div>
        </section>
      )}

      {moving && (
        <div className="card" role="alertdialog" aria-label="이동 확인">
          <p>
            {slotLabel(moving)}({moving.accountName})은 이미 <strong>{moving.portfolioName}</strong>에 배정돼 있습니다. 이 포트폴리오로
            옮길까요? 이전 배정은 이력으로 남습니다.
          </p>
          <div className="actions">
            <button type="button" className="secondary" onClick={() => setMoving(null)}>
              취소
            </button>
            <button type="button" disabled={move.isPending} onClick={() => move.mutate(moving)}>
              이동
            </button>
          </div>
        </div>
      )}

      <section aria-label="이 포트폴리오의 배정">
        <h2>이 포트폴리오의 배정</h2>
        {assets.data && mine.length === 0 && <p className="empty">배정된 자산이 없습니다.</p>}
        {mine.length > 0 && (
          <div className="table-scroll">
            <table>
              <thead>
                <tr>
                  <th scope="col">슬롯</th>
                  <th scope="col">계좌</th>
                  <th scope="col" className="num">
                    평가액
                  </th>
                  <th scope="col">
                    <span className="visually-hidden">동작</span>
                  </th>
                </tr>
              </thead>
              <tbody>
                {mine.map((asset) => {
                  const allocation = mineBySlot.get(asset.assetSlotId);
                  return (
                    <tr key={asset.assetSlotId}>
                      <td>{slotLabel(asset)}</td>
                      <td>{asset.accountName}</td>
                      <td className="num">{assetValue(asset)}</td>
                      <td>
                        {!readOnly && allocation && (
                          <button
                            type="button"
                            className="link"
                            disabled={release.isPending}
                            onClick={() => release.mutate(allocation)}
                          >
                            해제
                          </button>
                        )}
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
        <label className="inline">
          <input type="checkbox" checked={showHistory} onChange={(event) => setShowHistory(event.target.checked)} /> 과거 배정
          이력 보기
        </label>
        {showHistory && allocations.data && (
          <div className="table-scroll">
            <table>
              <caption className="visually-hidden">배정 이력</caption>
              <thead>
                <tr>
                  <th scope="col">슬롯</th>
                  <th scope="col">계좌</th>
                  <th scope="col">시작</th>
                  <th scope="col">끝</th>
                </tr>
              </thead>
              <tbody>
                {allocations.data.map((allocation) => (
                  <tr key={allocation.allocationId}>
                    <td>
                      {allocation.kind === "CASH"
                        ? `현금 (${allocation.currency})`
                        : `${allocation.name ?? "종목"} (${allocation.symbol ?? ""})`}
                    </td>
                    <td>{allocation.accountName ?? "–"}</td>
                    <td>{formatDateTime(allocation.validFrom)}</td>
                    <td>{allocation.validTo ? formatDateTime(allocation.validTo) : "배정 중"}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>
    </>
  );
}

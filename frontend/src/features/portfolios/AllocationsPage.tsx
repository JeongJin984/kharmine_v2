import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Fragment, useState } from "react";
import { useParams } from "react-router";
import { ApiError } from "../../api/client";
import { type AssetAllocation, type AssetItem, fetchAssets } from "../../api/ledger";
import { type Allocation, type PortfolioDetail, allocateSlots, changeAllocation, endAllocation, listAllocations } from "../../api/portfolios";
import { KindBadge, KindMismatchAlert, isKindMismatch } from "../../shared/AccountKind";
import { PRICED_DATA_KEY } from "../../shared/MarketBar";
import { CALCULATION_LABEL, formatDateTime, formatDecimal, formatKrw } from "../../shared/format";
import { errorMessage } from "../auth/formHelpers";
import { KindRow, allocationText, securitiesFirst } from "../assets/AssetTable";
import { AddInstrument } from "./AddInstrument";
import { type ShareTarget, type Shortage, ShortageDialog, setShare, shortageFrom } from "./ShortageDialog";
import { PortfolioShell } from "./PortfolioShell";

function slotLabel(asset: AssetItem): string {
  return asset.kind === "CASH" ? `현금 (${asset.currency})` : `${asset.instrumentName ?? "종목"} (${asset.symbol ?? ""})`;
}

function assetValue(asset: AssetItem): string {
  return asset.valueKrw === null ? CALCULATION_LABEL[asset.calculationStatus] : formatKrw(asset.valueKrw);
}

function shareTarget(asset: AssetItem): ShareTarget {
  return {
    accountId: asset.accountId,
    accountName: asset.accountName,
    accountKind: asset.accountKind,
    instrument: asset.instrumentId === null
      ? null
      : { id: asset.instrumentId, name: asset.instrumentName ?? "종목", symbol: asset.symbol, currency: asset.currency },
    currency: asset.currency,
    assetSlotId: asset.assetSlotId,
  };
}

/** 이 포트폴리오 몫의 평가액(서버가 계산한 값). */
function shareValue(holding: PortfolioDetail["holdings"][number] | undefined): string {
  return holding === undefined ? "–" : holding.valueKrw === null ? CALCULATION_LABEL[holding.calculationStatus] : formatKrw(holding.valueKrw);
}

/** 서버의 "10.0000000000"을 입력란에 "10"으로. */
function plain(value: string): string {
  return formatDecimal(value).replaceAll(",", "");
}

/** S08 배정: 자산을 전량 또는 일부 수량·금액으로 배정·변경·해제·이동. 다른 포트폴리오의 배정은 명시적으로 확인한 뒤에만 옮긴다. */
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
  /** 자산별 배정할 수량. 비어 있으면 전량. */
  const [quantities, setQuantities] = useState<Record<string, string>>({});
  const [moving, setMoving] = useState<{ asset: AssetItem; allocation: AssetAllocation } | null>(null);
  const [resizing, setResizing] = useState<{ allocationId: string; quantity: string } | null>(null);
  const [shortage, setShortage] = useState<Shortage | null>(null);
  const [showHistory, setShowHistory] = useState(false);

  const assets = useQuery({ queryKey: [...PRICED_DATA_KEY, "assets", "allocation"], queryFn: () => fetchAssets({ view: "ACCOUNT" }) });
  const allocations = useQuery({
    queryKey: ["allocations", portfolioId, showHistory],
    queryFn: () => listAllocations(portfolioId, !showHistory),
  });
  const refresh = async () => {
    setSelected([]);
    setQuantities({});
    setMoving(null);
    setResizing(null);
    await queryClient.invalidateQueries({ queryKey: PRICED_DATA_KEY });
    await queryClient.invalidateQueries({ queryKey: ["allocations"] });
  };

  const allocate = useMutation({
    mutationFn: () =>
      allocateSlots(portfolioId, selected.map((assetSlotId) => {
        const quantity = quantities[assetSlotId]?.trim();
        return quantity ? { assetSlotId, quantity } : { assetSlotId };
      })),
    onSuccess: refresh,
    // 입력한 수량은 남겨 두고 목록만 새로 읽는다.
    onError: (error) => {
      // 보유가 모자란 자산이면 매수·입금으로 채울지 묻는다. 나머지 선택은 남겨 둔다.
      const asset = items.find((item) => error instanceof ApiError && item.assetSlotId === error.details.assetSlotId);
      setShortage(asset ? shortageFrom(error, shareTarget(asset), quantities[asset.assetSlotId]?.trim() ?? "") : null);
      return queryClient.invalidateQueries({ queryKey: PRICED_DATA_KEY });
    },
  });
  const resize = useMutation({
    mutationFn: async ({ asset, allocation, change }: {
      asset: AssetItem; allocation: Allocation; change: { quantity: string } | { whole: true } }) => {
      if ("quantity" in change) {
        return setShare(portfolioId, shareTarget(asset), change.quantity);
      }
      await changeAllocation(allocation, change);
      return null;
    },
    onSuccess: async (missing) => {
      if (missing) {
        setShortage(missing);
      } else {
        await refresh();
      }
    },
  });
  const release = useMutation({ mutationFn: endAllocation, onSuccess: refresh });
  const move = useMutation({
    mutationFn: async (source: AssetAllocation) => {
      // 옮길 배정의 최신 버전을 그 포트폴리오에서 다시 읽는다.
      const current = (await listAllocations(source.portfolioId, true)).find(
        (allocation) => allocation.allocationId === source.allocationId,
      );
      if (!current) {
        throw new ApiError(409, "VERSION_CONFLICT", "배정이 이미 바뀌었습니다. 목록을 다시 확인해 주세요.", {}, null);
      }
      return changeAllocation(current, { portfolioId });
    },
    onSuccess: refresh,
  });

  const items = securitiesFirst(assets.data?.items ?? []);
  const isHere = (allocation: AssetAllocation) => allocation.portfolioId === portfolioId;
  const mine = items.filter((asset) => asset.allocations.some(isHere));
  const others = items.filter((asset) => !asset.allocations.some(isHere));
  const values = new Map(detail.holdings.map((holding) => [holding.assetSlotId, holding]));
  const mineBySlot = new Map((allocations.data ?? []).filter((a) => a.validTo === null).map((a) => [a.assetSlotId, a]));

  const toggle = (asset: AssetItem) => {
    const slotId = asset.assetSlotId;
    setSelected((current) => (current.includes(slotId) ? current.filter((id) => id !== slotId) : [...current, slotId]));
    // 이미 일부가 배정된 자산은 전량으로 배정할 수 없다. 남은 수량을 채워 둔다.
    if (asset.allocationStatus === "PARTIAL" && !quantities[slotId]) {
      setQuantities((current) => ({ ...current, [slotId]: plain(asset.unallocatedQuantity) }));
    }
  };

  return (
    <>
      <p className="form-info">
        자산을 <strong>전량</strong> 배정하거나 <strong>수량·금액을 정해</strong> 여러 포트폴리오에 나눌 수 있습니다. 전량 배정은 더 산 수량도
        자동으로 포함하고, 나눠 배정한 자산을 더 사면 그만큼 미배정으로 남습니다. 보유보다 많이 넣으면 모자란 만큼 매수나 입금으로 기록할지
        묻고, 동의할 때만 거래 기록이 생깁니다. 한 포트폴리오에는 실물 자산이나 가상 자산 중 한쪽만 담을 수 있습니다.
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
      {[allocate, release, move, resize].map(
        (mutation, index) =>
          mutation.isError && shortage === null && !isKindMismatch(mutation.error) && (
            <p key={index} className="form-error" role="alert">
              {errorMessage(mutation.error)}
            </p>
          ),
      )}

      <KindMismatchAlert error={allocate.error} onClose={() => allocate.reset()} />
      <KindMismatchAlert error={move.error} onClose={() => { move.reset(); setMoving(null); }} />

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
                    <th scope="col">배정할 수량·금액</th>
                  </tr>
                </thead>
                <tbody>
                  {others.map((asset, index) => (
                    <Fragment key={asset.assetSlotId}>
                    <KindRow items={others} index={index} columns={6} />
                    <tr>
                      <td>
                        {asset.allocationStatus !== "ALLOCATED" && (
                          <input
                            type="checkbox"
                            aria-label={`${slotLabel(asset)} (${asset.accountName}) 선택`}
                            checked={selected.includes(asset.assetSlotId)}
                            onChange={() => toggle(asset)}
                          />
                        )}
                      </td>
                      <td>{slotLabel(asset)}</td>
                      <td>{asset.accountName} <KindBadge kind={asset.accountKind} /></td>
                      <td className="num">{assetValue(asset)}</td>
                      <td>
                        {allocationText(asset)}
                        {asset.allocations.map((allocation) => (
                          <div key={allocation.allocationId}>
                            <button type="button" className="link" onClick={() => setMoving({ asset, allocation })}>
                              {asset.allocations.length > 1 && `${allocation.portfolioName}에서 `}이 포트폴리오로 이동…
                            </button>
                          </div>
                        ))}
                      </td>
                      <td>
                        {selected.includes(asset.assetSlotId) && (
                          <input
                            inputMode="decimal"
                            aria-label={`${slotLabel(asset)} (${asset.accountName}) 배정할 수량`}
                            placeholder={asset.allocationStatus === "UNALLOCATED" ? `전량 (${formatDecimal(asset.quantity)})` : ""}
                            value={quantities[asset.assetSlotId] ?? ""}
                            onChange={(event) =>
                              setQuantities((current) => ({ ...current, [asset.assetSlotId]: event.target.value }))}
                          />
                        )}
                      </td>
                    </tr>
                    </Fragment>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          <div className="actions">
            <button type="button" disabled={selected.length === 0 || allocate.isPending} onClick={() => allocate.mutate()}>
              선택 슬롯 배정 ({selected.length})
            </button>
            <span className="hint">수량을 비워 두면 전량을 배정합니다.</span>
          </div>
        </section>
      )}

      {!readOnly && <AddInstrument detail={detail} />}

      {shortage && (
        <ShortageDialog
          shortage={shortage}
          portfolio={{ id: portfolioId, name: detail.portfolio.name, kind: detail.portfolio.kind }}
          onSaved={async () => {
            const rest = selected.filter((slotId) => slotId !== shortage.target.assetSlotId);
            const kept = quantities;
            setShortage(null);
            allocate.reset();
            await refresh();
            setSelected(rest);
            setQuantities(kept);
          }}
          onClose={() => setShortage(null)}
        />
      )}

      {moving && (
        <div className="card" role="alertdialog" aria-label="이동 확인">
          <p>
            {slotLabel(moving.asset)}({moving.asset.accountName}){" "}
            {moving.allocation.quantity === null ? "전량" : formatDecimal(moving.allocation.quantity)}이{" "}
            <strong>{moving.allocation.portfolioName}</strong>에 배정돼 있습니다. 이 포트폴리오로 옮길까요? 이전 배정은 이력으로 남습니다.
          </p>
          <div className="actions">
            <button type="button" className="secondary" onClick={() => setMoving(null)}>
              취소
            </button>
            <button type="button" disabled={move.isPending} onClick={() => move.mutate(moving.allocation)}>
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
                    배정 / 보유
                  </th>
                  <th scope="col" className="num">
                    평가액
                  </th>
                  <th scope="col">
                    <span className="visually-hidden">동작</span>
                  </th>
                </tr>
              </thead>
              <tbody>
                {mine.map((asset, index) => {
                  const allocation = mineBySlot.get(asset.assetSlotId);
                  return (
                    <Fragment key={asset.assetSlotId}>
                    <KindRow items={mine} index={index} columns={5} />
                    <tr>
                      <td>{slotLabel(asset)}</td>
                      <td>{asset.accountName} <KindBadge kind={asset.accountKind} /></td>
                      <td className="num">
                        {allocation?.quantity ? formatDecimal(allocation.quantity) : "전량"} / {formatDecimal(asset.quantity)}
                      </td>
                      <td className="num">{shareValue(values.get(asset.assetSlotId))}</td>
                      <td>
                        {!readOnly && allocation && resizing?.allocationId === allocation.allocationId && (
                          <form
                            className="actions"
                            onSubmit={(event) => {
                              event.preventDefault();
                              resize.mutate({ asset, allocation, change: { quantity: resizing.quantity.trim() } });
                            }}
                          >
                            <input
                              inputMode="decimal"
                              autoFocus
                              aria-label={`${slotLabel(asset)} 새 배정 수량`}
                              value={resizing.quantity}
                              onChange={(event) => setResizing({ ...resizing, quantity: event.target.value })}
                            />
                            <button type="submit" disabled={resize.isPending || resizing.quantity.trim() === ""}>
                              저장
                            </button>
                            {allocation.quantity !== null && asset.allocations.length === 1 && (
                              <button
                                type="button"
                                className="secondary"
                                disabled={resize.isPending}
                                onClick={() => resize.mutate({ asset, allocation, change: { whole: true } })}
                              >
                                전량으로
                              </button>
                            )}
                            <button type="button" className="secondary" onClick={() => setResizing(null)}>
                              취소
                            </button>
                          </form>
                        )}
                        {!readOnly && allocation && resizing?.allocationId !== allocation.allocationId && (
                          <button
                            type="button"
                            className="link"
                            onClick={() =>
                              setResizing({ allocationId: allocation.allocationId, quantity: plain(allocation.quantity ?? asset.quantity) })}
                          >
                            수량 변경
                          </button>
                        )}{" "}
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
                    </Fragment>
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
                  <th scope="col" className="num">
                    배정
                  </th>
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
                    <td className="num">{allocation.quantity === null ? "전량" : formatDecimal(allocation.quantity)}</td>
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

import { useQuery } from "@tanstack/react-query";
import { Fragment, useState } from "react";
import { useSearchParams } from "react-router";
import { type AssetFilter, type Instrument, fetchAssets, listAccounts, searchInstruments } from "../../api/ledger";
import { KindBadge } from "../../shared/AccountKind";
import { MarketBar, PRICED_DATA_KEY } from "../../shared/MarketBar";
import { ReturnRate } from "../../shared/Drift";
import { formatDecimal, formatKrw } from "../../shared/format";
import { errorMessage } from "../auth/formHelpers";
import { isZero } from "../transactions/AllocationReductions";
import { AssetTable, SummaryLine, assetName, securitiesFirst } from "./AssetTable";

/**
 * S04 자산: 계좌별 / 종목별 보기, 계좌·기관명·시장·통화·배정·종목 필터. 필터를 걸어도 전체 합계는 그대로 보여 준다(AT-13).
 * 종목 필터는 주소에 남는다: `?q=`는 상단 종목 검색에서 넘어온 검색어, `?instrumentId=`는 고른 종목.
 */
export function AssetsPage() {
  const [view, setView] = useState<"ACCOUNT" | "INSTRUMENT">("ACCOUNT");
  const [accountId, setAccountId] = useState("");
  const [filter, setFilter] = useState<Pick<AssetFilter, "institutionLabel" | "market" | "currency" | "allocationStatus">>({});
  const [search, setSearch] = useSearchParams();
  const instrumentId = search.get("instrumentId") ?? "";
  const query = search.get("q") ?? "";
  const accounts = useQuery({ queryKey: ["accounts", "ACTIVE"], queryFn: () => listAccounts("ACTIVE") });
  const assets = useQuery({
    queryKey: [...PRICED_DATA_KEY, "assets", view, accountId, instrumentId, filter],
    queryFn: () => fetchAssets({ view, ...filter, accountId: accountId || undefined, instrumentId: instrumentId || undefined }),
  });
  // 고를 수 있는 값은 필터를 걸지 않은 내 보유에서 뽑는다.
  const everything = useQuery({ queryKey: [...PRICED_DATA_KEY, "assets", "ACCOUNT", "", "", {}], queryFn: () => fetchAssets({ view: "ACCOUNT" }) });
  const choices = (pick: "institutionLabel" | "market" | "currency") =>
    [...new Set((everything.data?.items ?? []).map((item) => item[pick]).filter((value) => value !== null))].sort();
  const filtering = accountId !== "" || instrumentId !== "" || Object.values(filter).some((value) => value !== undefined);

  // 다 팔거나 다 쓴 자산(수량 0)은 보여 주지 않는다. 합계는 서버 값 그대로다.
  const held = <T extends { quantity: string }>(rows: T[]) => rows.filter((row) => !isZero(row.quantity));
  const items = held(assets.data?.items ?? []);
  const groups = held(assets.data?.instruments ?? []);

  const pickInstrument = (instrument: Instrument | null) => {
    const next = new URLSearchParams(search);
    next.delete("q");
    if (instrument) {
      next.set("instrumentId", instrument.id);
    } else {
      next.delete("instrumentId");
    }
    setSearch(next, { replace: true });
  };
  const changeQuery = (text: string) => {
    const next = new URLSearchParams(search);
    if (text === "") {
      next.delete("q");
    } else {
      next.set("q", text);
    }
    setSearch(next, { replace: true });
  };

  return (
    <main>
      <h1>자산</h1>
      <MarketBar scope="ASSETS" />
      <p className="muted">보유 수량과 현금은 본인이 입력한 거래 기준입니다.</p>
      <div className="toolbar filters">
        <fieldset>
          <legend>보기</legend>
          <label className="inline">
            <input type="radio" name="view" checked={view === "ACCOUNT"} onChange={() => setView("ACCOUNT")} /> 계좌별
          </label>
          <label className="inline">
            <input type="radio" name="view" checked={view === "INSTRUMENT"} onChange={() => setView("INSTRUMENT")} />{" "}
            종목별
          </label>
        </fieldset>
        <div>
          <label htmlFor="asset-account-filter">계좌</label>
          <select id="asset-account-filter" value={accountId} onChange={(event) => setAccountId(event.target.value)}>
            <option value="">전체 계좌</option>
            {accounts.data?.map((account) => (
              <option key={account.id} value={account.id}>
                {account.name}
              </option>
            ))}
          </select>
        </div>
        <ChoiceFilter id="asset-institution-filter" label="기관명" value={filter.institutionLabel} options={choices("institutionLabel")} onChange={(value) => setFilter({ ...filter, institutionLabel: value })} />
        <ChoiceFilter id="asset-market-filter" label="시장" value={filter.market} options={choices("market")} onChange={(value) => setFilter({ ...filter, market: value })} />
        <ChoiceFilter id="asset-currency-filter" label="통화" value={filter.currency} options={choices("currency")} onChange={(value) => setFilter({ ...filter, currency: value })} />
        <div>
          <label htmlFor="asset-allocation-filter">배정</label>
          <select
            id="asset-allocation-filter"
            value={filter.allocationStatus ?? ""}
            onChange={(event) => setFilter({ ...filter, allocationStatus: (event.target.value || undefined) as AssetFilter["allocationStatus"] })}
          >
            <option value="">전체</option>
            <option value="ALLOCATED">배정됨</option>
            <option value="PARTIAL">일부만 배정</option>
            <option value="UNALLOCATED">미배정</option>
          </select>
        </div>
        <InstrumentFilter
          instrumentId={instrumentId}
          instrumentLabel={instrumentLabel(instrumentId, assets.data)}
          query={query}
          onQuery={changeQuery}
          onPick={pickInstrument}
        />
      </div>

      {assets.isPending && <p role="status">불러오는 중…</p>}
      {assets.isError && (
        <p className="form-error" role="alert">
          {errorMessage(assets.error)}{" "}
          <button type="button" className="link" onClick={() => void assets.refetch()}>
            다시 시도
          </button>
        </p>
      )}
      {assets.data && (
        <>
          <SummaryLine label="전체 합계" summary={assets.data.unfilteredSummary} />
          {filtering && (
            <>
              <SummaryLine label="필터 소계" summary={assets.data.filteredSubtotal} />
              <p className="muted">일부 자산만 표시 중입니다. 전체 합계는 필터와 무관합니다.</p>
            </>
          )}
          {view === "ACCOUNT" ? (
            <AssetTable items={items} showAccount />
          ) : groups.length === 0 ? (
            <p className="empty">보유 자산이 없습니다.</p>
          ) : (
            securitiesFirst(groups).map((group, index, sorted) => (
              <Fragment key={`${group.kind}:${group.instrumentId ?? group.currency}`}>
              {group.kind !== sorted[index - 1]?.kind && <h2>{group.kind === "CASH" ? "통화 (현금)" : "종목"}</h2>}
              <details className="group">
                <summary>
                  {[...new Set(group.accounts.map((item) => item.accountKind))].map((kind) => <Fragment key={kind}><KindBadge kind={kind} /> </Fragment>)}
                  {assetName(group)} · 수량 {formatDecimal(group.quantity)} · 평가금액{" "}
                  {group.valuation.totalValueKrw !== null ? formatKrw(group.valuation.totalValueKrw) : "계산 불가"} ·{" "}
                  {group.averageCost !== null && (
                    <>
                      평단가 {formatDecimal(group.averageCost, 2)} {group.currency} · 수익률 <ReturnRate value={group.returnPct} /> ·{" "}
                    </>
                  )}
                  계좌 {held(group.accounts).length}개
                </summary>
                <AssetTable items={held(group.accounts)} showAccount />
              </details>
              </Fragment>
            ))
          )}
        </>
      )}
    </main>
  );
}

function ChoiceFilter({
  id,
  label,
  value,
  options,
  onChange,
}: {
  id: string;
  label: string;
  value: string | undefined;
  options: string[];
  onChange: (value: string | undefined) => void;
}) {
  return (
    <div>
      <label htmlFor={id}>{label}</label>
      <select id={id} value={value ?? ""} onChange={(event) => onChange(event.target.value || undefined)}>
        <option value="">전체</option>
        {options.map((option) => (
          <option key={option} value={option}>
            {option}
          </option>
        ))}
      </select>
    </div>
  );
}

/** 고른 종목의 이름. 보유 중이면 응답에서 찾고, 보유가 없으면(결과 0건) 이름 없이 표시한다. */
function instrumentLabel(instrumentId: string, data: Awaited<ReturnType<typeof fetchAssets>> | undefined): string {
  if (instrumentId === "" || !data) {
    return "선택한 종목";
  }
  const row =
    data.items.find((item) => item.instrumentId === instrumentId) ??
    data.instruments.find((group) => group.instrumentId === instrumentId);
  return row ? assetName(row) : "선택한 종목";
}

function InstrumentFilter({
  instrumentId,
  instrumentLabel: label,
  query,
  onQuery,
  onPick,
}: {
  instrumentId: string;
  instrumentLabel: string;
  query: string;
  onQuery: (text: string) => void;
  onPick: (instrument: Instrument | null) => void;
}) {
  const results = useQuery({
    queryKey: ["instruments", query],
    queryFn: () => searchInstruments(query),
    enabled: instrumentId === "" && query.trim() !== "",
  });
  if (instrumentId !== "") {
    return (
      <span className="chip">
        종목: {label}{" "}
        <button type="button" className="link" aria-label="종목 필터 빼기" onClick={() => onPick(null)}>
          ×
        </button>
      </span>
    );
  }
  return (
    <div className="instrument-filter">
      <label htmlFor="asset-instrument-filter">종목</label>
      <input
        id="asset-instrument-filter"
        type="search"
        placeholder="종목명 · 코드"
        value={query}
        onChange={(event) => onQuery(event.target.value)}
      />
      {query.trim() !== "" && results.isError && (
        <span className="form-error" role="alert">
          {errorMessage(results.error)}
        </span>
      )}
      {query.trim() !== "" && results.data && (
        <ul className="choices" aria-label="종목 검색 결과">
          {results.data.length === 0 && <li className="muted">맞는 종목이 없습니다.</li>}
          {results.data.slice(0, 8).map((instrument) => (
            <li key={instrument.id}>
              <button type="button" className="link" onClick={() => onPick(instrument)}>
                {instrument.name} ({instrument.symbol} · {instrument.market})
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

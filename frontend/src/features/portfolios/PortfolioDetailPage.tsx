import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { type FormEvent, Fragment, useState } from "react";
import { Link, useNavigate, useParams } from "react-router";
import { listAccounts } from "../../api/ledger";
import {
  type Portfolio,
  type PortfolioDetail,
  type PortfolioItem,
  archivePortfolio,
  deletePortfolio,
  updatePortfolio,
} from "../../api/portfolios";
import { listPortfolioReports, reportListParams } from "../../api/reports";
import { Drift, ReturnRate } from "../../shared/Drift";
import { Modal } from "../../shared/Modal";
import { MarketBar, PRICED_DATA_KEY } from "../../shared/MarketBar";
import {
  CALCULATION_LABEL,
  DRIFT_LABEL,
  FRESHNESS_LABEL,
  formatDate,
  formatDateTime,
  formatDecimal, formatKrw,
  formatPct,
} from "../../shared/format";
import { errorMessage } from "../auth/formHelpers";
import { KindRow, securitiesFirst } from "../assets/AssetTable";
import { PortfolioShell, usePortfolio } from "./PortfolioShell";
import { ReturnsChart } from "./ReturnsChart";

/** 항목 이름: 종목이면 "이름 (심볼)", 현금이면 "현금 (통화)". 서버가 주는 목표 항목 이름과 같은 모양이다. */
export function itemLabel(item: Pick<PortfolioItem, "kind" | "name" | "symbol" | "currency">): string {
  if (item.kind === "CASH") {
    return `현금 (${item.currency ?? ""})`;
  }
  return item.name ? `${item.name} (${item.symbol ?? ""})` : "알 수 없는 종목";
}

/** S07 포트폴리오 상세: 현재/목표/이탈/허용, 품질 표시, 계좌 필터, 리포트 영역. */
export function PortfolioDetailPage() {
  const { portfolioId = "" } = useParams();
  return (
    <PortfolioShell portfolioId={portfolioId}>
      {(detail) => <Overview portfolioId={portfolioId} detail={detail} />}
    </PortfolioShell>
  );
}

function Overview({ portfolioId, detail }: { portfolioId: string; detail: PortfolioDetail }) {
  const [accountId, setAccountId] = useState("");
  const accounts = useQuery({ queryKey: ["accounts", "ACTIVE"], queryFn: () => listAccounts("ACTIVE") });
  const filtered = usePortfolio(portfolioId, accountId || undefined);
  // 계좌 필터는 목록만 바꾼다. 총액·비중은 필터와 무관하게 전체 기준이다.
  const shown = accountId && filtered.data ? filtered.data : detail;
  const rows = securitiesFirst(shown.items);
  const { portfolio } = detail;
  const valuation = portfolio.valuation;
  const accountIds = new Set(detail.holdings.map((holding) => holding.accountId));

  return (
    <>
      {portfolio.status !== "ARCHIVED" && <MarketBar scope="PORTFOLIO" targetId={portfolioId} />}
      {valuation.recalculationPending && portfolio.status !== "ARCHIVED" && (
        <p className="form-info" role="status">
          변경 내용을 평가에 반영하는 중입니다.
        </p>
      )}
      <section className="card" aria-label="평가 요약">
        <p className="summary-line">
          <span>
            총액(KRW){" "}
            <strong>
              {valuation.totalValueKrw === null
                ? CALCULATION_LABEL[valuation.calculationStatus]
                : formatKrw(valuation.totalValueKrw)}
            </strong>
          </span>
          {valuation.totalValueKrw === null && valuation.knownValueKrw !== null && (
            <span>가격을 아는 자산만 {formatKrw(valuation.knownValueKrw)}</span>
          )}
          {portfolio.currentPlan && (
            <span>
              허용 초과 {valuation.outOfBandCount} / {detail.items.length} 항목
            </span>
          )}
          <span>시세 {FRESHNESS_LABEL[valuation.freshness]}</span>
          {valuation.priceSource === "MOCK" && <span>모의 시세</span>}
        </p>
        <p className="summary-line">
          <span>
            수익률{" "}
            <strong>
              <ReturnRate value={valuation.returnPct} />
            </strong>
            {valuation.profitKrw !== null && ` (${/^(-|0원)/.test(formatKrw(valuation.profitKrw)) ? "" : "+"}${formatKrw(valuation.profitKrw)})`}
          </span>
          {detail.realizedProfitKrw != null && (
            <span>
              총 확정 손익{" "}
              <strong className={detail.realizedProfitKrw.startsWith("-") ? "dn" : Number(detail.realizedProfitKrw) > 0 ? "up" : undefined}>
                {`${/^(-|0원)/.test(formatKrw(detail.realizedProfitKrw)) ? "" : "+"}${formatKrw(detail.realizedProfitKrw)}`}
              </strong>
            </span>
          )}
        </p>
        <p className="muted">
          보유는 본인이 입력한 기록 기준입니다.
          {valuation.priceAsOfMin &&
            ` 가격 기준시각 ${formatDateTime(valuation.priceAsOfMin)} ~ ${formatDateTime(valuation.priceAsOfMax)}.`}
        </p>
        <p className="muted">
          수익률은 포트폴리오에 담은 단가 대비이며 현금, 환율 변동, 수수료·세금·배당, 이미 판 손익은 넣지 않습니다. 총 확정 손익은 판 수량 × (판 단가 − 그때의 평균 매입 단가)를 더한 값입니다.
          {valuation.returnExcludedCount > 0 && ` 단가를 모르거나 지원하지 않는 종목 ${valuation.returnExcludedCount}개는 뺐습니다.`}
        </p>
        {valuation.unknownAssetSlotIds.length > 0 && (
          <p className="form-error" role="alert">
            가격이나 환율이 없는 자산이 {valuation.unknownAssetSlotIds.length}개 있어 총액과 비중을 계산하지 않았습니다. 나머지만으로
            100%를 다시 맞추지 않습니다.
          </p>
        )}
        {valuation.excludedAssetSlotIds.length > 0 && (
          <p className="form-info" role="status">
            지원하지 않는 종목 {valuation.excludedAssetSlotIds.length}개 제외하고 계산했습니다.
          </p>
        )}
      </section>

      <ReturnsChart portfolioId={portfolioId} />

      <div className="toolbar">
        <label className="inline">
          계좌 필터
          <select value={accountId} onChange={(event) => setAccountId(event.target.value)}>
            <option value="">전체 구성</option>
            {(accounts.data ?? [])
              .filter((account) => accountIds.has(account.id))
              .map((account) => (
                <option key={account.id} value={account.id}>
                  {account.name}만
                </option>
              ))}
          </select>
        </label>
        {shown.partialView && <span className="hint">일부 구성 자산만 표시 중 (비중은 전체 기준)</span>}
      </div>

      {shown.items.length === 0 ? (
        <p className="empty">
          배정된 자산이 없습니다. <Link to={`/portfolios/${portfolioId}/allocations`}>종목 추가·배정하기</Link>
        </p>
      ) : (
        <div className="table-scroll">
          <table>
            <caption className="visually-hidden">구성 항목</caption>
            <thead>
              <tr>
                <th scope="col">구성 항목</th>
                <th scope="col" className="num">
                  평가액(KRW)
                </th>
                <th scope="col" className="num">
                  담은 단가
                </th>
                <th scope="col" className="num">
                  현재가
                </th>
                <th scope="col" className="num">
                  수익률
                </th>
                <th scope="col" className="num">
                  목표 %
                </th>
                <th scope="col" className="num">
                  현재 %
                </th>
                <th scope="col" className="num">
                  이탈 %p
                </th>
                <th scope="col" className="num">
                  허용 범위
                </th>
                <th scope="col">상태</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((item, index) => (
                <Fragment key={item.key}>
                <KindRow items={rows} index={index} columns={10} />
                <tr>
                  <th scope="row">{itemLabel(item)}</th>
                  <td className="num">{formatKrw(item.valueKrw)}</td>
                  <td className="num">{item.averageCost === null ? "–" : `${formatDecimal(item.averageCost, 2)} ${item.currency ?? ""}`}</td>
                  <td className="num">{item.price == null ? "–" : `${formatDecimal(item.price, 2)} ${item.currency ?? ""}`}</td>
                  <td className="num">
                    <ReturnRate value={item.returnPct} />
                  </td>
                  <td className="num">{formatPct(item.targetWeightPct)}</td>
                  <td className="num">{formatPct(item.currentWeightPct)}</td>
                  <td className="num">
                    <Drift value={item.driftPp} />
                  </td>
                  <td className="num">{item.tolerancePp === null ? "–" : `±${formatPct(item.tolerancePp)}%p`}</td>
                  <td>{portfolio.currentPlan ? DRIFT_LABEL[item.driftState] : "계획 없음"}</td>
                </tr>
                </Fragment>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <p className="muted">
        목표에 없는 보유는 목표 0, 목표만 있는 항목은 실제 0으로 봅니다. 이탈은 %p(퍼센트포인트)입니다. 수익률이 아닙니다.
      </p>

      <ReportsCard portfolioId={portfolioId} portfolio={portfolio} />
      {portfolio.status !== "ARCHIVED" && <Settings portfolio={portfolio} />}
      <DeletePortfolio portfolio={portfolio} />
    </>
  );
}

function ReportsCard({ portfolioId, portfolio }: { portfolioId: string; portfolio: Portfolio }) {
  const recent = useQuery({
    queryKey: ["reports", "portfolio", portfolioId, "recent"],
    queryFn: () => listPortfolioReports(portfolioId, { ...reportListParams(new URLSearchParams()), limit: 10 }),
  });
  const plan = portfolio.currentPlan;
  return (
    <section className="card" aria-label="리포트">
      <h2>리포트</h2>
      {plan ? (
        <p>
          <span className="muted">
            고정 · 투자 논리 · v{plan.versionNumber} · {formatDate(plan.effectiveFrom)} 발행 · 약 {plan.readingMinutes}분
          </span>
          <br />
          <Link to={`/portfolios/${portfolioId}/plans/${plan.versionNumber}/report`}>
            <strong>{plan.title}</strong>
          </Link>
          {plan.summary && (
            <>
              <br />
              {plan.summary}
            </>
          )}
        </p>
      ) : (
        <p>
          아직 발행한 투자 논리가 없습니다.{" "}
          {portfolio.status !== "ARCHIVED" && <Link to={`/portfolios/${portfolioId}/plan`}>리포트 작성</Link>}
        </p>
      )}
      <h3>최근 추가 리포트</h3>
      {recent.isError && (
        <p className="form-error" role="alert">
          {errorMessage(recent.error)}
        </p>
      )}
      {recent.data && recent.data.items.length === 0 && <p className="empty">추가 리포트가 없습니다.</p>}
      {recent.data && recent.data.items.length > 0 && (
        <ul>
          {recent.data.items.slice(0, 5).map((report) => (
            <li key={report.reportId}>
              <Link to={`/portfolios/${portfolioId}/reports/${report.reportId}`}>{report.title || "(제목 없음)"}</Link>{" "}
              <span className="muted">
                {report.tags.map((tag) => `#${tag.name}`).join(" ")}{" "}
                {report.latestRevisionNumber === null
                  ? "초안"
                  : `${formatDate(report.latestPublishedAt)} · r${report.latestRevisionNumber}`}
              </span>
            </li>
          ))}
        </ul>
      )}
      <p className="actions">
        {portfolio.status !== "ARCHIVED" && <Link to={`/portfolios/${portfolioId}/reports/new`}>+ 새 리포트</Link>}
        <Link to={`/portfolios/${portfolioId}/reports`}>전체 보기</Link>
      </p>
    </section>
  );
}

/** 이름을 다시 입력해야 지울 수 있다. 보관한 포트폴리오도 지울 수 있다. */
function DeletePortfolio({ portfolio }: { portfolio: Portfolio }) {
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const [open, setOpen] = useState(false);
  const [name, setName] = useState("");
  const remove = useMutation({
    mutationFn: () => deletePortfolio(portfolio, name),
    onSuccess: async () => {
      // 먼저 떠나야 지운 포트폴리오를 다시 읽지 않는다. 자산·리포트 목록도 바뀌므로 모두 새로 읽는다.
      await navigate("/portfolios");
      await queryClient.invalidateQueries();
    },
  });
  const close = () => {
    if (!remove.isPending) {
      setOpen(false);
      setName("");
      remove.reset();
    }
  };
  const submit = (event: FormEvent) => {
    event.preventDefault();
    remove.mutate();
  };
  return (
    <div className="actions">
      <button type="button" className="secondary danger" onClick={() => setOpen(true)}>
        포트폴리오 삭제
      </button>
      {open && (
        <Modal title="포트폴리오를 삭제하시겠습니까?" onClose={close}>
          <form onSubmit={submit}>
            <p>
              투자 논리와 계획 버전, 배정, 평가 이력, 점검 기록, 추가 리포트(공개 중인 것 포함)가 함께 지워집니다.{" "}
              <strong>되돌릴 수 없습니다.</strong>
            </p>
            <p>계좌와 거래, 보유 자산은 그대로 남고, 담긴 자산은 미배정이 됩니다.</p>
            <label className="confirm-name">
              확인을 위해 포트폴리오 이름을 그대로 입력해 주세요: <strong>{portfolio.name}</strong>
              <input value={name} onChange={(event) => setName(event.target.value)} autoComplete="off" autoFocus required />
            </label>
            {remove.isError && (
              <p className="form-error" role="alert">
                {errorMessage(remove.error)}
              </p>
            )}
            <div className="actions">
              <button type="button" className="secondary" disabled={remove.isPending} onClick={close}>
                취소
              </button>
              <button type="submit" className="danger" disabled={remove.isPending || name.trim() !== portfolio.name}>
                {remove.isPending ? "삭제하는 중…" : "삭제"}
              </button>
            </div>
          </form>
        </Modal>
      )}
    </div>
  );
}

function Settings({ portfolio }: { portfolio: Portfolio }) {
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const [name, setName] = useState(portfolio.name);
  const [description, setDescription] = useState(portfolio.description ?? "");
  const [confirming, setConfirming] = useState(false);
  const refresh = () => queryClient.invalidateQueries({ queryKey: PRICED_DATA_KEY });
  const rename = useMutation({
    mutationFn: () => updatePortfolio(portfolio, { name, description }),
    onSuccess: refresh,
  });
  const archive = useMutation({
    mutationFn: () => archivePortfolio(portfolio),
    onSuccess: async () => {
      await refresh();
      await navigate("/portfolios");
    },
  });
  const submit = (event: FormEvent) => {
    event.preventDefault();
    rename.mutate();
  };
  return (
    <details className="group">
      <summary>이름·설명 수정, 보관</summary>
      <form className="form-grid" onSubmit={submit} aria-label="이름·설명 수정">
        <label>
          이름
          <input value={name} onChange={(event) => setName(event.target.value)} maxLength={60} required />
        </label>
        <label>
          설명
          <input value={description} onChange={(event) => setDescription(event.target.value)} maxLength={500} />
        </label>
        <div className="actions">
          <button type="submit" disabled={rename.isPending}>
            저장
          </button>
        </div>
        <p className="hint">이름·설명을 바꿔도 계획 버전은 새로 생기지 않습니다.</p>
        {rename.isError && (
          <p className="form-error" role="alert">
            {errorMessage(rename.error)}
          </p>
        )}
      </form>
      {!confirming ? (
        <button type="button" className="secondary" onClick={() => setConfirming(true)}>
          보관…
        </button>
      ) : (
        <div className="card" role="alertdialog" aria-label="보관 확인">
          <p>
            보관하면 이 포트폴리오의 배정이 모두 끝나고 읽기 전용이 됩니다. <strong>되돌릴 수 없습니다.</strong> 거래 기록은
            지워지지 않습니다.
          </p>
          <div className="actions">
            <button type="button" className="secondary" onClick={() => setConfirming(false)}>
              취소
            </button>
            <button type="button" disabled={archive.isPending} onClick={() => archive.mutate()}>
              보관
            </button>
          </div>
          {archive.isError && (
            <p className="form-error" role="alert">
              {errorMessage(archive.error)}
            </p>
          )}
        </div>
      )}
    </details>
  );
}

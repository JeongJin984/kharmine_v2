import { useQuery } from "@tanstack/react-query";
import { type MouseEvent, useState } from "react";
import { Link } from "react-router";
import {
  type OwnedReturnPoint,
  type ReturnEvent,
  type ReturnInterval,
  type ReturnMarket,
  type ReturnPoint,
  type ReturnRange,
  fetchPortfolioReturns,
} from "../../api/portfolios";
import { ENTRY_TYPE_LABEL, formatDecimal } from "../../shared/format";
import { errorMessage } from "../auth/formHelpers";

type Measure = "RETURN" | "PROFIT" | "PRICE";
type Shape = "LINE" | "CANDLE";

const MEASURES: [Measure, string][] = [
  ["RETURN", "수익률"],
  ["PROFIT", "수익금"],
  ["PRICE", "기준가"],
];
const MARKETS: [ReturnMarket, string][] = [
  ["ALL", "종합"],
  ["KR", "국장"],
  ["US", "미장"],
];
const SHAPES: [Shape, string][] = [
  ["LINE", "종가형"],
  ["CANDLE", "캔들형"],
];
const INTERVALS: [ReturnInterval, string][] = [
  ["DAY", "일별"],
  ["WEEK", "주별"],
  ["MONTH", "월별"],
];
const RANGES: [ReturnRange, string][] = [
  ["ONE_MONTH", "1개월"],
  ["THREE_MONTHS", "3개월"],
  ["ONE_YEAR", "1년"],
  ["ALL", "전체"],
];

// 그림 좌표(viewBox). 값은 서버가 준 그대로 쓰고, 여기서는 위치만 정한다.
const W = 1000;
const LEFT = 76;
const RIGHT = 12;
const TOP = 22;
const LINE_H = 180;
const GAP = 30;
const BAR_H = 80;
const H = TOP + LINE_H + GAP + BAR_H + 24;

/** 부호를 붙인 수익률. 색만으로 오르내림을 알리지 않는다. */
export function signedPct(value: string): string {
  const text = formatDecimal(value, 2);
  return `${text.startsWith("-") || text === "0" ? "" : "+"}${text}%`;
}

/** 부호를 붙인 수익금. 원화는 원 단위, 그 밖의 통화는 소수 둘째 자리까지. */
export function signedAmount(value: string, currency: string): string {
  const text = formatDecimal(value, currency === "KRW" ? 0 : 2);
  const sign = text.startsWith("-") || text === "0" ? "" : "+";
  return currency === "KRW" ? `${sign}${text}원` : `${sign}${text} ${currency}`;
}

/** 메모 한 줄: 종목과 매수·매도 수량, 입금·출금 금액만. */
export function eventText(event: ReturnEvent): string {
  const label = ENTRY_TYPE_LABEL[event.type];
  if (event.type === "CASH_IN" || event.type === "CASH_OUT") {
    return `${label} ${formatDecimal(event.amount)}${event.currency === "KRW" ? "원" : ` ${event.currency ?? ""}`}`;
  }
  return `${event.name ?? event.symbol ?? "종목"} ${label} ${formatDecimal(event.quantity)}주`;
}

/** 그래프와 표가 그리는 한 점. 고른 값(수익률·수익금·기준가)에 맞춰 서버 응답에서 골라 담는다. */
interface Row {
  date: string;
  periodStart: string;
  /** 그 기간의 변화(아래 막대). */
  period: string;
  /** 그 날의 값(위 선, 캔들의 종가). */
  close: string;
  open: string | null;
  high: string | null;
  low: string | null;
  /** 수익금일 때만: 평가 손익과 누적 확정 손익. */
  unrealized: string | null;
  realized: string | null;
  events: ReturnEvent[];
  moreEventCount: number;
}

function transactionsLink(point: Row): string {
  const first = point.events[0]?.tradeDate ?? point.periodStart;
  return `/transactions?from=${first < point.periodStart ? first : point.periodStart}&to=${point.date}`;
}

function dateLabel(date: string, interval: ReturnInterval): string {
  return interval === "MONTH" ? date.slice(2, 7) : date.slice(5);
}

/** 고른 값의 글자 표기. */
interface Series {
  text: (value: string) => string;
  /** 아래 막대(그 기간의 변화)의 표기. */
  periodText: (value: string) => string;
  /** 축 눈금: 좁은 자리에 맞춘 짧은 표기. */
  axis: (value: number) => string;
  periodAxis: (value: number) => string;
  name: string;
  periodName: string;
}

function compact(value: number, currency: string): string {
  const sign = value > 0 ? "+" : value < 0 ? "-" : "";
  const size = Math.abs(value);
  if (currency !== "KRW") {
    return `${sign}${size.toLocaleString("en-US", { maximumFractionDigits: 2 })}`;
  }
  if (size >= 100_000_000) {
    return `${sign}${(size / 100_000_000).toLocaleString("en-US", { maximumFractionDigits: 2 })}억`;
  }
  if (size >= 10_000) {
    return `${sign}${(size / 10_000).toLocaleString("en-US", { maximumFractionDigits: 1 })}만`;
  }
  return `${sign}${size.toLocaleString("en-US", { maximumFractionDigits: 0 })}`;
}

/** 변화량(%p). 수익률이 그 기간에 몇 %p 움직였는지. */
export function signedPp(value: string): string {
  return signedPct(value) + "p";
}

function seriesOf(measure: Measure, currency: string): Series {
  if (measure === "PROFIT") {
    const text = (value: string) => signedAmount(value, currency);
    const axis = (value: number) => compact(value, currency);
    return { text, periodText: text, axis, periodAxis: axis, name: "수익금", periodName: "기간별 수익금 변화" };
  }
  const axis = (value: number) => signedPct(String(value));
  return measure === "RETURN"
    ? { text: signedPct, periodText: signedPp, axis, periodAxis: (value) => signedPp(String(value)), name: "수익률", periodName: "기간별 수익률 변화(%p)" }
    : { text: signedPct, periodText: signedPct, axis, periodAxis: axis, name: "기준가", periodName: "기간별 수익률" };
}

function rowsOf(measure: Measure, points: ReturnPoint[], ownPoints: OwnedReturnPoint[]): Row[] {
  if (measure === "PRICE") {
    return points.map((point) => ({
      date: point.date, periodStart: point.periodStart, period: point.returnPct, close: point.cumulativeReturnPct,
      open: point.openPct, high: point.highPct, low: point.lowPct, unrealized: null, realized: null,
      events: point.events, moreEventCount: point.moreEventCount,
    }));
  }
  return ownPoints.map((point) => ({
    date: point.date, periodStart: point.periodStart,
    period: measure === "PROFIT" ? point.profitChange : point.returnChangePp,
    close: measure === "PROFIT" ? point.profit : point.returnPct,
    open: null, high: null, low: null,
    unrealized: measure === "PROFIT" ? point.unrealizedProfit : null,
    realized: measure === "PROFIT" ? point.realizedProfit : null,
    events: point.events, moreEventCount: point.moreEventCount,
  }));
}

/** 눈금: 0을 포함하고 다섯 줄 안쪽이 되도록 1·2·5 × 10ⁿ 간격을 고른다. */
function ticks(low: number, high: number): number[] {
  const rough = (high - low || 1) / 5;
  const power = 10 ** Math.floor(Math.log10(rough));
  const step = ([1, 2, 5, 10].find((unit) => unit * power >= rough) ?? 10) * power;
  const result: number[] = [];
  for (let value = Math.floor(low / step) * step; value <= high + step / 2; value += step) {
    result.push(Number(value.toPrecision(12)));
  }
  return result;
}

/**
 * S07 수익률 그래프. 포트폴리오를 "ETF를 샀다"는 관점으로 본다. 값은 수익률(매입가 기준)·수익금(평가 손익 + 확정 손익)·
 * 기준가(가격 흐름, 캔들형 가능) 가운데 고르고, 종합·국장·미장을 골라 본다. 위는 그날의 값, 아래는 기간별 변화. 커서를 올리면 그 날짜의 값을 적은 메모가 따라다니고, 매매·입출금이 있는 날의 점을 누르면
 * 거래내역 링크가 있는 메모가 고정된다.
 */
export function ReturnsChart({ portfolioId }: { portfolioId: string }) {
  const [measure, setMeasure] = useState<Measure>("RETURN");
  const [interval, setInterval] = useState<ReturnInterval>("DAY");
  const [range, setRange] = useState<ReturnRange>("THREE_MONTHS");
  const [market, setMarket] = useState<ReturnMarket>("ALL");
  const [chosenShape, setShape] = useState<Shape>("LINE");
  const [asTable, setAsTable] = useState(false);
  const [pinned, setPinned] = useState<string | null>(null);
  const returns = useQuery({
    queryKey: ["portfolio-returns", portfolioId, interval, range, market],
    queryFn: () => fetchPortfolioReturns(portfolioId, interval, range, market),
  });
  const currency = returns.data?.profitCurrency ?? "KRW";
  const series = seriesOf(measure, currency);
  const pricePoints = returns.data?.points ?? [];
  const points = rowsOf(measure, pricePoints, returns.data?.ownPoints ?? []);
  // 시가·고가·저가는 가격의 개념이라 캔들형은 기준가에서만 쓴다.
  const shape: Shape = measure === "PRICE" ? chosenShape : "LINE";

  return (
    <section className="card returns" aria-label="수익률">
      <div className="returns-head">
        <h2>수익률·수익금</h2>
        {returns.data?.priceSource === "MOCK" && <span className="badge warning">모의 종가</span>}
        <span className="returns-spacer" />
        <Choice label="값" value={measure} options={MEASURES} onChange={setMeasure} />
        <Choice label="시장" value={market} options={MARKETS} onChange={setMarket} />
        <Choice label="모양" value={shape} options={SHAPES} onChange={setShape} disabled={measure !== "PRICE"} />
        <div className="tabs" role="tablist" aria-label="수익률 단위">
          {INTERVALS.map(([value, label]) => (
            <button key={value} type="button" role="tab" aria-selected={interval === value} onClick={() => setInterval(value)}>
              {label}
            </button>
          ))}
        </div>
        <Choice label="기간" value={range} options={RANGES} onChange={setRange} />
      </div>

      {returns.isError && <p className="form-error">{errorMessage(returns.error)}</p>}
      {returns.isPending && <p className="muted">수익률을 불러오는 중…</p>}
      {returns.data && points.length === 0 && (
        <p className="empty">
          {measure !== "PRICE" && pricePoints.length > 0
            ? "산 단가를 아는 보유분이 없어 매입가 기준 값을 계산할 수 없습니다. 값을 기준가로 바꾸면 가격 흐름을 볼 수 있습니다."
            : market === "ALL"
              ? "아직 그릴 수익률이 없습니다. 자산을 담은 뒤 그 거래일의 종가가 들어오면 표시됩니다."
              : `${market === "KR" ? "국내" : "미국"} 종목의 수익률이 아직 없습니다. 그 시장 종목을 담은 뒤 종가가 들어오면 표시됩니다.`}
        </p>
      )}

      {points.length > 0 && (
        <>
          <ul className="returns-legend">
            <li>
              <span className={shape === "LINE" ? "swatch line" : "swatch candle"} /> {series.name}
              {shape === "CANDLE" && " (시가·고가·저가·종가)"}
              {measure === "PRICE" ? " · 조회 구간 첫 날 = 0%" : measure === "RETURN" ? " · 매입가 대비" : " · 평가 손익 + 확정 손익"}
            </li>
            <li>
              <span className="swatch up" /> 오른 기간
            </li>
            <li>
              <span className="swatch down" /> 내린 기간
            </li>
            <li>
              <span className="swatch dot" /> 매매·입출금이 있는 날
            </li>
            <li className="returns-toggle">
              <button type="button" className="link" aria-pressed={asTable} onClick={() => setAsTable(!asTable)}>
                {asTable ? "그래프로 보기" : "표로 보기"}
              </button>
            </li>
          </ul>
          {asTable ? (
            <ReturnsTable points={points} series={series} measure={measure} />
          ) : (
            <Plot points={points} series={series} interval={interval} shape={shape} pinned={pinned} onPin={setPinned} />
          )}
        </>
      )}

      {returns.data && returns.data.excludedInstrumentCount > 0 && (
        <p className="hint">
          종가를 받지 못했거나, 산 단가를 모르거나, 지원하지 않는 종목 {returns.data.excludedInstrumentCount}개는 빼고 계산했습니다.
        </p>
      )}
      <p className="hint">
        {market === "ALL"
          ? "종합은 국내·미국 장이 모두 끝난 전날까지 표시합니다."
          : market === "KR"
            ? "국장은 국내 종목만으로 계산하고, 국내 장이 끝난 날까지 표시합니다."
            : "미장은 미국 종목만으로 계산하고, 미국 장이 끝난 날까지 표시합니다."}
        {measure === "PROFIT" &&
          (market === "US"
            ? " 수익금은 달러 기준입니다."
            : market === "ALL"
              ? " 수익금은 원화 기준이고, 외화 종목은 지금 환율로 바꿉니다."
              : " 수익금은 원화 기준입니다.")}
        {shape === "CANDLE" && " 캔들의 고가·저가는 종목별 고가·저가를 합친 값이라 포트폴리오의 실제 장중 고저와 다를 수 있습니다."}
      </p>
      <p className="hint">
        {measure === "RETURN" &&
          "수익률은 그날 종가를 평균 매입 단가와 견준 값입니다. 비싸게 더 사면 내려갑니다. 실제로 번 금액은 값을 수익금으로 바꿔 보세요."}
        {measure === "PROFIT" &&
          "수익금은 그날 종가로 본 평가 손익에, 지금까지 팔아서 확정한 손익(판 단가 − 그때의 평균 매입 단가)을 더한 값입니다."}
        {measure === "PRICE" &&
          "기준가는 앞 날 들고 있던 종목이 그날 종가로 얼마나 변했는지를 이어 붙인 가격 흐름입니다. 입금·출금·매수·매도의 영향을 받지 않습니다."}{" "}
        종가 기준입니다(국내 15:30 한국 시각, 미국 16:00 미 동부 시각. 미국 종가는 미국 거래일 날짜). 현금, 환율 변동,
        수수료·세금·배당은 넣지 않습니다.
      </p>
    </section>
  );
}

function Choice<T extends string>({
  label,
  value,
  options,
  onChange,
  disabled = false,
}: {
  label: string;
  value: T;
  options: [T, string][];
  onChange: (value: T) => void;
  disabled?: boolean;
}) {
  return (
    <label className="inline">
      {label}
      <select value={value} disabled={disabled} onChange={(event) => onChange(event.target.value as T)}>
        {options.map(([option, text]) => (
          <option key={option} value={option}>
            {text}
          </option>
        ))}
      </select>
    </label>
  );
}

function Plot({
  points,
  series,
  interval,
  shape,
  pinned,
  onPin,
}: {
  points: Row[];
  series: Series;
  interval: ReturnInterval;
  shape: Shape;
  pinned: string | null;
  onPin: (date: string | null) => void;
}) {
  const [hover, setHover] = useState<{ index: number; left: number; top: number; flip: boolean; above: boolean } | null>(null);
  const closes = points.map((point) => Number(point.close));
  const period = points.map((point) => Number(point.period));
  const candle = shape === "CANDLE";
  const lows = candle ? points.map((point) => Number(point.low ?? point.close)) : closes;
  const highs = candle ? points.map((point) => Number(point.high ?? point.close)) : closes;
  const marks = ticks(Math.min(0, ...lows), Math.max(0, ...highs));
  const low = marks[0] ?? 0;
  const high = marks[marks.length - 1] ?? 1;
  const peak = Math.max(...period.map(Math.abs)) || 1;
  const slot = (W - LEFT - RIGHT) / points.length;
  const x = (index: number) => LEFT + slot * (index + 0.5);
  const y = (value: number) => TOP + LINE_H * (1 - (value - low) / (high - low || 1));
  const base = TOP + LINE_H + GAP + BAR_H / 2;
  const barWidth = Math.max(2, Math.min(22, slot - 4));
  const every = Math.ceil(points.length / 10);
  const last = points[points.length - 1];
  const hovered = hover ? points[hover.index] : undefined;

  const follow = (event: MouseEvent<HTMLDivElement>) => {
    const box = event.currentTarget.getBoundingClientRect();
    const left = event.clientX - box.left;
    const top = event.clientY - box.top;
    const index = Math.min(points.length - 1, Math.max(0, Math.floor(((left / box.width) * W - LEFT) / slot)));
    // 메모가 그래프 밖으로 밀려나 스크롤이 생기지 않도록, 오른쪽·아래쪽에서는 커서의 반대편에 둔다.
    setHover({ index, left, top, flip: left > box.width * 0.6, above: top > box.height * 0.5 });
  };

  return (
    <div className="returns-plot" onMouseMove={follow} onMouseLeave={() => setHover(null)}>
      <svg viewBox={`0 0 ${W} ${H}`} role="img" aria-label={`${series.name} ${last ? series.text(last.close) : ""}`}>
        {marks.map((mark) => (
          <g key={mark}>
            <line x1={LEFT} x2={W - RIGHT} y1={y(mark)} y2={y(mark)} className={mark === 0 ? "zero" : "grid"} />
            <text x={LEFT - 8} y={y(mark) + 4} textAnchor="end">
              {series.axis(mark)}
            </text>
          </g>
        ))}
        <text x={LEFT} y={TOP + LINE_H + GAP - 10}>
          {series.periodName}
        </text>
        <line x1={LEFT} x2={W - RIGHT} y1={base} y2={base} className="axis" />
        <text x={LEFT - 8} y={base - BAR_H / 2 + 10} textAnchor="end">
          {series.periodAxis(peak)}
        </text>
        <text x={LEFT - 8} y={base + BAR_H / 2} textAnchor="end">
          {series.periodAxis(-peak)}
        </text>
        {hover && <line className="guide" x1={x(hover.index)} x2={x(hover.index)} y1={TOP} y2={base + BAR_H / 2} />}
        {points.map((point, index) => {
          const value = period[index] ?? 0;
          const height = Math.max(1, (BAR_H / 2 - 2) * (Math.abs(value) / peak));
          return (
            <rect
              key={point.date}
              x={x(index) - barWidth / 2}
              y={value >= 0 ? base - 1 - height : base + 1}
              width={barWidth}
              height={height}
              rx={2}
              className={value >= 0 ? "bar up" : "bar down"}
            />
          );
        })}
        {candle ? (
          points.map((point, index) => {
            const close = closes[index] ?? 0;
            const open = Number(point.open ?? point.close);
            const top = y(Math.max(open, close));
            return (
              <g key={point.date} className={close >= open ? "candle up" : "candle down"}>
                <line x1={x(index)} x2={x(index)} y1={y(highs[index] ?? close)} y2={y(lows[index] ?? close)} />
                <rect x={x(index) - barWidth / 2} y={top} width={barWidth} height={Math.max(1, y(Math.min(open, close)) - top)} />
              </g>
            );
          })
        ) : (
          <polyline className="cumulative" points={closes.map((value, index) => `${x(index)},${y(value)}`).join(" ")} />
        )}
        {points.map(
          (point, index) =>
            (index % every === 0 || index === points.length - 1) && (
              <text key={point.date} x={x(index)} y={H - 6} textAnchor="middle">
                {dateLabel(point.date, interval)}
              </text>
            ),
        )}
      </svg>
      {points.map((point, index) => {
        if (point.events.length === 0) {
          return null;
        }
        return (
          <div
            key={point.date}
            className={`returns-mark${pinned === point.date ? " pinned" : ""}`}
            style={{ left: `${(x(index) / W) * 100}%`, top: `${(y(closes[index] ?? 0) / H) * 100}%` }}
          >
            <button
              type="button"
              aria-expanded={pinned === point.date}
              aria-label={`${point.date} 매매·입출금 ${point.events.length + point.moreEventCount}건`}
              onClick={() => onPin(pinned === point.date ? null : point.date)}
            />
            <div className={`returns-memo${index > points.length * 0.6 ? " left" : ""}`} role="note">
              <b>{point.date}</b>
              <EventList point={point} />
              <Link to={transactionsLink(point)}>거래내역 보기 →</Link>
            </div>
          </div>
        );
      })}
      {hover && hovered && (
        <div
          className="returns-tip"
          role="tooltip"
          style={{
            ...(hover.flip ? { right: `calc(100% - ${hover.left - 14}px)` } : { left: hover.left + 14 }),
            ...(hover.above ? { bottom: `calc(100% - ${hover.top - 14}px)` } : { top: hover.top + 14 }),
          }}
        >
          <b>{hovered.date}</b>
          {candle && hovered.open !== null && hovered.high !== null && hovered.low !== null ? (
            <>
              시 {series.text(hovered.open)} · 고 {series.text(hovered.high)}
              <br />저 {series.text(hovered.low)} · 종 {series.text(hovered.close)}
            </>
          ) : (
            <>
              {series.name} {series.text(hovered.close)}
            </>
          )}
          {hovered.unrealized !== null && hovered.realized !== null && (
            <>
              <br />
              평가 손익 {series.text(hovered.unrealized)}
              <br />
              확정 손익 {series.text(hovered.realized)}
            </>
          )}
          <br />
          기간 변화 {series.periodText(hovered.period)}
          {hovered.events.length > 0 && <EventList point={hovered} />}
        </div>
      )}
    </div>
  );
}

function EventList({ point }: { point: Row }) {
  return (
    <ul>
      {point.events.map((event, order) => (
        <li key={order}>{eventText(event)}</li>
      ))}
      {point.moreEventCount > 0 && <li>외 {point.moreEventCount}건</li>}
    </ul>
  );
}

function ReturnsTable({ points, series, measure }: { points: Row[]; series: Series; measure: Measure }) {
  return (
    <div className="table-scroll">
      <table>
        <thead>
          <tr>
            <th scope="col">날짜</th>
            <th scope="col" className="num">
              {series.name}
            </th>
            <th scope="col" className="num">
              기간 변화
            </th>
            {measure === "PRICE" && (
              <>
                <th scope="col" className="num">
                  시가
                </th>
                <th scope="col" className="num">
                  고가
                </th>
                <th scope="col" className="num">
                  저가
                </th>
              </>
            )}
            {measure === "PROFIT" && (
              <>
                <th scope="col" className="num">
                  평가 손익
                </th>
                <th scope="col" className="num">
                  확정 손익
                </th>
              </>
            )}
            <th scope="col">매매·입출금</th>
          </tr>
        </thead>
        <tbody>
          {[...points].reverse().map((point) => (
            <tr key={point.date}>
              <td>{point.date}</td>
              <td className="num">{series.text(point.close)}</td>
              <td className="num">{series.periodText(point.period)}</td>
              {measure === "PRICE" && (
                <>
                  <td className="num">{point.open === null ? "–" : series.text(point.open)}</td>
                  <td className="num">{point.high === null ? "–" : series.text(point.high)}</td>
                  <td className="num">{point.low === null ? "–" : series.text(point.low)}</td>
                </>
              )}
              {measure === "PROFIT" && (
                <>
                  <td className="num">{point.unrealized === null ? "–" : series.text(point.unrealized)}</td>
                  <td className="num">{point.realized === null ? "–" : series.text(point.realized)}</td>
                </>
              )}
              <td>
                {point.events.length === 0 ? (
                  "–"
                ) : (
                  <>
                    {point.events.map(eventText).join(", ")}
                    {point.moreEventCount > 0 && ` 외 ${point.moreEventCount}건`} · <Link to={transactionsLink(point)}>거래내역 보기</Link>
                  </>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

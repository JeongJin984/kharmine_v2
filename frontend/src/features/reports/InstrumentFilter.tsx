import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { type Instrument, searchInstruments } from "../../api/ledger";

/** 종목을 찾아 골라 거른다. 고른 종목의 이름을 모르면(주소로 바로 연 경우) 이름 없이 알린다. */
export function InstrumentFilter({
  label = "관련 종목으로 거르기",
  instrumentId,
  instrumentName = null,
  onChange,
}: {
  label?: string;
  instrumentId: string | null;
  instrumentName?: string | null;
  onChange: (id: string | null) => void;
}) {
  const [query, setQuery] = useState("");
  const [picked, setPicked] = useState<Instrument | null>(null);
  const results = useQuery({
    queryKey: ["instruments", query],
    queryFn: () => searchInstruments(query),
    enabled: query.trim() !== "",
  });
  if (instrumentId) {
    const name = instrumentName ?? (picked?.id === instrumentId ? picked.name : null);
    return (
      <span className="chip">
        {name === null ? "관련 종목으로 거르는 중" : `종목: ${name}`}{" "}
        <button type="button" className="link" aria-label="관련 종목 필터 빼기" onClick={() => onChange(null)}>
          ×
        </button>
      </span>
    );
  }
  const pick = (instrument: Instrument) => {
    setPicked(instrument);
    onChange(instrument.id);
    setQuery("");
  };
  return (
    <span className="inline">
      <input aria-label={label} placeholder="종목명 · 코드" value={query} onChange={(event) => setQuery(event.target.value)} />
      {results.data && query.trim() !== "" && (
        <ul className="choices">
          {results.data.slice(0, 6).map((instrument) => (
            <li key={instrument.id}>
              <button type="button" className="link" onClick={() => pick(instrument)}>
                {instrument.name} ({instrument.symbol})
              </button>
            </li>
          ))}
        </ul>
      )}
    </span>
  );
}

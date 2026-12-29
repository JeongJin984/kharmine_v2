import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { type AiKeyCreated, createAiKey, deleteAiKey, listAiKeys, reauthenticate } from "../../api/auth";
import { errorMessage } from "../auth/formHelpers";
import { SettingsTabs } from "./SettingsTabs";

const AI_KEYS_QUERY_KEY = ["me", "ai-keys"] as const;

function formatTime(iso: string): string {
  return new Date(iso).toLocaleString("ko-KR", { dateStyle: "medium", timeStyle: "short" });
}

/** S24 설정 › AI 연결: 내 AI 앱이 쓸 키를 만들고 지운다 (SPEC 11.1). */
export function AiSettingsPage() {
  const [created, setCreated] = useState<AiKeyCreated | null>(null);
  return (
    <main>
      <h1>AI 연결</h1>
      <SettingsTabs />
      <p>쓰고 있는 AI 앱에 말로 설명하면, AI가 가상 계좌와 포트폴리오를 만들고 정리해 줍니다.</p>
      <ul>
        <li>
          <strong>가상</strong> 계좌·거래·자산·포트폴리오와 리포트 초안은 AI가 보고, 만들고, 고치고, 지울 수 있습니다. 지운 계좌와
          리포트, 보관한 포트폴리오는 되돌릴 수 없습니다.
        </li>
        <li>
          <strong>실물</strong> 계좌와 자산, 실물 자산이 담긴 적이 있는 포트폴리오는 AI가 볼 수도 바꿀 수도 없습니다. 아직 자산을 담지
          않은 포트폴리오는 볼 수 있습니다.
        </li>
        <li>계획과 리포트의 발행, 다른 회원에게 공개는 AI가 할 수 없습니다. 초안을 읽고 직접 합니다.</li>
        <li>
          AI에게 한 말과 가상 자산의 수량·금액·수익률, 계획과 리포트 초안은 그 AI 회사로 전달됩니다. 실물 자산은 전달되지 않습니다.
        </li>
      </ul>
      {created ? <NewKey created={created} onClose={() => setCreated(null)} /> : <CreateKey onCreated={setCreated} />}
      <KeyList />
    </main>
  );
}

function CreateKey({ onCreated }: { onCreated: (created: AiKeyCreated) => void }) {
  const queryClient = useQueryClient();
  const [name, setName] = useState("");
  const [password, setPassword] = useState("");
  const create = useMutation({
    mutationFn: async () => {
      await reauthenticate(password);
      return createAiKey(name.trim());
    },
    // 키 원문을 요청 기록에 남겨 두지 않는다.
    gcTime: 0,
    onSuccess: async (result) => {
      onCreated(result);
      await queryClient.invalidateQueries({ queryKey: AI_KEYS_QUERY_KEY });
    },
  });
  function onSubmit(event: FormEvent) {
    event.preventDefault();
    create.mutate();
  }
  return (
    <section aria-labelledby="ai-key-new-heading">
      <h2 id="ai-key-new-heading">연결 키 만들기</h2>
      <form onSubmit={onSubmit} noValidate className="narrow" aria-label="연결 키 만들기">
        <label htmlFor="ai-key-name">이름 (예: 노트북 Claude)</label>
        <input id="ai-key-name" maxLength={40} value={name} onChange={(event) => setName(event.target.value)} />
        <label htmlFor="ai-key-password">비밀번호 재확인</label>
        <input
          id="ai-key-password"
          type="password"
          autoComplete="current-password"
          value={password}
          onChange={(event) => setPassword(event.target.value)}
        />
        {create.isError && (
          <p className="form-error" role="alert">
            {errorMessage(create.error)}
          </p>
        )}
        <button type="submit" disabled={create.isPending || name.trim() === "" || password === ""}>
          {create.isPending ? "만드는 중…" : "키 만들기"}
        </button>
      </form>
    </section>
  );
}

/** 만든 직후 한 번만 보인다. 화면을 떠나면 다시 볼 수 없다. */
function NewKey({ created, onClose }: { created: AiKeyCreated; onClose: () => void }) {
  const url = `${window.location.origin}/mcp`;
  return (
    <section aria-labelledby="ai-key-created-heading">
      <h2 id="ai-key-created-heading">키를 만들었습니다</h2>
      <p className="form-info" role="status">
        이 키는 지금만 볼 수 있습니다. AI 앱에 넣은 뒤 닫아 주세요. 다른 사람에게 보여 주지 마세요.
      </p>
      <CopyField label="연결 키" value={created.key} />
      <CopyField label="주소" value={url} />
      <CopyField
        label="Claude Code에서 연결하는 명령 (터미널에 붙여 넣기)"
        value={`claude mcp add --transport http kharmine ${url} --header "Authorization: Bearer ${created.key}"`}
      />
      <p className="hint">
        다른 AI 앱은 MCP 서버(HTTP) 추가에서 주소를 넣고, Authorization 헤더에 &quot;Bearer 연결 키&quot;를 넣습니다.
      </p>
      <button type="button" onClick={onClose}>
        키를 옮겼습니다. 닫기
      </button>
    </section>
  );
}

function CopyField({ label, value }: { label: string; value: string }) {
  const [state, setState] = useState<"IDLE" | "COPIED" | "FAILED">("IDLE");
  async function copy() {
    try {
      await navigator.clipboard.writeText(value);
      setState("COPIED");
    } catch {
      setState("FAILED");
    }
  }
  return (
    <div className="copy-field">
      <label>
        {label}
        <input readOnly value={value} onFocus={(event) => event.target.select()} />
      </label>
      <button type="button" className="secondary" onClick={() => void copy()} aria-label={`${label} 복사`}>
        {state === "COPIED" ? "복사됨" : "복사"}
      </button>
      {state === "FAILED" && <p role="alert">복사하지 못했습니다. 칸을 눌러 직접 복사해 주세요.</p>}
    </div>
  );
}

function KeyList() {
  const queryClient = useQueryClient();
  const keys = useQuery({ queryKey: AI_KEYS_QUERY_KEY, queryFn: listAiKeys });
  const remove = useMutation({
    mutationFn: deleteAiKey,
    onSuccess: () => queryClient.invalidateQueries({ queryKey: AI_KEYS_QUERY_KEY }),
  });
  return (
    <section aria-labelledby="ai-keys-heading">
      <h2 id="ai-keys-heading">만든 키</h2>
      <p className="hint">5개까지 만들 수 있고, 90일 뒤에 만료됩니다. 지우면 그 AI 앱은 바로 연결이 끊깁니다.</p>
      {keys.isPending && <p role="status">불러오는 중…</p>}
      {keys.isError && (
        <p className="form-error" role="alert">
          {errorMessage(keys.error)}{" "}
          <button type="button" className="link" onClick={() => void keys.refetch()}>
            다시 시도
          </button>
        </p>
      )}
      {remove.isError && (
        <p className="form-error" role="alert">
          {errorMessage(remove.error)}
        </p>
      )}
      {keys.data?.length === 0 && <p className="empty">아직 만든 키가 없습니다.</p>}
      {keys.data && keys.data.length > 0 && (
        <div className="table-scroll">
          <table>
            <thead>
              <tr>
                <th scope="col">이름</th>
                <th scope="col">끝 4자</th>
                <th scope="col">마지막 사용</th>
                <th scope="col">만료</th>
                <th scope="col">
                  <span className="visually-hidden">동작</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {keys.data.map((key) => (
                <tr key={key.id}>
                  <th scope="row">{key.name}</th>
                  <td>…{key.hint}</td>
                  <td>{key.lastUsedAt ? formatTime(key.lastUsedAt) : "아직 없음"}</td>
                  <td>
                    {formatTime(key.expiresAt)}
                    {new Date(key.expiresAt).getTime() <= Date.now() && " (만료됨)"}
                  </td>
                  <td>
                    <button
                      type="button"
                      className="secondary"
                      aria-label={`${key.name} 키 지우기`}
                      disabled={remove.isPending}
                      onClick={() => remove.mutate(key.id)}
                    >
                      지우기
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { changeNickname } from "../../api/auth";
import { type BadgePreferences, fetchBadgePreferences, listBlocks, saveBadgePreferences, unblockUser } from "../../api/community";
import { fetchAssets } from "../../api/ledger";
import { formatDate } from "../../shared/format";
import { NICKNAME_MAX, NICKNAME_MIN, errorMessage } from "../auth/formHelpers";
import { ME_QUERY_KEY, useMe } from "../auth/useMe";
import { SettingsTabs } from "./SettingsTabs";

/** S13 설정 › 프로필: 닉네임, 보유 라벨 공개(기본 꺼짐), 종목별 숨김, 차단한 사용자. */
export function ProfileSettingsPage() {
  const me = useMe();
  const preferences = useQuery({ queryKey: ["badge-preferences"], queryFn: fetchBadgePreferences });
  return (
    <main>
      <h1>프로필</h1>
      <SettingsTabs />
      {me.data && <NicknameForm key={me.data.version} nickname={me.data.nickname} version={me.data.version} />}
      <p className="muted">커뮤니티에서는 닉네임만 보입니다. 로그인 이메일은 다른 사용자에게 보이지 않습니다.</p>

      <section aria-label="보유 라벨 공개">
        <h2>보유 라벨 공개</h2>
        {preferences.isPending && <p role="status">불러오는 중…</p>}
        {preferences.isError && (
          <p className="form-error" role="alert">
            {errorMessage(preferences.error)}{" "}
            <button type="button" className="link" onClick={() => void preferences.refetch()}>
              다시 시도
            </button>
          </p>
        )}
        {preferences.data && <BadgeForm preferences={preferences.data} />}
      </section>

      <Blocks />
    </main>
  );
}

function NicknameForm({ nickname, version }: { nickname: string; version: number }) {
  const queryClient = useQueryClient();
  const [value, setValue] = useState(nickname);
  const save = useMutation({
    mutationFn: () => changeNickname(value.trim(), version),
    onSuccess: (me) => queryClient.setQueryData(ME_QUERY_KEY, me),
  });
  const submit = (event: FormEvent) => {
    event.preventDefault();
    save.mutate();
  };
  return (
    <form onSubmit={submit} noValidate className="narrow" aria-label="닉네임">
      <label htmlFor="profile-nickname">
        닉네임 ({NICKNAME_MIN}~{NICKNAME_MAX}자)
      </label>
      <input id="profile-nickname" value={value} maxLength={NICKNAME_MAX} onChange={(event) => setValue(event.target.value)} />
      {save.isError && (
        <p className="form-error" role="alert">
          {errorMessage(save.error)}
        </p>
      )}
      <button type="submit" disabled={save.isPending || value.trim() === nickname || value.trim().length < NICKNAME_MIN}>
        닉네임 변경
      </button>
    </form>
  );
}

function BadgeForm({ preferences }: { preferences: BadgePreferences }) {
  const queryClient = useQueryClient();
  // 마지막으로 저장된 설정(버전). 저장할 때마다 여기만 바꾸고 폼은 다시 열지 않는다.
  const [current, setCurrent] = useState(preferences);
  const [enabled, setEnabled] = useState(preferences.enabled);
  const [hidden, setHidden] = useState<string[]>(preferences.hiddenInstrumentIds);
  // 숨길 종목은 내가 가진 종목 중에서 고른다.
  const assets = useQuery({ queryKey: ["assets", "INSTRUMENT", "badges"], queryFn: () => fetchAssets({ view: "INSTRUMENT" }) });
  const save = useMutation({
    mutationFn: () => saveBadgePreferences(current, { enabled, hiddenInstrumentIds: hidden }),
    onSuccess: (saved) => {
      setCurrent(saved);
      queryClient.setQueryData(["badge-preferences"], saved);
    },
  });
  const submit = (event: FormEvent) => {
    event.preventDefault();
    save.mutate();
  };
  const held = (assets.data?.instruments ?? []).filter((group) => group.kind === "SECURITY" && group.instrumentId !== null);
  const toggle = (instrumentId: string) =>
    setHidden((current) => (current.includes(instrumentId) ? current.filter((id) => id !== instrumentId) : [...current, instrumentId]));

  return (
    <form className="card" onSubmit={submit} aria-label="보유 라벨 공개 설정">
      <label className="inline">
        <input type="checkbox" checked={enabled} onChange={(event) => setEnabled(event.target.checked)} /> 종목을 단 글에서 내 보유 라벨 공개
        (기본 꺼짐)
      </label>
      <p className="hint">
        켜면 종목을 단 내 글과, 종목을 단 글에 쓴 내 댓글에 그 종목의 라벨이 붙습니다: &ldquo;보유 중(본인 입력)&rdquo;, 그 종목이 내 전체 자산의 20% 이상이면
        &ldquo;고비중(본인 입력 기준)&rdquo;. 내가 직접 입력한 기록으로 계산한 것이며 서비스가 보유를 확인한 것이 아닙니다. 수량·금액·비중은 공개되지
        않습니다. 끄면 바로 사라집니다.
      </p>
      {held.length > 0 && (
        <fieldset disabled={!enabled}>
          <legend>라벨을 숨길 종목</legend>
          {held.map((group) => (
            <label key={group.instrumentId} className="inline">
              <input
                type="checkbox"
                checked={hidden.includes(group.instrumentId ?? "")}
                onChange={() => toggle(group.instrumentId ?? "")}
              />{" "}
              {group.instrumentName} ({group.symbol})
            </label>
          ))}
        </fieldset>
      )}
      <div className="actions">
        <button type="submit" disabled={save.isPending}>
          저장
        </button>
      </div>
      {save.isSuccess && (
        <p className="form-info" role="status">
          저장했습니다.
        </p>
      )}
      {save.isError && (
        <p className="form-error" role="alert">
          {errorMessage(save.error)}
        </p>
      )}
    </form>
  );
}

function Blocks() {
  const queryClient = useQueryClient();
  const blocks = useQuery({ queryKey: ["blocks"], queryFn: listBlocks });
  const unblock = useMutation({
    mutationFn: unblockUser,
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: ["blocks"] });
      await queryClient.invalidateQueries({ queryKey: ["posts"] });
    },
  });
  return (
    <section aria-label="차단한 사용자">
      <h2>차단한 사용자</h2>
      {blocks.isPending && <p role="status">불러오는 중…</p>}
      {blocks.isError && (
        <p className="form-error" role="alert">
          {errorMessage(blocks.error)}
        </p>
      )}
      {unblock.isError && (
        <p className="form-error" role="alert">
          {errorMessage(unblock.error)}
        </p>
      )}
      {blocks.data && blocks.data.length === 0 && <p className="empty">차단한 사용자가 없습니다.</p>}
      {blocks.data && blocks.data.length > 0 && (
        <ul>
          {blocks.data.map((block) => (
            <li key={block.publicProfileId}>
              {block.nickname} <span className="muted">{formatDate(block.blockedAt)} 차단</span>{" "}
              <button type="button" className="link" disabled={unblock.isPending} onClick={() => unblock.mutate(block.publicProfileId)}>
                차단 해제
              </button>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

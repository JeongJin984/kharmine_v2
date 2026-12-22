import { useMutation, useQueryClient } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { useNavigate } from "react-router";
import { reauthenticate } from "../../api/auth";
import { type Account, deleteAccount, updateAccount } from "../../api/ledger";
import { errorMessage } from "../auth/formHelpers";

/** S03·S14 계좌 정보 수정과 삭제. 삭제는 계좌 이름 입력 [추정]과 비밀번호 재확인이 필요하다. */
export function AccountSettings({ account }: { account: Account }) {
  return (
    <>
      <EditForm account={account} />
      <DeleteForm account={account} />
    </>
  );
}

function EditForm({ account }: { account: Account }) {
  const queryClient = useQueryClient();
  const [name, setName] = useState(account.name);
  const [institutionLabel, setInstitutionLabel] = useState(account.institutionLabel ?? "");
  const [memo, setMemo] = useState(account.memo ?? "");
  const [tradeAffectsCashDefault, setTradeAffectsCashDefault] = useState(account.tradeAffectsCashDefault);
  const save = useMutation({
    mutationFn: () =>
      updateAccount(account, {
        name: name.trim(),
        institutionLabel: institutionLabel.trim() || null,
        memo: memo.trim() || null,
        tradeAffectsCashDefault,
      }),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ["accounts"] }),
  });
  function onSubmit(event: FormEvent) {
    event.preventDefault();
    save.mutate();
  }
  return (
    <details className="card">
      <summary>계좌 정보 수정</summary>
      <form onSubmit={onSubmit} noValidate className="narrow" aria-label="계좌 정보 수정">
        <label htmlFor="edit-account-name">계좌 이름</label>
        <input id="edit-account-name" value={name} maxLength={40} onChange={(event) => setName(event.target.value)} />
        <label htmlFor="edit-account-institution">기관명</label>
        <input id="edit-account-institution" value={institutionLabel} maxLength={60} onChange={(event) => setInstitutionLabel(event.target.value)} />
        <label htmlFor="edit-account-memo">계좌 메모 (계좌번호는 적지 마세요)</label>
        <input id="edit-account-memo" value={memo} maxLength={200} onChange={(event) => setMemo(event.target.value)} />
        <label className="inline">
          <input type="checkbox" checked={tradeAffectsCashDefault} onChange={(event) => setTradeAffectsCashDefault(event.target.checked)} />{" "}
          매수·매도를 현금에 반영 (앞으로 입력할 거래의 기본값)
        </label>
        {save.isError && (
          <p className="form-error" role="alert">
            {errorMessage(save.error)}
          </p>
        )}
        <button type="submit" disabled={save.isPending || name.trim() === ""}>
          {save.isPending ? "저장 중…" : "계좌 정보 저장"}
        </button>
      </form>
    </details>
  );
}

function DeleteForm({ account }: { account: Account }) {
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const [typedName, setTypedName] = useState("");
  const [password, setPassword] = useState("");
  const remove = useMutation({
    mutationFn: async () => {
      await reauthenticate(password);
      await deleteAccount(account);
    },
    onSuccess: async () => {
      await navigate("/accounts", { replace: true });
      // 계좌가 들어간 모든 화면(자산·포트폴리오·이력)이 달라진다.
      await queryClient.invalidateQueries();
    },
  });
  function onSubmit(event: FormEvent) {
    event.preventDefault();
    remove.mutate();
  }
  return (
    <details className="card">
      <summary>계좌 삭제</summary>
      <form onSubmit={onSubmit} noValidate className="narrow" aria-label="계좌 삭제">
        <p>
          계좌와 거래 이력을 모두 지웁니다. 되돌릴 수 없습니다. 이 계좌가 들어간 과거 평가는 시각만 남고 금액·비중이 지워집니다. 기록을 남기려면
          계좌 목록에서 보관하세요.
        </p>
        <label htmlFor="delete-account-name">확인을 위해 계좌 이름을 그대로 입력</label>
        <input id="delete-account-name" value={typedName} autoComplete="off" onChange={(event) => setTypedName(event.target.value)} />
        <label htmlFor="delete-account-password">비밀번호 재확인</label>
        <input
          id="delete-account-password"
          type="password"
          autoComplete="current-password"
          value={password}
          onChange={(event) => setPassword(event.target.value)}
        />
        {remove.isError && (
          <p className="form-error" role="alert">
            {errorMessage(remove.error)}
          </p>
        )}
        <button type="submit" disabled={remove.isPending || typedName !== account.name || password === ""}>
          {remove.isPending ? "삭제 중…" : "계좌와 거래 삭제"}
        </button>
      </form>
    </details>
  );
}

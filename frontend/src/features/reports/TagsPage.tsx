import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { type FormEvent, useState } from "react";
import { Link } from "react-router";
import { type ReportTag, deleteTag, listTags, renameTag } from "../../api/reports";
import { errorMessage } from "../auth/formHelpers";
import { REPORTS_KEY } from "./ReportList";

/** S20 태그 관리: 이름 바꾸기(같은 이름이 있으면 오류, 합치지 않음), 삭제(리포트에서 떼기만 한다). */
export function TagsPage() {
  const queryClient = useQueryClient();
  const tags = useQuery({ queryKey: ["report-tags", "all"], queryFn: () => listTags() });
  const [renaming, setRenaming] = useState<ReportTag | null>(null);
  const [name, setName] = useState("");
  const [deleting, setDeleting] = useState<ReportTag | null>(null);
  const refresh = async () => {
    setRenaming(null);
    setDeleting(null);
    await queryClient.invalidateQueries({ queryKey: ["report-tags"] });
    await queryClient.invalidateQueries({ queryKey: REPORTS_KEY });
    await queryClient.invalidateQueries({ queryKey: ["report"] });
  };
  const rename = useMutation({
    mutationFn: (tag: ReportTag) => renameTag({ tagId: tag.tagId, version: tag.version ?? 0 }, name),
    onSuccess: refresh,
  });
  const remove = useMutation({
    mutationFn: (tag: ReportTag) => deleteTag({ tagId: tag.tagId, version: tag.version ?? 0 }),
    onSuccess: refresh,
  });
  const startRename = (tag: ReportTag) => {
    rename.reset();
    setDeleting(null);
    setRenaming(tag);
    setName(tag.name);
  };
  const submit = (event: FormEvent) => {
    event.preventDefault();
    if (renaming) {
      rename.mutate(renaming);
    }
  };

  return (
    <main>
      <h1>태그 관리</h1>
      <p className="muted">
        태그는 내 모든 포트폴리오의 추가 리포트가 함께 씁니다. 다른 사용자와 공유되지 않습니다. 200개까지 만들 수 있습니다.{" "}
        <Link to="/reports">리포트 목록</Link>
      </p>
      {tags.isPending && <p role="status">불러오는 중…</p>}
      {tags.isError && (
        <p className="form-error" role="alert">
          {errorMessage(tags.error)}{" "}
          <button type="button" className="link" onClick={() => void tags.refetch()}>
            다시 시도
          </button>
        </p>
      )}
      {tags.data && tags.data.length === 0 && <p className="empty">아직 태그가 없습니다. 리포트를 쓸 때 태그를 붙이면 여기에 나타납니다.</p>}
      {tags.data && tags.data.length > 0 && (
        <div className="table-scroll">
          <table>
            <caption className="visually-hidden">태그 {tags.data.length}개</caption>
            <thead>
              <tr>
                <th scope="col">태그</th>
                <th scope="col" className="num">
                  사용 리포트
                </th>
                <th scope="col">
                  <span className="visually-hidden">동작</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {tags.data.map((tag) => (
                <tr key={tag.tagId}>
                  <td>
                    <Link to={`/reports?tag=${tag.tagId}`}>#{tag.name}</Link>
                  </td>
                  <td className="num">{tag.reportCount ?? 0}</td>
                  <td>
                    <span className="actions">
                      <button type="button" className="link" onClick={() => startRename(tag)}>
                        이름 바꾸기
                      </button>
                      <button
                        type="button"
                        className="link"
                        onClick={() => {
                          remove.reset();
                          setRenaming(null);
                          setDeleting(tag);
                        }}
                      >
                        삭제
                      </button>
                    </span>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      {renaming && (
        <form className="card" onSubmit={submit} aria-label="태그 이름 바꾸기">
          <label>
            #{renaming.name}의 새 이름 (1~30자)
            <input value={name} maxLength={30} onChange={(event) => setName(event.target.value)} required />
          </label>
          <p className="hint">이미 있는 이름으로는 바꿀 수 없습니다(태그를 합치지 않습니다). 대소문자와 공백 차이는 같은 이름으로 봅니다.</p>
          <div className="actions">
            <button type="button" className="secondary" onClick={() => setRenaming(null)}>
              취소
            </button>
            <button type="submit" disabled={rename.isPending || name.trim() === ""}>
              이름 바꾸기
            </button>
          </div>
          {rename.isError && (
            <p className="form-error" role="alert">
              {errorMessage(rename.error)}
            </p>
          )}
        </form>
      )}

      {deleting && (
        <div className="card" role="alertdialog" aria-label="태그 삭제 확인">
          <p>
            #{deleting.name} 태그를 삭제합니다. 리포트 {deleting.reportCount ?? 0}개에서 이 태그만 떼고, <strong>리포트는 지우지 않습니다.</strong>
          </p>
          <div className="actions">
            <button type="button" className="secondary" onClick={() => setDeleting(null)}>
              취소
            </button>
            <button type="button" disabled={remove.isPending} onClick={() => remove.mutate(deleting)}>
              태그 삭제
            </button>
          </div>
          {remove.isError && (
            <p className="form-error" role="alert">
              {errorMessage(remove.error)}
            </p>
          )}
        </div>
      )}
    </main>
  );
}

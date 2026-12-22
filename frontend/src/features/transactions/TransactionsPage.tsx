import { Link } from "react-router";
import { TransactionList } from "./TransactionList";

/** S05 거래내역: 전체 계좌의 거래. 입력은 각 계좌 화면에서 한다. */
export function TransactionsPage() {
  return (
    <main>
      <h1>거래내역</h1>
      <p className="muted">
        거래를 입력하려면 <Link to="/accounts">계좌</Link>를 열어 주세요. 삭제한 거래도 이력에는 남습니다.
      </p>
      <TransactionList />
    </main>
  );
}

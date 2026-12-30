import { useEffect, useState } from "react";
import { useLocation, useNavigate } from "react-router";
import { removeTokenFromAddress, tokenFromHash } from "./formHelpers";

/**
 * 비밀번호 설정 링크의 `#token=…`을 읽어 돌려주고, 읽자마자 주소에서 지운다(REST_API 1.10).
 * 이 화면이 이미 열려 있는 탭에서 링크를 열면 주소의 조각만 바뀌므로, 조각이 바뀔 때도 다시 읽는다.
 * 토큰은 이 화면의 메모리에만 있다.
 */
export function useTokenFromAddress(): string | null {
  const location = useLocation();
  const navigate = useNavigate();
  const [token, setToken] = useState<string | null>(() => tokenFromHash(window.location.hash));

  useEffect(() => {
    const fromRouter = tokenFromHash(location.hash);
    if (fromRouter !== null) {
      setToken(fromRouter);
      void navigate(
        { pathname: location.pathname, search: location.search },
        { replace: true, state: location.state },
      );
    }
    if (tokenFromHash(window.location.hash) !== null) {
      removeTokenFromAddress();
    }
  }, [location.hash, location.pathname, location.search, location.state, navigate]);

  return token;
}

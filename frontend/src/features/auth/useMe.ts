import { useQuery } from "@tanstack/react-query";
import { fetchMe } from "../../api/auth";

export const ME_QUERY_KEY = ["me"] as const;

/** 현재 로그인한 사용자. 로그인하지 않았으면 data가 null. 권한 판단은 서버가 하고, 여기 값은 표시용이다. */
export function useMe() {
  return useQuery({ queryKey: ME_QUERY_KEY, queryFn: fetchMe, staleTime: 30_000 });
}

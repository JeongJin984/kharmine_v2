import { Link } from "react-router";

export function Brand() {
  return (
    <Link to="/" className="brand">
      <svg width="30" height="30" viewBox="0 0 32 32" aria-hidden="true">
        <rect width="32" height="32" rx="8" fill="#0b7a6f" />
        <path d="M7 6h5v20H7zM13 16 21 6h6l-8 10z" fill="white" />
        <path d="m13 16 8 10h6l-8-10z" fill="#8CE7CC" />
      </svg>
      <b>Kharmine</b>
      <span className="brand-tagline">내 자산 기록</span>
    </Link>
  );
}

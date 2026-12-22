import { render, screen } from "@testing-library/react";
import { RouterProvider, createMemoryRouter } from "react-router";
import { describe, expect, it } from "vitest";
import { routes } from "./routes";

function renderAt(path: string) {
  render(<RouterProvider router={createMemoryRouter(routes, { initialEntries: [path] })} />);
}

describe("routes", () => {
  it("shows the start page", async () => {
    renderAt("/");
    expect(await screen.findByRole("heading", { name: "Kharmine" })).toBeInTheDocument();
  });

  it("shows a not-found page with a way back for unknown paths", async () => {
    renderAt("/no-such-page");
    expect(await screen.findByRole("heading", { name: "페이지를 찾을 수 없습니다" })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "처음으로 돌아가기" })).toHaveAttribute("href", "/");
  });
});

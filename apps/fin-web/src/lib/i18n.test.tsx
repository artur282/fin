import { cleanup, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";

import { LocalizeDom, translateText } from "./i18n";

function Demo() {
  return (
    <div>
      <h1>Dashboard</h1>
      <button type="button">Sign out</button>
      <p>Showing 3 loaded transactions.</p>
      <input placeholder="Search text" value="Salary" readOnly />
      <table>
        <tbody>
          <tr>
            <td>Salary</td>
            <td>Unknown account</td>
          </tr>
        </tbody>
      </table>
    </div>
  );
}

afterEach(() => {
  cleanup();
  document.documentElement.lang = "en";
  document.title = "Fin";
});

describe("translateText", () => {
  it("returns English unchanged and translates exact UI strings", () => {
    expect(translateText("Dashboard", "en")).toBe("Dashboard");
    expect(translateText("Dashboard", "es")).toBe("Panel");
    expect(translateText("  Sign in  ", "es")).toBe("  Iniciar sesión  ");
    expect(translateText("SIGN IN", "es")).toBe("INICIAR SESIÓN");
    expect(translateText("Settings:", "es")).toBe("Ajustes:");
  });

  it("translates dynamic counts and label/value texts", () => {
    expect(translateText("Showing 1 loaded transaction.", "es")).toBe(
      "Mostrando 1 transacción cargada.",
    );
    expect(translateText("Showing 5 loaded transactions.", "es")).toBe(
      "Mostrando 5 transacciones cargadas.",
    );
    expect(translateText("3 months left", "es")).toBe("3 meses restantes");
    expect(translateText("1 month left", "es")).toBe("1 mes restante");
    expect(translateText("Account: Wallet", "es")).toBe("Cuenta: Wallet");
    expect(translateText("Already a Spanish phrase", "es")).toBe(
      "Already a Spanish phrase",
    );
  });
});

describe("LocalizeDom", () => {
  it("translates rendered UI text and attributes while preserving ledger data", async () => {
    render(
      <>
        <LocalizeDom language="es" />
        <Demo />
      </>,
    );

    await waitFor(() => expect(screen.getByText("Panel")).toBeTruthy());
    expect(screen.getByRole("button", { name: "Cerrar sesión" })).toBeTruthy();
    expect(screen.getByText("Mostrando 3 transacciones cargadas.")).toBeTruthy();
    expect(screen.getByPlaceholderText("Buscar texto")).toBeTruthy();
    expect(screen.getByText("Salary")).toBeTruthy();
    expect(screen.getByText("Unknown account")).toBeTruthy();
    expect(document.documentElement.lang).toBe("es");
    expect(document.title).toBe("Fin · Finanzas privadas");
  });

  it("leaves the DOM in English when language is en", () => {
    render(
      <>
        <LocalizeDom language="en" />
        <Demo />
      </>,
    );
    expect(screen.getByText("Dashboard")).toBeTruthy();
    expect(screen.getByRole("button", { name: "Sign out" })).toBeTruthy();
    expect(document.documentElement.lang).toBe("en");
  });
});

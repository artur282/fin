import { cleanup, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";

import { LocalizeDom, translateText } from "./i18n";

function Demo() {
  return (
    <div>
      <h1>Dashboard</h1>
      <button type="button">Sign out</button>
      <p>Showing 3 loaded transactions.</p>
      <p>
        Savings{" · "}USD
      </p>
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

  it("translates the QA localization gaps", () => {
    expect(
      translateText(
        "Reports and budgets convert transactions in other currencies to EUR using these rates.",
        "es",
      ),
    ).toBe(
      "Los reportes y presupuestos convierten las transacciones en otras monedas a EUR usando estos tipos de cambio.",
    );
    expect(translateText("Other currencies in use: USD, VES", "es")).toBe(
      "Otras monedas en uso: USD, VES",
    );
    expect(
      translateText("Updated online rates for EUR (2026-12-26): USD, VES.", "es"),
    ).toBe("Tipos en línea actualizados para EUR (2026-12-26): USD, VES.");
    expect(
      translateText(
        "Updated online rates for EUR (2026-12-26): USD. No online rate for VES.",
        "es",
      ),
    ).toBe(
      "Tipos en línea actualizados para EUR (2026-12-26): USD. Sin tipo en línea para VES.",
    );
    expect(translateText("Delete the rate 1 EUR = 0.9 USD for 1 dic 2026?", "es")).toBe(
      "¿Eliminar el tipo de cambio 1 EUR = 0.9 USD del 1 dic 2026?",
    );
    expect(translateText("1 earlier rate", "es")).toBe("1 tipo anterior");
    expect(translateText("2 earlier rates", "es")).toBe("2 tipos anteriores");
    expect(translateText("Date and source", "es")).toBe("Fecha y fuente");
    expect(translateText("365/2000 characters. The model never runs SQL and never writes to the ledger.", "es")).toBe(
      "365/2000 caracteres. El modelo nunca ejecuta SQL ni escribe en el libro.",
    );
    expect(
      translateText(
        "4 accounts, month 2026-12, 1 budget, 0 subscriptions, 7 recent transactions. 1 draft proposed.",
        "es",
      ),
    ).toBe(
      "4 cuentas, mes 2026-12, 1 presupuesto, 0 suscripciones, 7 transacciones recientes. 1 borrador propuesto.",
    );
    expect(translateText("Never used", "es")).toBe("Nunca usado");
    expect(translateText("No recorded errors.", "es")).toBe("Sin errores registrados.");
    expect(
      translateText(
        "Monthly net cashflow in USD. Negative months are signal red, positive months are black.",
        "es",
      ),
    ).toBe("Flujo de caja neto mensual en USD. Los meses negativos son rojo señal, los positivos negro.");
    expect(translateText("Budgets for December 2026", "es")).toBe("Presupuestos de diciembre 2026");
    expect(translateText("Monthly · USD", "es")).toBe("Mensual · USD");
    expect(translateText("$45.00 of $60.00 spent", "es")).toBe("$45.00 de $60.00 gastados");
    expect(translateText("75% used · $15.00 remaining", "es")).toBe(
      "75% usado · restante $15.00",
    );
    expect(translateText("Savings · USD · Bank", "es")).toBe("Ahorro · USD · Bank");
    expect(translateText("Cash (EUR)", "es")).toBe("Efectivo (EUR)");
    expect(translateText("Ahorro USD created.", "es")).toBe("Se creó Ahorro USD.");
    expect(translateText("Registered Bodega (-$12.00).", "es")).toBe(
      "Se registró Bodega (-$12.00).",
    );
    expect(translateText("USD → VES at 900 on 2026-12-01 (reciprocal)", "es")).toBe(
      "USD → VES a 900 el 2026-12-01 (recíproca)",
    );
    expect(translateText("Top expense categories for December 2026", "es")).toBe(
      "Principales categorías de gasto de diciembre 2026",
    );
    expect(translateText("Milestone name (Meta)", "es")).toBe("Nombre del hito (Meta)");
    expect(
      translateText("Planning is not available in a device-only profile yet.", "es"),
    ).toBe("El plan todavía no está disponible en un perfil solo de este dispositivo.");
    expect(translateText("$1,558.00 of $2,400.00", "es")).toBe(
      "$1,558.00 de $2,400.00",
    );
    expect(
      translateText("Up to 4 images (JPEG, PNG, WebP) or PDFs, 5 MiB each.", "es"),
    ).toBe("Hasta 4 imágenes (JPEG, PNG, WebP) o PDFs de 5 MiB cada uno.");
    expect(translateText("Up to 4 attachments per message.", "es")).toBe(
      "Hasta 4 adjuntos por mensaje.",
    );
    expect(translateText("New version v0.8.2 available.", "es")).toBe(
      "Nueva versión v0.8.2 disponible.",
    );
    expect(
      translateText("Version 0.9.0 installed. Restart Fin to use it.", "es"),
    ).toBe("Versión 0.9.0 instalada. Reiniciá Fin para usarla.");
    expect(translateText('Saved recurring income "Sueldo" ($500.00).', "es")).toBe(
      'Se guardó el ingreso recurrente "Sueldo" ($500.00).',
    );
    expect(translateText('Saved recurring expense "Netflix".', "es")).toBe(
      'Se guardó el gasto recurrente "Netflix".',
    );
    expect(translateText('Created goal "Meta 2400" ($2,400.00).', "es")).toBe(
      'Se creó la meta "Meta 2400" ($2,400.00).',
    );
    expect(translateText("Created budget ($60.00).", "es")).toBe(
      "Se creó el presupuesto ($60.00).",
    );
    expect(translateText("≈ $500.00/month · $6,000.00/year", "es")).toBe(
      "≈ $500.00/mes · $6,000.00/año",
    );
    expect(translateText("Next renewal 1 feb 2027 · Confidence 100%", "es")).toBe(
      "Próxima renovación 1 feb 2027 · Confianza 100%",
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
    expect(screen.getByText("Ahorro · USD")).toBeTruthy();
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

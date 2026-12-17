import type { ReactNode } from "react";

/**
 * Shared two-column Señal shell for the public account-recovery pages.
 * Mirrors the layout used by LoginPage and RegisterPage.
 */
export function AuthLayout({
  eyebrow,
  title,
  description,
  asideEyebrow,
  asideTitle,
  asideDescription,
  asideFooter = "Self-hosted. Private by default. No bank connections.",
  footer,
  children,
}: {
  eyebrow: string;
  title: string;
  description: string;
  asideEyebrow: string;
  asideTitle: ReactNode;
  asideDescription: string;
  asideFooter?: string;
  footer?: ReactNode;
  children: ReactNode;
}) {
  return (
    <div className="grid min-h-screen bg-white lg:grid-cols-2">
      <aside className="hidden flex-col justify-between bg-[#111] p-10 text-white lg:flex">
        <div>
          <p className="text-3xl font-black tracking-[-0.05em]">
            Fin<span className="text-[#e23b2e]">.</span>
          </p>
          <p className="mt-1 text-[10px] font-bold uppercase tracking-[0.2em] text-white/60">
            Personal ledger
          </p>
        </div>
        <div>
          <p className="text-[10px] font-bold uppercase tracking-[0.2em] text-[#ff8a7a]">
            {asideEyebrow}
          </p>
          <h2 className="mt-3 text-5xl font-black uppercase leading-[0.92] tracking-[-0.05em]">
            {asideTitle}
          </h2>
          <p className="mt-6 max-w-sm text-sm leading-relaxed text-white/60">
            {asideDescription}
          </p>
        </div>
        <p className="text-[10px] font-bold uppercase tracking-[0.16em] text-white/60">
          {asideFooter}
        </p>
      </aside>

      <main className="flex items-center justify-center px-5 py-10 lg:px-12">
        <div className="w-full max-w-sm">
          <p className="text-3xl font-black tracking-[-0.05em] lg:hidden">
            Fin<span className="text-[#e23b2e]">.</span>
          </p>
          <p className="mt-8 text-[10px] font-bold uppercase tracking-[0.2em] text-[#c7261b] lg:mt-0">
            {eyebrow}
          </p>
          <h1 className="mt-2 text-3xl font-black uppercase leading-none tracking-[-0.04em] text-[#111]">
            {title}
          </h1>
          <p className="mt-2 text-sm leading-relaxed text-[#5f5f5f]">{description}</p>

          <div className="mt-6 border-2 border-[#111] bg-white p-5">{children}</div>

          {footer}
        </div>
      </main>
    </div>
  );
}

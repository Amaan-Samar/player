/** Tiny DOM helpers: escaping, toasts, modal management and focus preservation. */

export function esc(value: unknown): string {
  return String(value ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

export function byId<T extends HTMLElement = HTMLElement>(id: string): T {
  const el = document.getElementById(id);
  if (!el) throw new Error(`Missing element #${id}`);
  return el as T;
}

// ---------------------------------------------------------------------------
// Toasts
// ---------------------------------------------------------------------------

export type ToastKind = "info" | "success" | "error";

export function toast(message: string, kind: ToastKind = "info", timeoutMs = 3600): void {
  const root = document.getElementById("toast-root");
  if (!root) return;
  const el = document.createElement("div");
  el.className = `toast toast-${kind}`;
  el.setAttribute("role", kind === "error" ? "alert" : "status");
  el.textContent = message;
  root.appendChild(el);
  while (root.children.length > 4) root.removeChild(root.firstElementChild!);
  window.setTimeout(() => {
    el.classList.add("toast-out");
    window.setTimeout(() => el.remove(), 220);
  }, timeoutMs);
}

// ---------------------------------------------------------------------------
// Modals
// ---------------------------------------------------------------------------

let modalKeyHandler: ((event: KeyboardEvent) => void) | null = null;

export function openModal(innerHtml: string, options: { wide?: boolean; label?: string } = {}): HTMLElement {
  const root = byId("modal-root");
  root.innerHTML = `<div class="modal-backdrop" data-action="close-modal"></div>
    <div class="modal ${options.wide ? "modal-wide" : ""}" role="dialog" aria-modal="true" aria-label="${esc(options.label ?? "Dialog")}">
      ${innerHtml}
    </div>`;
  root.classList.add("open");
  document.body.classList.add("modal-open");
  if (!modalKeyHandler) {
    modalKeyHandler = (event: KeyboardEvent) => {
      if (event.key === "Escape" && root.classList.contains("open")) {
        event.preventDefault();
        closeModal();
      }
    };
    document.addEventListener("keydown", modalKeyHandler);
  }
  const modal = root.querySelector<HTMLElement>(".modal");
  if (!modal) throw new Error("Modal failed to open");
  const firstInput = modal.querySelector<HTMLElement>("input:not([type=hidden]), select, textarea, button");
  if (firstInput) window.setTimeout(() => firstInput.focus(), 30);
  return modal;
}

export function closeModal(): void {
  const root = byId("modal-root");
  root.classList.remove("open");
  root.innerHTML = "";
  document.body.classList.remove("modal-open");
}

export function isModalOpen(): boolean {
  return byId("modal-root").classList.contains("open");
}

export function modalHeader(title: string): string {
  return `<div class="modal-head">
      <h2>${esc(title)}</h2>
      <button type="button" class="icon-btn" data-action="close-modal" aria-label="Close" title="Close">${closeIcon()}</button>
    </div>`;
}

function closeIcon(): string {
  return '<svg class="icon" width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true"><path d="M18 6 6 18"/><path d="m6 6 12 12"/></svg>';
}

// ---------------------------------------------------------------------------
// Focus preservation across innerHTML re-renders
// ---------------------------------------------------------------------------

export function withFocusPreserved(root: HTMLElement, render: () => void): void {
  const active = document.activeElement as HTMLElement | null;
  let focusId: string | null = null;
  let selectionStart: number | null = null;
  let selectionEnd: number | null = null;
  if (active && root.contains(active) && active.id) {
    focusId = active.id;
    if (active instanceof HTMLInputElement || active instanceof HTMLTextAreaElement) {
      try {
        selectionStart = active.selectionStart;
        selectionEnd = active.selectionEnd;
      } catch {
        /* input types without selection support */
      }
    }
  }
  render();
  if (focusId) {
    const next = document.getElementById(focusId);
    if (next && root.contains(next)) {
      next.focus({ preventScroll: true });
      if ((next instanceof HTMLInputElement || next instanceof HTMLTextAreaElement) && selectionStart !== null) {
        try {
          next.setSelectionRange(selectionStart, selectionEnd ?? selectionStart);
        } catch {
          /* ignore */
        }
      }
    }
  }
}

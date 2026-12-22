/**
 * Entry point: boots the store (IndexedDB), creates the player engine around
 * the shared <video> element, and starts the UI.
 */

import "./styles.css";
import { AppStore } from "./data/store.ts";
import { PlayerEngine } from "./player/engine.ts";
import { startApp } from "./ui/app.ts";
import { esc } from "./ui/dom.ts";

function renderFatalError(message: string): void {
  const view = document.getElementById("view");
  if (!view) return;
  view.innerHTML = `<div class="fatal-error" role="alert">
    <h1>Unable to open local storage</h1>
    <p>${esc(message)}</p>
    <p>Your browser may be blocking IndexedDB (for example in private browsing mode), or storage may be full. Free up space or try a regular browser window, then reload.</p>
    <button type="button" class="btn btn-primary" id="fatal-reload">Reload</button>
  </div>`;
  document.getElementById("fatal-reload")?.addEventListener("click", () => location.reload());
}

async function boot(): Promise<void> {
  const store = new AppStore();
  try {
    await store.init();
  } catch (error) {
    renderFatalError(error instanceof Error ? error.message : "Unexpected startup error.");
    return;
  }

  const state = store.getState();
  if (state.loadError) {
    renderFatalError(state.loadError);
    return;
  }

  const media = document.getElementById("media");
  if (!(media instanceof HTMLVideoElement)) {
    renderFatalError("The player element is missing from the page.");
    return;
  }

  try {
    const player = new PlayerEngine(store, media);
    startApp(store, player);
  } catch (error) {
    console.error(error);
    renderFatalError(error instanceof Error ? error.message : "Unexpected startup error.");
  }
}

void boot();

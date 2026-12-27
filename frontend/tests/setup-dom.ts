import { JSDOM } from "jsdom";
import "fake-indexeddb/auto";

// Node's structuredClone turns a top-level File into a Blob; browsers preserve it.
const nativeStructuredClone = globalThis.structuredClone;
globalThis.structuredClone = <T>(value: T, options?: StructuredSerializeOptions): T =>
  value instanceof File ? (new File([value], value.name, { type: value.type, lastModified: value.lastModified }) as T) : nativeStructuredClone(value, options);

const dom = new JSDOM("<!doctype html><html><body></body></html>", {
  url: "http://localhost:3000",
  pretendToBeVisual: true,
});
const globals = {
  window: dom.window,
  self: dom.window,
  document: dom.window.document,
  navigator: dom.window.navigator,
  HTMLElement: dom.window.HTMLElement,
  HTMLDialogElement: dom.window.HTMLDialogElement,
  Element: dom.window.Element,
  Node: dom.window.Node,
  Event: dom.window.Event,
  MouseEvent: dom.window.MouseEvent,
  StorageEvent: dom.window.StorageEvent,
  MutationObserver: dom.window.MutationObserver,
  localStorage: dom.window.localStorage,
  FormData: dom.window.FormData,
  getComputedStyle: dom.window.getComputedStyle.bind(dom.window),
  requestAnimationFrame: dom.window.requestAnimationFrame.bind(dom.window),
  cancelAnimationFrame: dom.window.cancelAnimationFrame.bind(dom.window),
  IS_REACT_ACT_ENVIRONMENT: true,
};
for (const [key, value] of Object.entries(globals))
  Object.defineProperty(globalThis, key, {
    value,
    configurable: true,
    writable: true,
  });
dom.window.HTMLDialogElement.prototype.showModal = function () {
  this.setAttribute("open", "");
};
dom.window.HTMLDialogElement.prototype.close = function () {
  this.removeAttribute("open");
};
// JSDOM ne rend pas le PDF ; seuls le dépôt, l’état et le stockage sont testés.
URL.createObjectURL = () => "blob:http://localhost/cv-demo";
URL.revokeObjectURL = () => {};
export { dom };

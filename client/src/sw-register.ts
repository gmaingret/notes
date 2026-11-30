/**
 * Registers the offline service worker (public/sw.js) in production builds only,
 * so the Vite dev server is never served stale files.
 */
export function registerServiceWorker(): void {
  if (!import.meta.env.PROD || !('serviceWorker' in navigator)) return;
  window.addEventListener('load', () => {
    navigator.serviceWorker.register('/sw.js').catch(() => {
      // Offline support is optional: the app works the same without it.
    });
  });
}

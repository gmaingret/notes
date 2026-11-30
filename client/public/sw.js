/* Notes service worker — offline reading.
 *
 * - App shell (navigations, /assets/*): served from cache when the network fails,
 *   refreshed in the background, so the app opens offline.
 * - GET /api/* : network first; on network failure the last successful response
 *   for that URL is served, so the documents you opened recently stay readable.
 * - Writes (POST/PATCH/DELETE) and /api/events / /api/auth are never cached.
 * The API cache is cleared on logout (message "clear-api-cache").
 */
const SHELL = 'notes-shell-v1';
const API = 'notes-api-v1';

self.addEventListener('install', (event) => {
  event.waitUntil(caches.open(SHELL).then((c) => c.addAll(['/', '/manifest.webmanifest', '/favicon.svg'])));
  self.skipWaiting();
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches.keys()
      .then((keys) => Promise.all(keys.filter((k) => k !== SHELL && k !== API).map((k) => caches.delete(k))))
      .then(() => self.clients.claim())
  );
});

self.addEventListener('message', (event) => {
  if (event.data === 'clear-api-cache') event.waitUntil(caches.delete(API));
});

async function networkFirst(request, cacheName, cacheKey) {
  const cache = await caches.open(cacheName);
  try {
    const response = await fetch(request);
    if (response.ok) cache.put(cacheKey ?? request, response.clone());
    return response;
  } catch (err) {
    const cached = await cache.match(cacheKey ?? request);
    if (cached) return cached;
    throw err;
  }
}

self.addEventListener('fetch', (event) => {
  const { request } = event;
  if (request.method !== 'GET') return;
  const url = new URL(request.url);
  if (url.origin !== self.location.origin) return;

  if (url.pathname.startsWith('/api/')) {
    if (url.pathname.startsWith('/api/events') || url.pathname.startsWith('/api/auth')) return;
    if (url.pathname.startsWith('/api/attachments')) return; // files can be large
    // Key by URL only: the Authorization header changes every 15 minutes.
    event.respondWith(networkFirst(request, API, url.pathname + url.search));
    return;
  }

  if (request.mode === 'navigate') {
    // Single-page app: every route is index.html.
    event.respondWith(networkFirst(request, SHELL, '/'));
    return;
  }

  if (url.pathname.startsWith('/assets/')) {
    // Hashed file names: safe to serve from cache first.
    event.respondWith(
      caches.open(SHELL).then(async (cache) => {
        const cached = await cache.match(request);
        if (cached) return cached;
        const response = await fetch(request);
        if (response.ok) cache.put(request, response.clone());
        return response;
      })
    );
  }
});

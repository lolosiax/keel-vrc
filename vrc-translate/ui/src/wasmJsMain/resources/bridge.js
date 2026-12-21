/* WebView2 桥的浏览器侧门面；仅当 window.chrome.webview 存在时可用。 */
globalThis.ovrt = {
  available: () => !!(globalThis.chrome && globalThis.chrome.webview),
  post: (message) => globalThis.chrome.webview.postMessage(message),
  listen: (callback) => globalThis.chrome.webview.addEventListener('message', (event) => {
    callback(typeof event.data === 'string' ? event.data : JSON.stringify(event.data));
  }),
};

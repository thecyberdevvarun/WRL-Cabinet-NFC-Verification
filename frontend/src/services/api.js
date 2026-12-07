import axios from 'axios';

// Client timeouts must be longer than the server/native timeouts. Otherwise the UI can report
// "failed" while the insert still completes, and a retry then creates a duplicate (or a 409).
// Backend: mssql connect 15 s + request 15 s. Native: jTDS loginTimeout 10 s + socketTimeout 20 s.
const HTTP_TIMEOUT_MS = 35000;
const NATIVE_TIMEOUT_MS = 45000;

// Browser/laptop: relative URL, the Node backend (or Vite proxy) handles it.
const api = axios.create({ baseURL: import.meta.env.VITE_API_URL || '/api', timeout: HTTP_TIMEOUT_MS });

// Android app: the APK saves directly to SQL Server and answers through window.__onNativeSaveResult.
const pending = new Map();
let sequence = 0;
if (typeof window !== 'undefined') {
  window.__onNativeSaveResult = (id, result) => {
    const request = pending.get(id);
    if (!request) return;
    pending.delete(id);
    clearTimeout(request.timer);
    if (result?.success) request.resolve(result);
    else request.reject({ response: { status: result?.status, data: result } });
  };
}

const hasNativeSave = () => typeof window !== 'undefined' && typeof window.AndroidNfc?.saveCabinet === 'function';

export async function saveCabinet(payload) {
  if (hasNativeSave()) {
    return new Promise((resolve, reject) => {
      const id = String(++sequence);
      const timer = setTimeout(() => {
        if (pending.delete(id)) reject({ response: { data: { message: 'Save timed out. Check the database connection and retry.' } } });
      }, NATIVE_TIMEOUT_MS);
      pending.set(id, { resolve, reject, timer });
      try {
        window.AndroidNfc.saveCabinet(id, JSON.stringify(payload));
      } catch (error) {
        pending.delete(id);
        clearTimeout(timer);
        reject(error);
      }
    });
  }
  const response = await api.post('/cabinet-scans', payload);
  return response.data;
}
